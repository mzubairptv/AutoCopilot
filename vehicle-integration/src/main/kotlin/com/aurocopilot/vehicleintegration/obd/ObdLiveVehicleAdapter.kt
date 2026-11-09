package com.aurocopilot.vehicleintegration.obd

import com.aurocopilot.domain.analytics.ObdCommandPolicy
import com.aurocopilot.domain.analytics.ObdReply
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.VehicleStateSnapshot
import com.aurocopilot.domain.computeGrantability
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * One open line to an ELM327-style OBD-II adapter. The shell hands in the analytics module's
 * `PolicedObdTransport` (ACR-O1's command policy), so this module gains no new edge, and the
 * adapter keeps its own allowlist on top ([ObdLiveVehicleAdapter.ALLOWED]).
 */
interface ObdLink : AutoCloseable {
    /** Sends [command] (no line ending) and returns the reply text. Throws on I/O failure or timeout. */
    fun send(command: String): String
}

/** Opens a line to the adapter the driver chose, or null when they have chosen none. */
fun interface ObdLinkOpener {
    fun open(): ObdLink?
}

/** One SAE J1979 mode-01 parameter this adapter decodes, and the capability it becomes. */
data class ObdPid(
    val pid: Int,
    val capabilityId: String,
    val category: String,
    val unit: String,
    val dataBytes: Int,
    val decode: (IntArray) -> Double,
    /** ACR-D2 (ADR-119): how often it is polled within the per-cycle budget. */
    val tier: PollTier = PollTier.ROTATING,
    /** The request; a mode-01 PID by default. ATRV is the one AT query (ACR-D2). */
    val command: String = "01%02X".format(pid),
    /** A non-mode-01 reply parser (ATRV); null = the mode-01 byte decoder. */
    val parse: ((String) -> Double?)? = null,
)

/**
 * ACR-D2 (ADR-119): the polling tiers. FAST signals every cycle; ROTATING ones share what is left of
 * the [ObdLiveVehicleAdapter.MAX_REQUESTS_PER_CYCLE] budget in turn; MINUTE counters once a minute.
 * Each tier's readings age out on its own clock — a value polled every few cycles is not "too old"
 * after one, and nothing is served older than its tier allows.
 */
enum class PollTier(val maxSampleAge: java.time.Duration) {
    FAST(java.time.Duration.ofSeconds(10)),
    ROTATING(java.time.Duration.ofSeconds(30)),
    MINUTE(java.time.Duration.ofSeconds(150)),
}

/** Where the live link stands. Closed set; the shell states each in words. */
enum class ObdLinkState { NO_ADAPTER_CHOSEN, CONNECTED, PERMISSION_NEEDED, UNREACHABLE, UNREADABLE }

/**
 * Head-unit rung (ADR-098): a READ-ONLY [VehicleAdapter] over an OBD-II adapter's live data, for
 * Android head units that have no `android.car` (the user's "Android head units" choice). No
 * `android.car` import, no Android import: pure JVM, host-testable.
 *
 * - **Discovery is the car's own answer.** [connect] asks mode 01 PIDs 00/20/40 which PIDs the car
 *   supports; only those in [PIDS] become capabilities. Nothing is assumed present.
 * - **Reads never wait on Bluetooth.** The I/O ([connect], [poll], [disconnect] — blocking, off the
 *   main thread) holds its own lock; reads take only the state lock, which no I/O is held under.
 *   [getProperty] serves the last polled sample only while it is younger than [maxSampleAge]; an
 *   older one is refused (VEHICLE_ERROR), never shown as current. Value streams do not replay, so a
 *   late subscriber never receives an old sample as a new one.
 * - **Failures are reported.** A PID that stops answering (NO DATA, a malformed or short reply)
 *   puts one VEHICLE_ERROR on [subscriptionErrors] when it starts failing (ADR-019 D1), not one per
 *   poll; a lost link closes the line and reports too.
 * - **Grants are computed (spec §4).** [linkProtection] is the protection level of the permission
 *   that opens the link (BLUETOOTH_CONNECT is DANGEROUS on API 31+); `grantableToThisApp` comes from
 *   [permissions] through `computeGrantability`, never hard-coded.
 * - **Writes are refused.** Every capability is read-only; `setProperty`/`executeCommand` answer
 *   REPORTED_FAILURE / CAPABILITY_ERROR. Climate tools therefore find no capability on a head unit.
 * - **Driving state from speed — this adapter only (ACR-H1, ADR-099, the user's decision).** A head
 *   unit has no platform driving-state service, and ADR-062's "never from speed" left it locked for
 *   good. Here, and only here: a FRESH speed reading of exactly 0 held for [parkedAfter] → PARKED;
 *   any fresh non-zero reading → DRIVING; a missing, stale or unsupported speed, a lost link, or no
 *   link → UNKNOWN (restrictive). Inside the hold window the state stays DRIVING if it was, else
 *   UNKNOWN — never PARKED early. The AAOS adapter still reads the platform service only.
 */
class ObdLiveVehicleAdapter(
    private val opener: ObdLinkOpener,
    private val permissions: PermissionState,
    private val linkProtection: ProtectionLevel = ProtectionLevel.DANGEROUS,
    private val clock: () -> Instant = { Instant.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val maxSampleAge: Duration = DEFAULT_MAX_SAMPLE_AGE,
    private val parkedAfter: Duration = DEFAULT_PARKED_AFTER,
    private val maxReadingGap: Duration = DEFAULT_MAX_READING_GAP,
    private val watchdogTick: Duration = Duration.ofSeconds(1),
    watchdogScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : VehicleAdapter, AutoCloseable {

    private val _drivingStateUpdates = MutableStateFlow(UxMode.UNKNOWN)

    /** When the current unbroken run of fresh zero-speed readings began (stateLock). */
    private var stationarySince: Instant? = null

    /** When the last fresh speed reading arrived (stateLock); null when the run is broken. */
    private var lastSpeedAt: Instant? = null

    /** Serialises the Bluetooth I/O. Never taken by a read. */
    private val ioLock = Any()

    /** Guards [supported], [samples] and [failing]. Never held across I/O. */
    private val stateLock = Any()

    private var link: ObdLink? = null // guarded by ioLock
    private var supported: List<ObdPid> = emptyList()
    private var rotation = 0 // stateLock: the next ROTATING index
    private var rotating = false // stateLock: whether the last cycle had to take ROTATING signals in turn
    private val minuteDue = HashMap<String, Instant>() // stateLock: when each MINUTE pid is next due
    private val samples = HashMap<String, Pair<Value, Instant>>()
    private val failing = HashSet<String>()
    private val flows: Map<String, MutableSharedFlow<Value>> =
        (PIDS + ADAPTER_VOLTAGE).associate { it.capabilityId to MutableSharedFlow(replay = 0, extraBufferCapacity = EVENT_BUFFER_CAPACITY) }
    private val errors = MutableSharedFlow<VehicleError>(extraBufferCapacity = EVENT_BUFFER_CAPACITY)

    @Volatile var linkState: ObdLinkState = ObdLinkState.NO_ADAPTER_CHOSEN
        private set

    /**
     * Opens the link, configures the adapter and discovers the car's supported PIDs (blocking I/O).
     * Discovery that finds nothing leaves the adapter with no capabilities — honest absence.
     */
    fun connect(): ObdLinkState = synchronized(ioLock) {
        closeLink()
        // Guardian B1: from here the link is gone, so whatever follows — success or any failure exit —
        // starts from UNKNOWN; a failed reconnect can never leave the stream at PARKED.
        updateDrivingState(null, clock())
        if (closed) return linkState(ObdLinkState.NO_ADAPTER_CHOSEN)
        val opened = try {
            opener.open() ?: return linkState(ObdLinkState.NO_ADAPTER_CHOSEN)
        } catch (e: SecurityException) {
            return linkState(ObdLinkState.PERMISSION_NEEDED)
        } catch (e: Exception) {
            return linkState(ObdLinkState.UNREACHABLE)
        }
        try {
            for (command in ObdCommandPolicy.SETUP) {
                if (send(opened, command).contains('?')) {
                    opened.close()
                    return linkState(ObdLinkState.UNREADABLE)
                }
            }
            val found = discoverSupported(opened)
            // ACR-D2: the adapter's own voltage reading, offered only when it answers one.
            // Guardian F2: an adapter that cannot answer is "no voltage"; a POLICY refusal stays loud.
            val voltage = try {
                parseAtrv(send(opened, ObdCommandPolicy.READ_ADAPTER_VOLTAGE)) != null
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: ObdCommandNotAllowedException) {
                throw e
            } catch (e: Exception) {
                false
            }
            link = opened
            synchronized(stateLock) {
                supported = PIDS.filter { it.pid in found } + (if (voltage) listOf(ADAPTER_VOLTAGE) else emptyList())
                failing.clear()
                rotation = 0
                minuteDue.clear()
            }
            updateDrivingState(null, clock())
            linkState(ObdLinkState.CONNECTED)
        } catch (e: IllegalArgumentException) {
            // A command-POLICY refusal (ObdCommandRefusedException) is a defect in the command
            // list, never an unreachable adapter: loud, as ADR-091 settled for the codes source.
            opened.close()
            throw e
        } catch (e: ObdCommandNotAllowedException) {
            opened.close()
            throw e
        } catch (e: SecurityException) {
            opened.close()
            linkState(ObdLinkState.PERMISSION_NEEDED)
        } catch (e: Exception) {
            opened.close()
            linkState(ObdLinkState.UNREACHABLE)
        }
    }

    /**
     * Reads every supported PID once (blocking I/O) and publishes the samples. A PID that does not
     * answer keeps no new sample (its old one ages out) and is reported once when it starts failing;
     * a lost link closes the line, reports a VEHICLE_ERROR, and the next [connect] starts over.
     */
    fun poll() {
        val published = mutableListOf<Pair<String, Value>>()
        val reported = mutableListOf<VehicleError>()
        synchronized(ioLock) {
            if (closed) return
            val open = link ?: return
            val pids = synchronized(stateLock) { scheduleCycle(clock()) }
            try {
                for (pid in pids) {
                    val value = PidDecoder.decode(pid, send(open, pid.command))
                    val at = clock()
                    synchronized(stateLock) {
                        if (value != null) {
                            samples[pid.capabilityId] = value to at
                            failing.remove(pid.capabilityId)
                        } else if (failing.add(pid.capabilityId)) {
                            reported += newError(ErrorType.VEHICLE_ERROR, "OBD-II PID '${pid.capabilityId}' gave no readable reply")
                        }
                    }
                    if (value != null) published += pid.capabilityId to value
                }
                val speed = published.firstOrNull { it.first == SPEED_ID }?.second as? Value.NumberValue
                updateDrivingState(speed?.v, clock())
            } catch (e: IllegalArgumentException) {
                updateDrivingState(null, clock())
                throw e
            } catch (e: ObdCommandNotAllowedException) {
                updateDrivingState(null, clock())
                throw e
            } catch (e: Exception) {
                closeLink()
                linkState = if (e is SecurityException) ObdLinkState.PERMISSION_NEEDED else ObdLinkState.UNREACHABLE
                updateDrivingState(null, clock())
                reported += newError(ErrorType.VEHICLE_ERROR, "OBD-II link lost: ${e.javaClass.simpleName}")
            }
        }
        for ((id, value) in published) flows[id]?.tryEmit(value)
        for (error in reported) errors.tryEmit(error)
    }

    /** Closes the link (the driver removed the adapter; blocking). Capabilities stay as discovered; reads age out. */
    fun disconnect() = synchronized(ioLock) {
        closeLink()
        linkState = ObdLinkState.NO_ADAPTER_CHOSEN
        updateDrivingState(null, clock())
    }

    /**
     * ADR-099: lends the open link to the stored-codes read — one ELM327 cannot serve two Bluetooth
     * connections. Each send is serialised with polling under the I/O lock; closing the borrowed
     * link does nothing (the adapter owns it). Null when no link is open. The borrower must police
     * its commands: the graph hands it only to `Obd2DiagnosticsSource`, which wraps every transport
     * in ACR-O1's `PolicedObdTransport`.
     */
    fun borrowedLink(): ObdLink? {
        if (synchronized(ioLock) { link } == null) return null
        return object : ObdLink {
            override fun send(command: String): String {
                // Policed here too (guardian): AT setup and ACR-O1's read-only modes 01-03 only, so a
                // future borrower that skipped Obd2DiagnosticsSource still cannot reach mode 04+.
                // ACR-P1: ACR-O1's one read-only allowlist (setup + modes 01-03; never mode 04).
                if (!ObdCommandPolicy.isAllowed(command)) throw ObdCommandNotAllowedException(command)
                return synchronized(ioLock) { (link ?: throw IOException("the OBD-II link is closed")).send(command) }
            }

            override fun close() = Unit
        }
    }

    /**
     * ACR-H1: the speed-derived answer, and only while the speed reading behind it is still fresh —
     * a car whose last reading has aged out is UNKNOWN even if polling stopped without a failure.
     */
    override fun drivingState(): UxMode {
        val at = synchronized(stateLock) { samples[SPEED_ID]?.second }
        val fresh = at != null && !olderThan(at, clock(), maxSampleAge)
        return if (fresh) _drivingStateUpdates.value else UxMode.UNKNOWN
    }

    override val drivingStateUpdates: StateFlow<UxMode> = _drivingStateUpdates.asStateFlow()

    /**
     * Guardian B3 (ADR-063: "a dead source is restrictive, not frozen stale"): when no speed reading
     * has arrived for [maxReadingGap] — polling stopped, or a read hangs — the STREAM goes UNKNOWN
     * too, not only [drivingState]. Takes only the state lock, never the I/O lock a hung read holds.
     */
    private fun expireIfUnseen() {
        synchronized(stateLock) {
            val last = lastSpeedAt
            if (_drivingStateUpdates.value != UxMode.UNKNOWN && (last == null || olderThan(last, clock(), maxReadingGap))) {
                stationarySince = null
                _drivingStateUpdates.value = UxMode.UNKNOWN
            }
        }
    }

    private val watchdog = watchdogScope.launch {
        while (true) {
            delay(watchdogTick.toMillis())
            expireIfUnseen()
        }
    }

    /** Stops the watchdog and closes the link (the graph closes its adapter on rebind or teardown). */
    override fun close() {
        closed = true
        watchdog.cancel()
        disconnect()
    }

    /** After [close] the adapter is spent: [connect] and [poll] do nothing, so no state can revive without the watchdog. */
    @Volatile private var closed = false

    /**
     * [speed] is this poll's fresh reading in m/s, or null when there is none. A reading that follows
     * a gap longer than [maxReadingGap] starts from nothing (guardian B2): nothing seen in the gap
     * counts toward the hold, and DRIVING is not carried across it either.
     */
    private fun updateDrivingState(speed: Double?, at: Instant) {
        synchronized(stateLock) {
            val last = lastSpeedAt
            val afterGap = last == null || olderThan(last, at, maxReadingGap)
            if (afterGap) stationarySince = null
            val previous = if (afterGap) UxMode.UNKNOWN else _drivingStateUpdates.value
            lastSpeedAt = if (speed == null || speed.isNaN()) null else at
            _drivingStateUpdates.value = when {
                speed == null || speed.isNaN() -> {
                    stationarySince = null
                    UxMode.UNKNOWN
                }
                speed > 0.0 -> {
                    stationarySince = null
                    UxMode.DRIVING
                }
                else -> {
                    val since = stationarySince ?: at.also { stationarySince = it }
                    when {
                        Duration.between(since, at) >= parkedAfter -> UxMode.PARKED
                        previous == UxMode.DRIVING -> UxMode.DRIVING
                        else -> UxMode.UNKNOWN
                    }
                }
            }
        }
    }

    override fun getCapabilities(): List<VehicleCapability> =
        synchronized(stateLock) { supported }.map { pid ->
            val capability = capabilityOf(pid)
            // spec §4 pure rule (as amended by ADR-095), the same call the AAOS adapter makes.
            capability.copy(grantableToThisApp = computeGrantability(capability, permissions))
        }

    override fun getProperty(id: String): Value {
        val (known, sample) = synchronized(stateLock) {
            (supported.any { it.capabilityId == id }) to samples[id]
        }
        if (!known) {
            throw VehicleAdapterException(newError(ErrorType.CAPABILITY_ERROR, "getProperty: '$id' is not a PID this car supports"))
        }
        val (value, at) = sample
            ?: throw VehicleAdapterException(newError(ErrorType.VEHICLE_ERROR, "getProperty: no reading of '$id' yet"))
        if (olderThan(at, clock(), ageLimit(id))) {
            throw VehicleAdapterException(newError(ErrorType.VEHICLE_ERROR, "getProperty: last reading of '$id' is too old"))
        }
        return value
    }

    override fun subscribeToProperty(id: String): Flow<Value> = flows[id]?.asSharedFlow() ?: emptyFlow()

    override val subscriptionErrors: SharedFlow<VehicleError> = errors.asSharedFlow()

    override fun setProperty(id: String, value: Value): VehicleCommandResult =
        refused(idGenerator(), idGenerator(), "setProperty: the OBD-II adapter is read-only ('$id')")

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
        refused(cmd.commandId, cmd.correlationId, "executeCommand: the OBD-II adapter is read-only ('${cmd.capability}')")

    override fun getVehicleState(): VehicleStateSnapshot {
        val now = clock()
        val (pids, held) = synchronized(stateLock) { supported to HashMap(samples) }
        return pids.mapNotNull { pid ->
            val (value, at) = held[pid.capabilityId] ?: return@mapNotNull null
            pid.capabilityId to VehicleState(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                propertyId = pid.capabilityId,
                desired = null,
                current = value,
                reported = value,
                // An adapter never self-verifies (spec §8).
                verified = null,
                consistent = true,
                freshness = at,
                status = if (olderThan(at, now, ageLimitOf(pid))) StateStatus.STALE else StateStatus.FRESH,
            )
        }.toMap()
    }

    // ---- internals ----

    /**
     * Whether [from] is more than [limit] before [to]. A NEGATIVE age (the wall clock jumped backwards,
     * e.g. a time sync) counts as too old, never as fresh (guardian re-audit).
     */
    private fun olderThan(from: Instant, to: Instant, limit: Duration): Boolean {
        val age = Duration.between(from, to)
        return age.isNegative || age > limit
    }

    /**
     * The configured limit for FAST signals. A slower tier's readings may be as old as its own cadence —
     * but a ROTATING signal keeps the configured limit whenever every supported signal fits one cycle
     * (guardian F1: an ordinary car's coolant or fuel level is not served older than before ACR-D2).
     */
    private fun ageLimitOf(pid: ObdPid): Duration = when {
        pid.tier == PollTier.FAST -> maxSampleAge
        pid.tier == PollTier.ROTATING && !synchronized(stateLock) { rotating } -> maxSampleAge
        else -> maxOf(maxSampleAge, pid.tier.maxSampleAge)
    }

    private fun ageLimit(id: String): Duration = synchronized(stateLock) { supported.firstOrNull { it.capabilityId == id } }
        ?.let(::ageLimitOf) ?: maxSampleAge

    private fun linkState(state: ObdLinkState): ObdLinkState {
        linkState = state
        return state
    }

    /**
     * ACR-D2 (ADR-119): this cycle's requests, never more than [MAX_REQUESTS_PER_CYCLE]. Every FAST
     * signal (speed, RPM, throttle, load — speed also drives the driving state), every MINUTE counter
     * that is due, then ROTATING signals in turn with what is left. When everything supported fits
     * (the usual car), everything is polled every cycle, exactly as before this rung.
     */
    private fun scheduleCycle(now: Instant): List<ObdPid> {
        val fast = supported.filter { it.tier == PollTier.FAST }
        val minute = supported.filter { it.tier == PollTier.MINUTE && !(minuteDue[it.capabilityId]?.isAfter(now) ?: false) }
        val rotating = supported.filter { it.tier == PollTier.ROTATING }
        val chosen = (fast + minute).take(MAX_REQUESTS_PER_CYCLE).toMutableList()
        for (pid in minute) if (pid in chosen) minuteDue[pid.capabilityId] = now.plusSeconds(60)
        val slots = MAX_REQUESTS_PER_CYCLE - chosen.size
        // Guardian F1: only a cycle that really rotates earns the longer ROTATING age limit.
        this.rotating = rotating.size > slots
        if (rotating.size <= slots) {
            chosen += rotating
        } else if (slots > 0) {
            repeat(slots) { i -> chosen += rotating[(rotation + i) % rotating.size] }
            rotation = (rotation + slots) % rotating.size
        }
        return chosen
    }

    private fun closeLink() {
        runCatching { link?.close() }
        link = null
    }

    private fun send(open: ObdLink, command: String): String {
        // The read-only allowlist, narrowed: the live poll itself sends only setup, mode-01 PIDs and
        // (ACR-D2) the adapter's voltage query.
        val ownCommand = command in ObdCommandPolicy.SETUP || MODE_01.matches(command) || command == ObdCommandPolicy.READ_ADAPTER_VOLTAGE
        if (!ObdCommandPolicy.isAllowed(command) || !ownCommand) {
            throw ObdCommandNotAllowedException(command)
        }
        return open.send(command)
    }

    /** PIDs 00, 20 and 40 each answer a 32-bit mask of the next 32; bit 0 says whether to ask on. */
    private fun discoverSupported(open: ObdLink): Set<Int> {
        val found = HashSet<Int>()
        for (base in listOf(0x00, 0x20, 0x40)) {
            val mask = PidDecoder.supportMask(base, send(open, "01%02X".format(base))) ?: break
            for (bit in 0 until 32) {
                if (mask and (1L shl (31 - bit)) != 0L) found += base + bit + 1
            }
            if (base + 0x20 !in found) break
        }
        return found
    }

    private fun capabilityOf(pid: ObdPid) = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = pid.capabilityId,
        category = pid.category,
        readable = true,
        writable = false,
        supported = true,
        // The protection level of the permission that opens the link; no car permission exists here.
        protectionLevel = linkProtection,
        safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
        // Replaced in getCapabilities by computeGrantability (spec §4); never served as is.
        grantableToThisApp = false,
        dataType = CapabilityDataType.FLOAT,
        unit = pid.unit,
        source = CapabilitySource.SYSTEM,
        // Telemetry is context, never a tool target (ACR-070).
        contextOnly = true,
    )

    private fun refused(commandId: UUID, correlationId: UUID, detail: String): VehicleCommandResult {
        val error = newError(ErrorType.CAPABILITY_ERROR, detail, correlationId)
        return VehicleCommandResult(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = commandId,
            correlationId = correlationId,
            outcome = CommandOutcome.REPORTED_FAILURE,
            reportedValue = null,
            errorRef = error.errorId,
            timestamp = clock(),
        )
    }

    private fun newError(type: ErrorType, detail: String, correlationId: UUID? = null) = VehicleError(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        errorId = idGenerator(),
        type = type,
        // Logged only, never shown to the user (Part 21 propagation rule).
        internalDetail = detail,
        userTemplateKey = "error.${type.name.lowercase()}",
        correlationId = correlationId,
        layer = ErrorLayer.L8,
        timestamp = clock(),
    )

    companion object {
        /** The only data command this adapter sends: a mode-01 (current data) request for one PID. */
        val MODE_01 = Regex("01[0-9A-F]{2}")

        /** ACR-H1: how long a fresh zero-speed run must last before the car counts as parked (the user's 5 s). */
        val DEFAULT_PARKED_AFTER: Duration = Duration.ofSeconds(5)

        /**
         * Guardian B2/B3: speed readings further apart than this are a gap — the hold restarts, and with
         * no reading for this long the stream goes UNKNOWN. Polls run every second; 4 s leaves room for a
         * slow adapter's full PID round (HARDWARE DEPENDENT — measured in the device session).
         */
        val DEFAULT_MAX_READING_GAP: Duration = Duration.ofSeconds(4)

        private const val SPEED_ID = "VEHICLE_SPEED"

        /** A sample older than this is refused rather than shown as the car's current value. */
        val DEFAULT_MAX_SAMPLE_AGE: Duration = Duration.ofSeconds(10)

        private fun percent(b: IntArray) = b[0] * 100.0 / 255.0

        /** SAE J1979 fuel trim: `b0 × 100/128 − 100` %. */
        private fun trim(b: IntArray) = b[0] * 100.0 / 128.0 - 100.0

        /** ACR-D2: at most this many requests per poll cycle (ACR-O1's 8 per 1 s; HARDWARE DEPENDENT). */
        const val MAX_REQUESTS_PER_CYCLE: Int = 8

        /** ELM327 `ATRV`: "12.6V" (a decimal and a V); anything else is no reading. */
        internal fun parseAtrv(reply: String): Double? =
            Regex("""^(\d{1,2}(?:\.\d{1,2})?)V$""").find(ObdReply.lines(reply).firstOrNull().orEmpty())
                ?.groupValues?.get(1)?.toDouble()?.takeIf { it in 0.0..30.0 }

        /** ACR-D2: the adapter's reading at its own OBD pin 16 — not the car's. */
        val ADAPTER_VOLTAGE: ObdPid = ObdPid(
            pid = -1, capabilityId = "ADAPTER_SUPPLY_VOLTAGE", category = "ENERGY", unit = "V", dataBytes = 0,
            decode = { 0.0 }, tier = PollTier.ROTATING, command = ObdCommandPolicy.READ_ADAPTER_VOLTAGE, parse = ::parseAtrv,
        )

        /**
         * The decoded PIDs (SAE J1979 mode 01 formulas). Capability ids are the analytics metric ids,
         * so `MetricBindings.DEFAULT` binds them; units are the bindings' own.
         */
        val PIDS: List<ObdPid> = listOf(
            ObdPid(0x04, "ENGINE_LOAD", "POWERTRAIN", "%", 1, ::percent, tier = PollTier.FAST),
            ObdPid(0x05, "COOLANT_TEMP", "POWERTRAIN", "°C", 1, decode = { b -> b[0] - 40.0 }),
            ObdPid(0x0C, "ENGINE_RPM", "POWERTRAIN", "rpm", 2, { b -> (b[0] * 256 + b[1]) / 4.0 }, tier = PollTier.FAST),
            // km/h on the wire; the platform's (and the binding's) unit is m/s.
            ObdPid(0x0D, "VEHICLE_SPEED", "DRIVING", "m/s", 1, { b -> b[0] / 3.6 }, tier = PollTier.FAST),
            ObdPid(0x11, "THROTTLE_POSITION", "POWERTRAIN", "%", 1, ::percent, tier = PollTier.FAST),
            ObdPid(0x2F, "FUEL_LEVEL", "POWERTRAIN", "%", 1, ::percent),
            ObdPid(0x46, "AMBIENT_TEMP", "ENVIRONMENT", "°C", 1, decode = { b -> b[0] - 40.0 }),
            ObdPid(0x5E, "ENGINE_FUEL_RATE", "POWERTRAIN", "L/h", 2, decode = { b -> (b[0] * 256 + b[1]) / 20.0 }),
            // ACR-D2 (ADR-119): decoded only when the car's own support masks list them.
            ObdPid(0x06, "SHORT_FUEL_TRIM_B1", "POWERTRAIN", "%", 1, ::trim),
            ObdPid(0x07, "LONG_FUEL_TRIM_B1", "POWERTRAIN", "%", 1, ::trim),
            ObdPid(0x08, "SHORT_FUEL_TRIM_B2", "POWERTRAIN", "%", 1, ::trim),
            ObdPid(0x09, "LONG_FUEL_TRIM_B2", "POWERTRAIN", "%", 1, ::trim),
            ObdPid(0x0B, "INTAKE_MANIFOLD_PRESSURE", "POWERTRAIN", "kPa", 1, decode = { b -> b[0].toDouble() }),
            ObdPid(0x0E, "TIMING_ADVANCE", "POWERTRAIN", "°", 1, decode = { b -> b[0] / 2.0 - 64.0 }),
            ObdPid(0x0F, "INTAKE_AIR_TEMP", "POWERTRAIN", "°C", 1, decode = { b -> b[0] - 40.0 }),
            ObdPid(0x10, "MAF_AIR_FLOW", "POWERTRAIN", "g/s", 2, decode = { b -> (b[0] * 256 + b[1]) / 100.0 }),
            ObdPid(0x1F, "RUN_TIME_SINCE_START", "POWERTRAIN", "s", 2, { b -> (b[0] * 256 + b[1]).toDouble() }, tier = PollTier.MINUTE),
            ObdPid(0x21, "DISTANCE_WITH_MIL_ON", "POWERTRAIN", "km", 2, { b -> (b[0] * 256 + b[1]).toDouble() }, tier = PollTier.MINUTE),
            ObdPid(0x33, "BAROMETRIC_PRESSURE", "ENVIRONMENT", "kPa", 1, decode = { b -> b[0].toDouble() }),
            ObdPid(0x42, "CONTROL_MODULE_VOLTAGE", "ENERGY", "V", 2, decode = { b -> (b[0] * 256 + b[1]) / 1000.0 }),
            ObdPid(0x5C, "ENGINE_OIL_TEMP", "POWERTRAIN", "°C", 1, decode = { b -> b[0] - 40.0 }),
        )
    }
}

/** A command outside the adapter's own allowlist: a defect in this class, so it is loud. */
class ObdCommandNotAllowedException(command: String) :
    IllegalStateException("OBD command '$command' is outside the live-data allowlist")

/**
 * Mode-01 reply decoding, fail-closed: a reply that is not exactly `41 <pid> <n data bytes>` in hex
 * is no reading (null) — never a partial or guessed value.
 */
object PidDecoder {
    private const val HEX = "0123456789ABCDEF"

    /** The data bytes of the first well-formed `41 <pid>` line in [reply], or null. */
    fun dataBytes(pid: Int, count: Int, reply: String): IntArray? {
        val prefix = "41%02X".format(pid)
        val line = ObdReply.lines(reply).firstOrNull { it.startsWith(prefix) } ?: return null
        val data = line.drop(prefix.length)
        if (data.length != count * 2 || data.any { it !in HEX }) return null
        return IntArray(count) { data.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    fun decode(pid: ObdPid, reply: String): Value? {
        pid.parse?.let { parser -> return parser(reply)?.let(Value::NumberValue) }
        return dataBytes(pid.pid, pid.dataBytes, reply)?.let { Value.NumberValue(pid.decode(it)) }
    }

    /** The 32-bit supported-PID mask a PID-00/20/40 reply carries; ECUs answering separately are OR-ed. */
    fun supportMask(base: Int, reply: String): Long? {
        val prefix = "41%02X".format(base)
        val masks = ObdReply.lines(reply)
            .filter { it.startsWith(prefix) }
            .mapNotNull { line ->
                val data = line.drop(prefix.length)
                if (data.length != 8 || data.any { it !in HEX }) null else data.toLong(16)
            }
        return if (masks.isEmpty()) null else masks.reduce { a, b -> a or b }
    }
}

/** Readings and errors a slow subscriber may fall behind by. */
private const val EVENT_BUFFER_CAPACITY: Int = 64
