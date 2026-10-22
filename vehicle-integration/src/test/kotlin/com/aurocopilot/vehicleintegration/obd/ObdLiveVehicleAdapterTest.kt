package com.aurocopilot.vehicleintegration.obd

import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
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

    private fun adapter(elm: ScriptedElm?, opener: ObdLinkOpener = ObdLinkOpener { elm }) =
        ObdLiveVehicleAdapter(opener, clock = { now })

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
    fun `only the setup list and mode-01 requests ever reach the adapter`() {
        val elm = ScriptedElm(carReplies())
        val obd = adapter(elm)
        obd.connect()
        repeat(3) { obd.poll() }
        assertTrue(
            elm.sent.all { it in ObdLiveVehicleAdapter.SETUP || ObdLiveVehicleAdapter.MODE_01.matches(it) },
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
    fun `driving state stays UNKNOWN even when the car reports speed (ADR-062)`() {
        val obd = adapter(ScriptedElm(carReplies().apply { put("010D", "410D00\r\r>") }))
        obd.connect()
        obd.poll()
        assertEquals(UxMode.UNKNOWN, obd.drivingState())
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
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
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { ScriptedElm(carReplies()) }, clock = { now }, maxSampleAge = Duration.ofSeconds(30))
        obd.connect()
        obd.poll()
        now = now.plusSeconds(29)
        assertEquals(20.0, (obd.getProperty("VEHICLE_SPEED") as Value.NumberValue).v, 1e-9)
    }
}
