package com.aurocopilot.vehicleintegration

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.Value.NumberValue
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Plan Phase 5: a deterministic SIMULATED vehicle — the emulator-first data source that makes every
 * vehicle surface demonstrable without OBD-II hardware or VHAL injection (which the API-35 `user`
 * image refuses: ADR-062).
 *
 * ## What it is, and what it must never be mistaken for
 *
 * Every value here is SYNTHETIC. The adapter itself cannot carry that fact across the frozen
 * `VehicleState` wire shape (there is no provenance field, and adding one is an ACR), so the fact
 * lives at the BINDING: whoever constructs this adapter must declare the data origin as simulated
 * (`AuroCopilotGraph.dataOrigin`), and every surface reads that declaration. A simulated value is
 * never presented as a measurement.
 *
 * ## Deterministic, not random
 *
 * Telemetry is a pure function of time-since-start over a fixed [DriveProfile] loop, so the same
 * clock readings give the same samples, trips and scores — analytics computed over it are
 * reproducible, which random noise would make meaningless. The loop contains one hard acceleration
 * and one hard braking event by construction, so the driving-score components have something real
 * to measure.
 *
 * ## Internal consistency
 *
 * Odometer is the trapezoidal integral of speed between [advance] calls; fuel falls with distance at
 * [FUEL_PERCENT_PER_KM]; RPM follows speed; gear is PARK exactly while the profile is parked;
 * coolant warms from ambient with a first-order curve; driving state is DRIVING exactly while the
 * simulated gear is not PARK — a stop at a light still restricts, as AAOS's IDLING state does.
 * Here the simulator plays the role CarDrivingStateService plays on a real image (ADR-062 D1's
 * "never inferred from gear or speed" rule is about inferring the PLATFORM's state; in a
 * simulation there is no other owner of it).
 *
 * ## Writes
 *
 * Climate and audio delegate to [MockVehicleAdapter], whose apply-then-verify semantics are the ones
 * the whole deterministic rung is proven on: a demo write is verified against SIMULATED state, so a
 * "Done" here means the simulated cabin changed — never a physical one. Telemetry is read-only.
 */
class ScriptedDriveVehicleAdapter(
    private val clock: () -> Instant = { Instant.now() },
    private val profile: DriveProfile = DriveProfile.STANDARD_LOOP,
    idGenerator: () -> UUID = { UUID.randomUUID() },
    /** OBD-UI warnings: the demo scenario — where the simulated tank starts. */
    private val scenario: DriveScenario = DriveScenario.STANDARD,
) : VehicleAdapter {

    private val comfort = MockVehicleAdapter(clock = clock, idGenerator = idGenerator)
    private val lock = Any()
    private val start: Instant = clock()
    private var lastAdvance: Instant = start
    private var odometerKm: Double = INITIAL_ODOMETER_KM
    private var current: Map<String, Value> = emptyMap()

    private val telemetryFlows: Map<String, MutableSharedFlow<Value>> =
        TELEMETRY_CAPABILITIES.associate { it.id to MutableSharedFlow<Value>(replay = 1, extraBufferCapacity = TELEMETRY_BUFFER_CAPACITY) }

    private val _drivingStateUpdates = MutableStateFlow(UxMode.PARKED)

    init {
        advance(start)
    }

    /**
     * Moves the simulation to [now] and emits one sample per telemetry signal — a CONTINUOUS
     * property's update, so a constant cruise still produces samples (the analytics engine ignores
     * gaps longer than 10 s). Time never runs backwards: an earlier [now] is ignored.
     */
    fun advance(now: Instant = clock()) {
        val snapshot = synchronized(lock) {
            if (now.isBefore(lastAdvance)) return
            val previousSpeed = profile.speedAt(secondsSince(lastAdvance))
            val t = secondsSince(now)
            val speed = profile.speedAt(t)
            val dtSeconds = Duration.between(lastAdvance, now).toMillis() / 1000.0
            odometerKm += (previousSpeed + speed) / 2.0 * dtSeconds / 1000.0
            lastAdvance = now
            val travelledKm = odometerKm - INITIAL_ODOMETER_KM
            val parked = profile.isParkedAt(t)
            val fuel = (scenario.initialFuelPercent - travelledKm * FUEL_PERCENT_PER_KM).coerceAtLeast(0.0)
            current = mapOf(
                SPEED to NumberValue(speed),
                RPM to NumberValue(rpmFor(speed, parked)),
                FUEL to NumberValue(fuel),
                // The SIMULATED vehicle's own warning rule — this simulator plays the platform, so
                // it is the one place a threshold may live. A real car's warning is the car's.
                FUEL_LOW to Value.BooleanValue(fuel < LOW_FUEL_WARNING_PERCENT),
                // The simulated vehicle's OWN figures, consistent with its fuel model: range is the
                // distance the remaining fuel covers at FUEL_PERCENT_PER_KM; fuel use is the same
                // per-km rate at the current speed (no idle burn, because the simulated level only
                // falls with distance). The simulator plays the platform; every value is SIMULATED.
                RANGE to NumberValue(fuel / FUEL_PERCENT_PER_KM * 1000.0),
                FUEL_RATE to NumberValue(if (parked) 0.0 else speed * 3.6 * LITRES_PER_KM),
                OIL to NumberValue(scenario.oilLevelCode.toDouble()),
                ODOMETER to NumberValue(odometerKm),
                GEAR to NumberValue(if (parked) GEAR_PARK else GEAR_DRIVE),
                IGNITION to NumberValue(IGNITION_ON),
                COOLANT to NumberValue(AMBIENT_C + (COOLANT_OPERATING_C - AMBIENT_C) * (1 - exp(-t / COOLANT_TIME_CONSTANT_S))),
                AMBIENT to NumberValue(AMBIENT_C),
            )
            _drivingStateUpdates.value = if (parked) UxMode.PARKED else UxMode.DRIVING
            current
        }
        snapshot.forEach { (id, value) -> telemetryFlows.getValue(id).tryEmit(value) }
    }

    /** Drives [advance] every [periodMs] until the calling coroutine is cancelled. */
    suspend fun run(periodMs: Long = DEFAULT_TICK_MS) {
        while (true) {
            advance()
            delay(periodMs)
        }
    }

    private fun secondsSince(instant: Instant): Double = Duration.between(start, instant).toMillis() / 1000.0

    private fun rpmFor(speedMps: Double, parked: Boolean): Double =
        if (parked || speedMps == 0.0) IDLE_RPM else (IDLE_RPM + speedMps * RPM_PER_MPS).coerceAtMost(MAX_RPM).let { Math.round(it).toDouble() }

    // ------------------------------------------------------------------ VehicleAdapter

    override fun getCapabilities(): List<VehicleCapability> = comfort.getCapabilities() + TELEMETRY_CAPABILITIES

    override fun getProperty(id: String): Value {
        if (id in telemetryFlows) {
            advance()
            return synchronized(lock) { current.getValue(id) }
        }
        return comfort.getProperty(id)
    }

    override fun subscribeToProperty(id: String): Flow<Value> = telemetryFlows[id] ?: comfort.subscribeToProperty(id)

    override fun setProperty(id: String, value: Value): VehicleCommandResult = comfort.setProperty(id, value)

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult = comfort.executeCommand(cmd)

    override val subscriptionErrors: SharedFlow<VehicleError> get() = comfort.subscriptionErrors

    override fun getVehicleState(): VehicleStateSnapshot = comfort.getVehicleState()

    override fun drivingState(): UxMode = _drivingStateUpdates.value

    override val drivingStateUpdates: StateFlow<UxMode> = _drivingStateUpdates.asStateFlow()

    companion object {
        const val SPEED = "VEHICLE_SPEED"
        const val RPM = "ENGINE_RPM"
        const val FUEL = "FUEL_LEVEL"
        const val ODOMETER = "ODOMETER"
        const val GEAR = "GEAR_SELECTION"
        const val IGNITION = "IGNITION_STATE"
        const val COOLANT = "COOLANT_TEMP"
        const val AMBIENT = "AMBIENT_TEMP"
        const val FUEL_LOW = "FUEL_LEVEL_LOW"
        const val RANGE = "RANGE_REMAINING"
        const val FUEL_RATE = "ENGINE_FUEL_RATE"
        const val OIL = "ENGINE_OIL_LEVEL"

        /** Simulated tank, so the fuel model has a volume: 0.14 %/km of 50 L = 0.07 L/km (7 L/100km). */
        const val SIM_TANK_LITRES = 50.0

        /** AOSP VehicleOilLevel codes the simulator uses. */
        const val OIL_LOW_CODE = 1
        const val OIL_NORMAL_CODE = 2

        /** The simulated vehicle's low-fuel warning point (a simulation constant). */
        const val LOW_FUEL_WARNING_PERCENT = 15.0

        /** AAOS `VehicleGear` codes — the same codes a real image reports for this property. */
        const val GEAR_PARK = 4.0
        const val GEAR_DRIVE = 8.0

        /** AAOS `VehicleIgnitionState.ON`. */
        const val IGNITION_ON = 4.0

        const val DEFAULT_TICK_MS = 1_000L
        const val INITIAL_ODOMETER_KM = 12_000.0
        const val INITIAL_FUEL_PERCENT = 72.0
        const val LOW_FUEL_SCENARIO_PERCENT = 12.0
        /** Simulation constant (≈ 7 L/100 km on a 50 L tank), not a vehicle specification. */
        const val FUEL_PERCENT_PER_KM = 0.14
        const val LITRES_PER_KM = FUEL_PERCENT_PER_KM / 100.0 * SIM_TANK_LITRES
        const val IDLE_RPM = 800.0
        const val RPM_PER_MPS = 110.0
        const val MAX_RPM = 3_500.0
        const val AMBIENT_C = 25.0
        const val COOLANT_OPERATING_C = 90.0
        const val COOLANT_TIME_CONSTANT_S = 240.0

        private fun telemetry(
            id: String,
            category: String,
            type: CapabilityDataType,
            unit: String?,
            // Defaults to the stricter level: where the AAOS catalog binds the same id this matches
            // it, so a simulated signal is never less restricted than the real binding it stands in
            // for; ids with no catalog binding (odometer, coolant, ambient, fuel rate) opt down explicitly.
            safetyLevel: String = SafetyLevel.SAFETY_RESTRICTED,
        ) = VehicleCapability(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = id,
            category = category,
            readable = true,
            writable = false,
            supported = true,
            protectionLevel = ProtectionLevel.NORMAL,
            safetyLevel = safetyLevel,
            grantableToThisApp = true,
            dataType = type,
            unit = unit,
            source = CapabilitySource.SYSTEM,
        )

        /**
         * The simulated telemetry set. Ids are the ANALYTICS metric ids (`MetricIds` /
         * `MetricBindings.DEFAULT`), so every signal reaches the dashboard. This is not a copy of the
         * AAOS catalog: ODOMETER, COOLANT_TEMP and AMBIENT_TEMP have no AAOS catalog binding yet,
         * FUEL_LEVEL is FLOAT here (a percentage that falls continuously) where the catalog types it
         * INT, units are stated where the catalog leaves them null, and protection is NORMAL
         * because no platform permission guards a simulation. Safety levels are never LESS strict
         * than the catalog's for the same id.
         */
        val TELEMETRY_CAPABILITIES: List<VehicleCapability> = listOf(
            telemetry(SPEED, "DRIVING", CapabilityDataType.FLOAT, "m/s"),
            telemetry(RPM, "POWERTRAIN", CapabilityDataType.INT, "rpm"),
            telemetry(FUEL, "POWERTRAIN", CapabilityDataType.FLOAT, "%"),
            telemetry(ODOMETER, "CHASSIS", CapabilityDataType.FLOAT, "km", SafetyLevel.NON_CRITICAL),
            telemetry(GEAR, "POWERTRAIN", CapabilityDataType.INT, null),
            telemetry(IGNITION, "POWERTRAIN", CapabilityDataType.INT, null),
            telemetry(COOLANT, "POWERTRAIN", CapabilityDataType.FLOAT, "°C", SafetyLevel.NON_CRITICAL),
            telemetry(AMBIENT, "ENVIRONMENT", CapabilityDataType.FLOAT, "°C", SafetyLevel.NON_CRITICAL),
            telemetry(FUEL_LOW, "POWERTRAIN", CapabilityDataType.BOOLEAN, null),
            telemetry(RANGE, "POWERTRAIN", CapabilityDataType.FLOAT, "m"),
            telemetry(FUEL_RATE, "POWERTRAIN", CapabilityDataType.FLOAT, "L/h", SafetyLevel.NON_CRITICAL),
            telemetry(OIL, "POWERTRAIN", CapabilityDataType.INT, null),
        )
    }
}

/**
 * OBD-UI warnings: the closed set of simulator demo scenarios (selected at build time with
 * `-Paaos.simScenario`, debug only). Every value stays SIMULATED; a scenario only moves where the
 * simulated tank starts, so the low-fuel warning can be demonstrated without driving for an hour.
 */
enum class DriveScenario(val initialFuelPercent: Double, val oilLevelCode: Int) {
    STANDARD(ScriptedDriveVehicleAdapter.INITIAL_FUEL_PERCENT, ScriptedDriveVehicleAdapter.OIL_NORMAL_CODE),
    LOW_FUEL(ScriptedDriveVehicleAdapter.LOW_FUEL_SCENARIO_PERCENT, ScriptedDriveVehicleAdapter.OIL_NORMAL_CODE),

    /** The simulated vehicle reports its oil level as LOW (its own classification). */
    LOW_OIL(ScriptedDriveVehicleAdapter.INITIAL_FUEL_PERCENT, ScriptedDriveVehicleAdapter.OIL_LOW_CODE),
}

/**
 * A looping, piecewise speed profile. Each [Segment] ramps linearly from [Segment.fromMps] to
 * [Segment.toMps]; a cruise segment adds a fixed, deterministic sinusoidal wobble so speed
 * consistency is measurable without randomness.
 */
class DriveProfile(val segments: List<Segment>) {

    data class Segment(
        val seconds: Double,
        val fromMps: Double,
        val toMps: Double,
        val wobbleMps: Double = 0.0,
        /** In PARK (gear P). A stop at a light is NOT parked: the gear stays in DRIVE. */
        val parked: Boolean = false,
    ) {
        init {
            require(seconds > 0) { "segment duration must be positive" }
            require(fromMps >= 0 && toMps >= 0) { "speeds must be non-negative" }
            require(wobbleMps <= minOf(fromMps, toMps)) { "wobble must never drive speed below zero" }
            require(!parked || (fromMps == 0.0 && toMps == 0.0)) { "a parked segment cannot move" }
        }
    }

    init {
        require(segments.isNotEmpty()) { "a profile needs at least one segment" }
    }

    val loopSeconds: Double = segments.sumOf { it.seconds }

    private fun locate(t: Double): Pair<Segment, Double> {
        var remaining = ((t % loopSeconds) + loopSeconds) % loopSeconds
        for (segment in segments) {
            if (remaining < segment.seconds) return segment to remaining
            remaining -= segment.seconds
        }
        return segments.last() to segments.last().seconds
    }

    fun speedAt(t: Double): Double {
        val (segment, into) = locate(t)
        val base = segment.fromMps + (segment.toMps - segment.fromMps) * (into / segment.seconds)
        val wobble = if (segment.wobbleMps > 0) segment.wobbleMps * sin(2 * PI * into / WOBBLE_PERIOD_S) else 0.0
        return (base + wobble).coerceAtLeast(0.0)
    }

    fun isParkedAt(t: Double): Boolean = locate(t).first.parked

    companion object {
        private const val WOBBLE_PERIOD_S = 20.0

        /**
         * A 10-minute urban/arterial loop: park, a hard pull-away (≈ 2.7 m/s²), arterial cruise at
         * 60 km/h, slow to 30 km/h, a hard stop (≈ −2.8 m/s²), an idle at the light, a second leg
         * at 40 km/h, a gentle stop, and a parked tail long enough to end the trip.
         */
        val STANDARD_LOOP: DriveProfile = DriveProfile(
            listOf(
                Segment(30.0, 0.0, 0.0, parked = true),
                Segment(3.0, 0.0, 8.0),
                Segment(27.0, 8.0, 16.7),
                Segment(180.0, 16.7, 16.7, wobbleMps = 0.8),
                Segment(30.0, 16.7, 8.3),
                Segment(30.0, 8.3, 8.3),
                Segment(3.0, 8.3, 0.0),
                Segment(30.0, 0.0, 0.0),
                Segment(27.0, 0.0, 11.1),
                Segment(120.0, 11.1, 11.1, wobbleMps = 0.5),
                Segment(30.0, 11.1, 0.0),
                Segment(90.0, 0.0, 0.0, parked = true),
            ),
        )
    }
}

/** Readings a slow subscriber may fall behind by. */
private const val TELEMETRY_BUFFER_CAPACITY: Int = 64
