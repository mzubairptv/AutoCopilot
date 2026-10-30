package com.aurocopilot.vehicleintegration.obd

import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.SafetyClassification
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.assertNotNull
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapterException
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR-098: the read-only OBD-II live-data adapter, over a scripted ELM327. */
class ObdLiveVehicleAdapterTest {

    /** An ELM327 that answers from [replies]; anything unscripted answers "NO DATA". */
    private class ScriptedElm(val replies: MutableMap<String, String>) : ObdLink {
        val sent = mutableListOf<String>()
        var failNext: Exception? = null
        var closed = false
        override fun send(command: String): String {
            sent += command
            failNext?.let { failNext = null; throw it }
            return replies[command] ?: "NO DATA\r\r>"
        }
        override fun close() { closed = true }
    }

    private var now = Instant.parse("2026-10-22T10:00:00Z")

    private fun setupReplies() = mutableMapOf(
        "ATZ" to "ELM327 v1.5\r\r>", "ATE0" to "OK\r\r>", "ATL0" to "OK\r\r>",
        "ATS0" to "OK\r\r>", "ATH0" to "OK\r\r>", "ATSP0" to "OK\r\r>",
    )

    /**
     * A car that supports 04, 05, 0C, 0D, 11 (PIDs 01-20 mask 0x1818_8001 ... computed below), 2F
     * (21-40) and nothing in 41-60.
     */
    private fun carReplies(): MutableMap<String, String> {
        fun mask(base: Int, pids: List<Int>): String {
            var m = 0L
            for (p in pids) m = m or (1L shl (31 - (p - base - 1)))
            return "%08X".format(m)
        }
        return setupReplies().apply {
            put("0100", "SEARCHING...\r4100${mask(0x00, listOf(0x04, 0x05, 0x0C, 0x0D, 0x11, 0x20))}\r\r>")
            put("0120", "4120${mask(0x20, listOf(0x2F))}\r\r>")
            put("0104", "4104 80\r\r>")       // 128 * 100/255 = 50.2 %
            put("0105", "41 05 5A\r\r>")       // 90 - 40 = 50 °C
            put("010C", "410C1AF8\r\r>")       // (26*256 + 248)/4 = 1726 rpm
            put("010D", "410D48\r\r>")         // 72 km/h = 20 m/s
            put("0111", "411133\r\r>")         // 51 * 100/255 = 20 %
            put("012F", "412FFF\r\r>")         // 100 %
        }
    }

    /** The head unit's answer for the Bluetooth permission that opens the link. */
    private class LinkPermission(var held: Boolean?) : PermissionState {
        override fun granted(capabilityId: String): Boolean? = held
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
    }

    private val permission = LinkPermission(true)

    private fun adapter(elm: ScriptedElm?, opener: ObdLinkOpener = ObdLinkOpener { elm }) =
        ObdLiveVehicleAdapter(opener, permission, clock = { now }, watchdogTick = QUIET)

    @Test
    fun `discovery offers exactly the PIDs the car says it supports`() {
        val elm = ScriptedElm(carReplies())
        val obd = adapter(elm)
        assertEquals(ObdLinkState.CONNECTED, obd.connect())
        assertEquals(
            setOf("ENGINE_LOAD", "COOLANT_TEMP", "ENGINE_RPM", "VEHICLE_SPEED", "THROTTLE_POSITION", "FUEL_LEVEL"),
            obd.getCapabilities().map { it.id }.toSet(),
        )
        // 0120 said nothing above 0x40 is supported, so 0140 was never asked.
        assertFalse("0140" in elm.sent)
        assertTrue(obd.getCapabilities().all { it.readable && !it.writable && it.supported })
    }

    @Test
    fun `values decode with the J1979 formulas into the bindings' units`() {
        val obd = adapter(ScriptedElm(carReplies()))
        obd.connect()
        obd.poll()
        fun v(id: String) = (obd.getProperty(id) as Value.NumberValue).v
        assertEquals(20.0, v("VEHICLE_SPEED"), 1e-9)          // m/s, not km/h
        assertEquals(1726.0, v("ENGINE_RPM"), 1e-9)
        assertEquals(50.0, v("COOLANT_TEMP"), 1e-9)
        assertEquals(128 * 100.0 / 255.0, v("ENGINE_LOAD"), 1e-9)
        assertEquals(20.0, v("THROTTLE_POSITION"), 1e-9)
        assertEquals(100.0, v("FUEL_LEVEL"), 1e-9)
        assertEquals("m/s", obd.getCapabilities().single { it.id == "VEHICLE_SPEED" }.unit)
    }

    @Test
    fun `only the setup list, mode-01 requests and the adapter voltage query ever reach the adapter`() {
        // ADR-119 (ACR-D2): was "setup and mode 01 only"; the live poll now also sends ATRV, the one
        // read-only AT query the owner accepted. Nothing in modes 02-0A ever goes out on the live poll.
        val elm = ScriptedElm(carReplies())
        val obd = adapter(elm)
        obd.connect()
        repeat(3) { obd.poll() }
        assertTrue(
            elm.sent.all {
                it in com.aurocopilot.domain.analytics.ObdCommandPolicy.SETUP || ObdLiveVehicleAdapter.MODE_01.matches(it) || it == "ATRV"
            },
            "sent: ${elm.sent}",
        )
    }

    @Test
    fun `a reading too old is refused, never shown as current`() {
        val obd = adapter(ScriptedElm(carReplies()))
        obd.connect()
        obd.poll()
        now = now.plus(ObdLiveVehicleAdapter.DEFAULT_MAX_SAMPLE_AGE).plusSeconds(1)
        val e = assertFailsWith<VehicleAdapterException> { obd.getProperty("VEHICLE_SPEED") }
        assertEquals(ErrorType.VEHICLE_ERROR, e.error.type)
        assertEquals(StateStatus.STALE, obd.getVehicleState().getValue("VEHICLE_SPEED").status)
    }

    @Test
    fun `before any poll there is no value, and an unsupported id is a capability error`() {
        val obd = adapter(ScriptedElm(carReplies()))
        obd.connect()
        assertEquals(ErrorType.VEHICLE_ERROR, assertFailsWith<VehicleAdapterException> { obd.getProperty("VEHICLE_SPEED") }.error.type)
        assertEquals(ErrorType.CAPABILITY_ERROR, assertFailsWith<VehicleAdapterException> { obd.getProperty("AMBIENT_TEMP") }.error.type)
        assertEquals(ErrorType.CAPABILITY_ERROR, assertFailsWith<VehicleAdapterException> { obd.getProperty("HVAC_TEMPERATURE") }.error.type)
    }

    @Test
    fun `a PID that answers NO DATA or garbage keeps no new sample`() {
        val replies = carReplies().apply { put("010D", "NO DATA\r\r>"); put("010C", "410C1A\r\r>") }
        val obd = adapter(ScriptedElm(replies))
        obd.connect()
        obd.poll()
        assertFailsWith<VehicleAdapterException> { obd.getProperty("VEHICLE_SPEED") }
        // A short RPM reply (one byte of two) is no reading, not a guessed value.
        assertFailsWith<VehicleAdapterException> { obd.getProperty("ENGINE_RPM") }
        assertEquals(50.0, (obd.getProperty("COOLANT_TEMP") as Value.NumberValue).v, 1e-9)
    }

    @Test
    fun `writes and commands are refused as read-only`() {
        val obd = adapter(ScriptedElm(carReplies()))
        obd.connect()
        val result = obd.setProperty("HVAC_TEMPERATURE", Value.NumberValue(22.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertNull(result.reportedValue)
    }

    @Test
    fun `parked only after a fresh zero speed has held for 5 s (ACR-H1)`() {
        val replies = carReplies().apply { put("010D", "410D00\r\r>") }
        val obd = adapter(ScriptedElm(replies))
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
        obd.connect()
        // First zero reading: not parked yet — never PARKED early.
        obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
        now = now.plusSeconds(4); obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
        now = now.plusSeconds(1); obd.poll()
        assertEquals(UxMode.PARKED, obd.drivingState())
        assertEquals(UxMode.PARKED, obd.drivingStateUpdates.value)
        // Moving again: DRIVING at once.
        replies["010D"] = "410D05\r\r>"
        now = now.plusSeconds(1); obd.poll()
        assertEquals(UxMode.DRIVING, obd.drivingState())
        // Stopping at a light: stays DRIVING through the hold window, then PARKED.
        replies["010D"] = "410D00\r\r>"
        now = now.plusSeconds(1); obd.poll()
        assertEquals(UxMode.DRIVING, obd.drivingState())
        repeat(4) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.DRIVING, obd.drivingState())
        now = now.plusSeconds(1); obd.poll()
        assertEquals(UxMode.PARKED, obd.drivingState())
    }

    @Test
    fun `no fresh speed is UNKNOWN - a gap restarts the hold, an aged reading is not parked (ACR-H1)`() {
        val replies = carReplies().apply { put("010D", "410D00\r\r>") }
        val elm = ScriptedElm(replies)
        val obd = adapter(elm)
        obd.connect()
        obd.poll(); repeat(5) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.PARKED, obd.drivingState())
        // Polling stops without a failure: once the reading ages out the car is not "parked".
        now = now.plus(ObdLiveVehicleAdapter.DEFAULT_MAX_SAMPLE_AGE).plusSeconds(1)
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
        // A speed reply that fails breaks the run: UNKNOWN, and the 5 s hold starts over.
        replies["010D"] = "NO DATA\r\r>"; obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
        replies["010D"] = "410D00\r\r>"
        obd.poll(); now = now.plusSeconds(4); obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
        // A lost link is UNKNOWN.
        now = now.plusSeconds(1); obd.poll()
        assertEquals(UxMode.PARKED, obd.drivingState())
        elm.failNext = IOException("broken pipe"); obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
    }

    @Test
    fun `a car that does not report speed is never parked (ACR-H1)`() {
        val replies = carReplies().apply {
            put("0100", "4100" + "%08X".format((1L shl (31 - (0x05 - 1))) or 1L) + "\r\r>") // coolant only
        }
        val obd = adapter(ScriptedElm(replies))
        obd.connect()
        repeat(10) { obd.poll(); now = now.plusSeconds(1) }
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
    }

    @Test
    fun `no adapter chosen, no permission, unreachable and refusing setup are distinct states`() {
        assertEquals(ObdLinkState.NO_ADAPTER_CHOSEN, adapter(null).connect())
        assertEquals(ObdLinkState.PERMISSION_NEEDED, adapter(null, ObdLinkOpener { throw SecurityException("BLUETOOTH_CONNECT") }).connect())
        assertEquals(ObdLinkState.UNREACHABLE, adapter(null, ObdLinkOpener { throw IOException("socket") }).connect())
        val refusing = ScriptedElm(carReplies().apply { put("ATSP0", "?\r\r>") })
        assertEquals(ObdLinkState.UNREADABLE, adapter(refusing).connect())
        assertTrue(refusing.closed)
        assertTrue(adapter(null).getCapabilities().isEmpty())
    }

    @Test
    fun `a lost link mid-poll closes the line and reports an error, keeping no fresh value`() = runBlocking {
        val elm = ScriptedElm(carReplies())
        val obd = adapter(elm)
        obd.connect()
        val subscribed = CompletableDeferred<Unit>()
        val reported = async(start = CoroutineStart.UNDISPATCHED) {
            obd.subscriptionErrors.onSubscription { subscribed.complete(Unit) }.first()
        }
        subscribed.await()
        elm.failNext = IOException("broken pipe")
        obd.poll()
        assertEquals(ErrorType.VEHICLE_ERROR, reported.await().type)
        assertTrue(elm.closed)
        assertEquals(ObdLinkState.UNREACHABLE, obd.linkState)
        assertFailsWith<VehicleAdapterException> { obd.getProperty("VEHICLE_SPEED") }
        Unit
    }

    @Test
    fun `discovery walks to 40-range PIDs only when the car says so`() {
        val replies = carReplies().apply {
            put("0120", "4120" + "%08X".format((1L shl (31 - (0x2F - 0x21))) or 1L) + "\r\r>") // 2F + "40 supported"
            put("0140", "4140" + "%08X".format((1L shl (31 - (0x46 - 0x41))) or (1L shl (31 - (0x5E - 0x41)))) + "\r\r>")
            put("0146", "414641\r\r>")      // 65 - 40 = 25 °C
            put("015E", "415E00C8\r\r>")    // 200/20 = 10 L/h
        }
        val obd = adapter(ScriptedElm(replies))
        obd.connect()
        obd.poll()
        assertEquals(25.0, (obd.getProperty("AMBIENT_TEMP") as Value.NumberValue).v, 1e-9)
        assertEquals(10.0, (obd.getProperty("ENGINE_FUEL_RATE") as Value.NumberValue).v, 1e-9)
    }

    @Test
    fun `masks from two ECUs are combined, and a malformed mask is no discovery`() {
        assertEquals(0xC000_0001L, PidDecoder.supportMask(0, "41008000 0000\r41004000 0001\r>"))
        assertNull(PidDecoder.supportMask(0, "4100BE3F\r>"))
        assertNull(PidDecoder.supportMask(0, "NO DATA\r>"))
        assertTrue(adapter(ScriptedElm(setupReplies())).apply { connect() }.getCapabilities().isEmpty())
    }

    @Test
    fun `a sample within the age limit is served`() {
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { ScriptedElm(carReplies()) }, permission, clock = { now }, maxSampleAge = Duration.ofSeconds(30), watchdogTick = QUIET)
        obd.connect()
        obd.poll()
        now = now.plusSeconds(29)
        assertEquals(20.0, (obd.getProperty("VEHICLE_SPEED") as Value.NumberValue).v, 1e-9)
    }

    // ---- guardian fixes on ADR-098 (fix-before-wiring) ----

    @Test
    fun `a PID that stops answering is reported once, not every poll (ADR-019 D1)`() = runBlocking {
        val replies = carReplies()
        val obd = adapter(ScriptedElm(replies))
        obd.connect()
        obd.poll()
        val seen = mutableListOf<String>()
        val subscribed = CompletableDeferred<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            obd.subscriptionErrors.onSubscription { subscribed.complete(Unit) }.collect { seen += it.internalDetail }
        }
        subscribed.await()
        replies["010D"] = "NO DATA\r\r>"
        repeat(3) { obd.poll() }
        replies["010D"] = "410D48\r\r>"
        obd.poll()
        replies["010D"] = "410D\r\r>" // short reply: failing again
        obd.poll()
        yield()
        collector.cancel()
        assertEquals(2, seen.count { "VEHICLE_SPEED" in it }, "seen: $seen")
    }

    @Test
    fun `a late subscriber is not handed an old sample as a new one`() = runBlocking {
        val obd = adapter(ScriptedElm(carReplies()))
        obd.connect()
        obd.poll()
        now = now.plusSeconds(60)
        val late = withTimeoutOrNull(200) { obd.subscribeToProperty("VEHICLE_SPEED").first() }
        assertNull(late, "the 60-second-old sample must not be replayed")
    }

    @Test
    fun `grantability is computed from the permission state, never hard-coded (spec section 4)`() {
        val obd = adapter(ScriptedElm(carReplies()))
        obd.connect()
        assertTrue(obd.getCapabilities().all { it.grantableToThisApp })
        permission.held = false
        assertTrue(obd.getCapabilities().none { it.grantableToThisApp })
        permission.held = null // unknown is not granted
        assertTrue(obd.getCapabilities().none { it.grantableToThisApp })
        assertTrue(obd.getCapabilities().all { it.protectionLevel == ProtectionLevel.DANGEROUS })
        val legacy = ObdLiveVehicleAdapter(ObdLinkOpener { ScriptedElm(carReplies()) }, permission, ProtectionLevel.NORMAL, clock = { now }, watchdogTick = QUIET)
        legacy.connect()
        assertTrue(legacy.getCapabilities().all { it.protectionLevel == ProtectionLevel.NORMAL })
    }

    @Test
    fun `a command is refused with an error reference`() {
        val obd = adapter(ScriptedElm(carReplies()))
        obd.connect()
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = UUID.randomUUID(),
            correlationId = UUID.randomUUID(),
            capability = "HVAC_TEMPERATURE",
            action = CommandAction.SET,
            arguments = mapOf("value" to Value.NumberValue(22.0)),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = UUID.randomUUID(),
            timestamp = now,
            timeout = 10_000,
        )
        val result = obd.executeCommand(command)
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(command.commandId, result.commandId)
        assertNotNull(result.errorRef)
        assertNotNull(obd.setProperty("ENGINE_RPM", Value.NumberValue(1.0)).errorRef)
    }

    @Test
    fun `reads answer while a poll is blocked on Bluetooth`() {
        val replies = carReplies()
        val inSend = CountDownLatch(1)
        val release = CountDownLatch(1)
        var blockNext = false
        val slow = object : ObdLink {
            override fun send(command: String): String {
                if (blockNext) { inSend.countDown(); release.await(5, TimeUnit.SECONDS) }
                return replies[command] ?: "NO DATA\r\r>"
            }
            override fun close() = Unit
        }
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { slow }, permission, clock = { now }, watchdogTick = QUIET)
        obd.connect()
        obd.poll()
        blockNext = true
        val poller = Thread { obd.poll() }.apply { start() }
        assertTrue(inSend.await(5, TimeUnit.SECONDS))
        val started = System.nanoTime()
        assertEquals(20.0, (obd.getProperty("VEHICLE_SPEED") as Value.NumberValue).v, 1e-9)
        assertTrue(obd.getCapabilities().isNotEmpty())
        obd.getVehicleState()
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        release.countDown()
        poller.join(5_000)
        assertTrue(waitedMs < 1_000, "reads waited ${waitedMs} ms on the I/O")
    }

    @Test
    fun `a command-policy refusal from the transport is loud, not an unreachable adapter`() {
        val refusing = object : ObdLink {
            override fun send(command: String): String = throw IllegalArgumentException("OBD command refused")
            override fun close() = Unit
        }
        assertFailsWith<IllegalArgumentException> {
            ObdLiveVehicleAdapter(ObdLinkOpener { refusing }, permission, clock = { now }, watchdogTick = QUIET).connect()
        }
    }

    // ---- guardian blockers on ADR-099 (B1-B3) ----

    private fun stoppedCar(): Pair<ScriptedElm, MutableMap<String, String>> {
        val replies = carReplies().apply { put("010D", "410D00\r\r>") }
        return ScriptedElm(replies) to replies
    }

    @Test
    fun `B1 - a failed reconnect never leaves the stream at PARKED`() {
        val (elm, _) = stoppedCar()
        var reachable = true
        val obd = ObdLiveVehicleAdapter(
            ObdLinkOpener { if (reachable) elm else throw IOException("out of range") },
            permission, clock = { now }, watchdogTick = QUIET,
        )
        obd.connect()
        obd.poll(); repeat(5) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.PARKED, obd.drivingStateUpdates.value)
        reachable = false
        assertEquals(ObdLinkState.UNREACHABLE, obd.connect())
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
    }

    @Test
    fun `B2 - a time gap between zero readings restarts the hold`() {
        val (elm, _) = stoppedCar()
        val obd = adapter(elm)
        obd.connect()
        obd.poll()
        // Polling stalls for 6 s without a failure, then one more zero reading: no 5 s of stillness was SEEN.
        now = now.plusSeconds(6); obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
        repeat(4) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
        now = now.plusSeconds(1); obd.poll()
        assertEquals(UxMode.PARKED, obd.drivingStateUpdates.value)
    }

    @Test
    fun `B2 - DRIVING is not carried across a gap`() {
        val replies = carReplies() // 72 km/h
        val obd = adapter(ScriptedElm(replies))
        obd.connect()
        obd.poll()
        assertEquals(UxMode.DRIVING, obd.drivingStateUpdates.value)
        replies["010D"] = "410D00\r\r>"
        now = now.plusSeconds(6); obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
    }

    @Test
    fun `B3 - the STREAM goes UNKNOWN when polling stops without a failure`() = runBlocking {
        val (elm, _) = stoppedCar()
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { elm }, permission, clock = { now }, watchdogTick = Duration.ofMillis(10))
        obd.connect()
        obd.poll(); repeat(5) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.PARKED, obd.drivingStateUpdates.value)
        // No more polls; time passes beyond the reading gap.
        now = now.plus(ObdLiveVehicleAdapter.DEFAULT_MAX_READING_GAP).plusSeconds(1)
        val expired = withTimeoutOrNull(2_000) { obd.drivingStateUpdates.first { it == UxMode.UNKNOWN } }
        assertEquals(UxMode.UNKNOWN, expired)
        obd.close()
    }

    @Test
    fun `B3 - a hung read does not stop the stream going UNKNOWN`() = runBlocking {
        val replies = carReplies().apply { put("010D", "410D00\r\r>") }
        val release = CountDownLatch(1)
        var hang = false
        val link = object : ObdLink {
            override fun send(command: String): String {
                if (hang) release.await(5, TimeUnit.SECONDS)
                return replies[command] ?: "NO DATA\r\r>"
            }
            override fun close() = Unit
        }
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { link }, permission, clock = { now }, watchdogTick = Duration.ofMillis(10))
        obd.connect()
        obd.poll(); repeat(5) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.PARKED, obd.drivingStateUpdates.value)
        hang = true
        val poller = Thread { obd.poll() }.apply { start() }
        now = now.plusSeconds(5)
        val expired = withTimeoutOrNull(2_000) { obd.drivingStateUpdates.first { it == UxMode.UNKNOWN } }
        release.countDown()
        poller.join(5_000)
        assertEquals(UxMode.UNKNOWN, expired)
        obd.close()
    }

    @Test
    fun `a borrowed link sends setup and modes 01-03 only, and never closes the live link`() {
        val elm = ScriptedElm(carReplies())
        val obd = adapter(elm)
        assertNull(obd.borrowedLink(), "no link open, nothing to lend")
        obd.connect()
        val borrowed = assertNotNull(obd.borrowedLink())
        borrowed.send("ATZ"); borrowed.send("03")
        // ADR-119 (ACR-D2): the borrowed link follows the ONE policy, which now allows mode 07 and the
        // VIN query (the diagnostics read uses them); was: 0902 refused. Mode 04 and the rest of mode
        // 09 stay refused before a byte is written.
        borrowed.send("07"); borrowed.send("0902")
        assertFailsWith<ObdCommandNotAllowedException> { borrowed.send("04") }
        assertFailsWith<ObdCommandNotAllowedException> { borrowed.send("0904") }
        assertFailsWith<ObdCommandNotAllowedException> { borrowed.send("0A") }
        assertFalse("04" in elm.sent)
        assertFalse("0904" in elm.sent)
        borrowed.close()
        assertFalse(elm.closed)
    }

    @Test
    fun `a closed adapter stays spent - no reconnect, no poll, no revived state`() {
        val elm = ScriptedElm(carReplies())
        val obd = adapter(elm)
        obd.connect()
        obd.close()
        val sentBefore = elm.sent.size
        assertEquals(ObdLinkState.NO_ADAPTER_CHOSEN, obd.connect())
        obd.poll()
        assertEquals(sentBefore, elm.sent.size, "nothing reaches the adapter after close")
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
    }

    @Test
    fun `a wall clock that jumps backwards makes readings stale, never fresh`() {
        val obd = adapter(ScriptedElm(carReplies().apply { put("010D", "410D00\r\r>") }))
        obd.connect()
        obd.poll(); repeat(5) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.PARKED, obd.drivingState())
        now = now.minusSeconds(60) // a time sync moved the clock back
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
        assertFailsWith<VehicleAdapterException> { obd.getProperty("VEHICLE_SPEED") }
        assertEquals(StateStatus.STALE, obd.getVehicleState().getValue("VEHICLE_SPEED").status)
    }

    @Test
    fun `after a backwards clock jump the watchdog drives the STREAM to UNKNOWN, not only drivingState`() = runBlocking {
        val (elm, _) = stoppedCar()
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { elm }, permission, clock = { now }, watchdogTick = Duration.ofMillis(10))
        obd.connect()
        obd.poll(); repeat(5) { now = now.plusSeconds(1); obd.poll() }
        assertEquals(UxMode.PARKED, obd.drivingStateUpdates.value)
        now = now.minusSeconds(60)
        val expired = withTimeoutOrNull(2_000) { obd.drivingStateUpdates.first { it == UxMode.UNKNOWN } }
        assertEquals(UxMode.UNKNOWN, expired)
        obd.close()
    }

    private companion object {
        /** Unit tests drive the clock by hand; the watchdog is exercised only by the B3 tests. */
        val QUIET: Duration = Duration.ofHours(1)
    }
}
