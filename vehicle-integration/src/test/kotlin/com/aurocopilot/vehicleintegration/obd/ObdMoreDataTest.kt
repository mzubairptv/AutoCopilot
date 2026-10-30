package com.aurocopilot.vehicleintegration.obd

import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.Value
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-D2 (ADR-119): the live adapter's added mode-01 PIDs and the adapter's own voltage reading —
 * decoded exactly by SAE J1979, offered only when the car (or the adapter) answers for them, and
 * polled within the 8-requests-per-cycle budget without ever starving the speed the driving state needs.
 */
class ObdMoreDataTest {

    private class Elm(val replies: MutableMap<String, String>) : ObdLink {
        val sent = mutableListOf<String>()
        override fun send(command: String): String {
            sent += command
            return replies[command] ?: "NO DATA\r\r>"
        }
        override fun close() = Unit
    }

    private object Granted : PermissionState {
        override fun granted(capabilityId: String) = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
    }

    private var now = Instant.parse("2026-10-30T10:00:00Z")

    private fun mask(base: Int, pids: List<Int>): String {
        var m = 0L
        for (p in pids.filter { it in (base + 1)..(base + 32) }) m = m or (1L shl (31 - (p - base - 1)))
        return "%08X".format(m)
    }

    /** A car reporting [pids] supported, each answering with `41 <pid> 00 [00]`, plus an adapter voltage. */
    private fun car(pids: List<Int>, voltage: String? = "12.6V"): Elm {
        val replies = mutableMapOf(
            "ATZ" to "ELM327 v1.5\r\r>", "ATE0" to "OK", "ATL0" to "OK", "ATS0" to "OK", "ATH0" to "OK", "ATSP0" to "OK",
        )
        val all = pids + listOf(0x20, 0x40) // the "ask on" bits
        replies["0100"] = "4100" + mask(0x00, all)
        replies["0120"] = "4120" + mask(0x20, all)
        replies["0140"] = "4140" + mask(0x40, all)
        for (p in pids) {
            val bytes = ObdLiveVehicleAdapter.PIDS.first { it.pid == p }.dataBytes
            replies["01%02X".format(p)] = "41%02X".format(p) + "7F".repeat(bytes)
        }
        voltage?.let { replies["ATRV"] = it }
        return Elm(replies)
    }

    private fun adapter(elm: Elm) =
        ObdLiveVehicleAdapter(ObdLinkOpener { elm }, Granted, clock = { now }, watchdogTick = Duration.ofDays(1))

    private fun pid(p: Int) = ObdLiveVehicleAdapter.PIDS.first { it.pid == p }

    @Test
    fun `each added PID decodes by SAE J1979, at both ends of its range`() {
        fun d(p: Int, vararg b: Int) = pid(p).decode(b)
        assertEquals(-100.0, d(0x06, 0x00)); assertEquals(99.21875, d(0x06, 0xFF)); assertEquals(0.0, d(0x07, 0x80))
        assertEquals(0.0, d(0x08, 0x80)); assertEquals(0.0, d(0x09, 0x80))
        assertEquals(0.0, d(0x0B, 0x00)); assertEquals(255.0, d(0x0B, 0xFF))
        assertEquals(-64.0, d(0x0E, 0x00)); assertEquals(63.5, d(0x0E, 0xFF))
        assertEquals(-40.0, d(0x0F, 0x00)); assertEquals(215.0, d(0x0F, 0xFF))
        assertEquals(0.0, d(0x10, 0x00, 0x00)); assertEquals(655.35, d(0x10, 0xFF, 0xFF))
        assertEquals(65_535.0, d(0x1F, 0xFF, 0xFF)); assertEquals(65_535.0, d(0x21, 0xFF, 0xFF))
        assertEquals(101.0, d(0x33, 0x65))
        assertEquals(12.6, d(0x42, 0x31, 0x38)); assertEquals(65.535, d(0x42, 0xFF, 0xFF))
        assertEquals(-40.0, d(0x5C, 0x00)); assertEquals(210.0, d(0x5C, 0xFA))
        // A reply of the wrong length is no reading, never a guessed value.
        assertNull(PidDecoder.decode(pid(0x10), "4110FF"))
        assertNull(PidDecoder.decode(pid(0x0B), "410BFFFF"))
        assertEquals(Value.NumberValue(255.0), PidDecoder.decode(pid(0x0B), "41 0B FF\r"))
    }

    @Test
    fun `the adapter voltage reads only a plain voltage`() {
        assertEquals(12.6, ObdLiveVehicleAdapter.parseAtrv("12.6V\r\r>"))
        assertEquals(14.0, ObdLiveVehicleAdapter.parseAtrv("14V"))
        listOf("?", "NO DATA", "12.6", "V", "126.0V", "12,6V", "").forEach { assertNull(ObdLiveVehicleAdapter.parseAtrv(it), it) }
    }

    @Test
    fun `a PID the car does not report supported is never offered or polled, nor is ATRV without an answer`() {
        val elm = car(listOf(0x0C, 0x0D, 0x06), voltage = null)
        val obd = adapter(elm)
        obd.connect()
        assertEquals(setOf("ENGINE_RPM", "VEHICLE_SPEED", "SHORT_FUEL_TRIM_B1"), obd.getCapabilities().map { it.id }.toSet())
        repeat(3) { obd.poll() }
        assertTrue(elm.sent.none { it == "0107" || it == "015C" }, "${elm.sent}")
        assertEquals(1, elm.sent.count { it == "ATRV" }, "probed once at connect, never polled without an answer")
    }

    @Test
    fun `with every PID supported a cycle never exceeds the budget, speed is polled every cycle, and everything is reached`() {
        val everything = ObdLiveVehicleAdapter.PIDS.map { it.pid }
        val elm = car(everything)
        val obd = adapter(elm)
        obd.connect()
        assertEquals(everything.size + 1, obd.getCapabilities().size, "every PID plus the adapter voltage")
        val polled = mutableSetOf<String>()
        repeat(12) { cycle ->
            val before = elm.sent.size
            obd.poll()
            val sent = elm.sent.drop(before)
            assertTrue(sent.size <= ObdLiveVehicleAdapter.MAX_REQUESTS_PER_CYCLE, "cycle $cycle sent ${sent.size}: $sent")
            assertTrue("010D" in sent && "010C" in sent && "0111" in sent && "0104" in sent, "fast signals every cycle: $sent")
            polled += sent
            now = now.plusSeconds(1)
        }
        val expected = ObdLiveVehicleAdapter.PIDS.map { it.command } + "ATRV"
        assertTrue(polled.containsAll(expected), "every supported signal is reached in turn; missing ${expected - polled}")
        // The once-a-minute counters were polled once in 12 s, not every cycle.
        assertEquals(1, elm.sent.count { it == "011F" })
        assertEquals(1, elm.sent.count { it == "0121" })
        assertFalse(elm.sent.any { it.startsWith("04") || it.startsWith("07") || it.startsWith("09") }, "the live poll stays on mode 01 + ATRV")
    }

    @Test
    fun `a rotating reading is fresh for its own cadence and still refused when too old`() {
        val everything = ObdLiveVehicleAdapter.PIDS.map { it.pid }
        val obd = adapter(car(everything))
        obd.connect()
        // A full rotation: 17 rotating signals over 2 + 4 + 4 + 4 + 4 slots (the minute counters took two).
        repeat(6) { obd.poll(); now = now.plusSeconds(1) }
        // The adapter voltage was polled in rotation: 15 s later it is still served, not called stale.
        now = now.plusSeconds(15)
        assertEquals(Value.NumberValue(12.6), obd.getProperty("ADAPTER_SUPPLY_VOLTAGE"))
        // But never beyond its tier's limit.
        now = now.plus(PollTier.ROTATING.maxSampleAge)
        assertTrue(runCatching { obd.getProperty("ADAPTER_SUPPLY_VOLTAGE") }.isFailure)
    }

    @Test
    fun `F1 - on a car whose signals fit one cycle a slower signal keeps the configured age limit`() {
        val obd = adapter(car(listOf(0x0C, 0x0D, 0x05, 0x2F), voltage = null)) // 4 signals: no rotation needed
        obd.connect()
        obd.poll()
        now = now.plus(ObdLiveVehicleAdapter.DEFAULT_MAX_SAMPLE_AGE).plusSeconds(1)
        assertTrue(runCatching { obd.getProperty("COOLANT_TEMP") }.isFailure, "coolant is as old as before ACR-D2 allowed: refused")
    }

    @Test
    fun `VIN never appears in full in a reading's text`() {
        val reading = com.aurocopilot.domain.analytics.DiagnosticsReading.Codes(
            emptyList(), com.aurocopilot.domain.analytics.VehicleDataOrigin.OBD_ADAPTER, now, vin = "1HGCM82633A004352",
        )
        assertFalse("1HGCM82633A004352" in reading.toString())
        assertTrue("1HG**********4352" in reading.toString())
    }
}
