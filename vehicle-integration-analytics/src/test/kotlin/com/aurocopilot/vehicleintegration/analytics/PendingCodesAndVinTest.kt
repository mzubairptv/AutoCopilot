package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.Vin
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * ACR-D2 (ADR-119): pending codes (mode 07) and the VIN (mode 09 PID 02), read in the same session as the
 * stored codes. Each fails closed on its own: an unreadable pending list is "not read" (null), never
 * "none"; a VIN that is not exactly valid is no VIN, never a partial one; and neither costs the stored codes.
 */
class PendingCodesAndVinTest {

    private class Adapter(private val replies: Map<String, String>) : ObdTransport {
        val sent = mutableListOf<String>()
        override fun send(command: String): String {
            sent += command
            return replies[command] ?: "OK"
        }
        override fun close() = Unit
    }

    private val now = Instant.parse("2026-10-30T10:00:00Z")
    private fun source(adapter: Adapter) =
        Obd2DiagnosticsSource({ adapter }, fallback = { DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API) }, clock = { now })

    /** "1HGCM82633A004352": a real-format VIN with a valid check digit (position 9 = '3'). */
    private val vin = "1HGCM82633A004352"
    private fun hex(s: String) = s.map { "%02X".format(it.code) }.joinToString(" ")

    @Test
    fun `mode 07 decodes like mode 03 with its own prefix`() {
        assertEquals(Mode03Result.Codes(listOf(TroubleCode("P0301"))), Mode03Decoder.decode("47 01 03 01\r", "47"))
        assertEquals(Mode03Result.Codes(emptyList()), Mode03Decoder.decode("47 00\r", "47"))
        // A mode-03 reply is not a pending-codes reply.
        assertIs<Mode03Result.Unreadable>(Mode03Decoder.decode("43 01 03 01\r", "47"))
        assertIs<Mode03Result.Unreadable>(Mode03Decoder.decode("NO DATA\r", "47"))
    }

    @Test
    fun `the VIN decodes from a CAN multi-frame reply and from the pre-CAN five lines`() {
        val payload = "490201" + vin.map { "%02X".format(it.code) }.joinToString("")
        val count = "%03X".format(payload.length / 2)
        val frames = payload.chunked(14).mapIndexed { i, f -> "${i}: $f" }
        assertEquals(vin, VinDecoder.decode((listOf(count) + frames).joinToString("\r") + "\r"))

        val padded = "000000" + vin.map { "%02X".format(it.code) }.joinToString("") // 3 zero bytes + 17 = 20 bytes
        val legacy = padded.chunked(8).mapIndexed { i, four -> "49 02 %02X %s".format(i + 1, four.chunked(2).joinToString(" ")) }
        assertEquals(vin, VinDecoder.decode(legacy.joinToString("\r")))
    }

    @Test
    fun `anything but an exactly valid VIN is no VIN`() {
        assertNull(VinDecoder.decode("NO DATA\r"))
        assertNull(VinDecoder.decode("?\r"))
        val payload = { v: String -> "490201" + v.map { "%02X".format(it.code) }.joinToString("") }
        fun can(p: String) = (listOf("%03X".format(p.length / 2)) + p.chunked(14).mapIndexed { i, f -> "$i: $f" }).joinToString("\r")
        assertNull(VinDecoder.decode(can(payload(vin.dropLast(1)))), "16 characters")
        assertNull(VinDecoder.decode(can(payload(vin + "1"))), "18 characters")
        assertNull(VinDecoder.decode(can(payload(vin.replaceRange(4, 5, "O")))), "O is not in the VIN alphabet")
        assertNull(VinDecoder.decode(can(payload(vin.replaceRange(8, 9, "7")))), "a North American VIN fails its check digit")
        // A missing frame: frame 1 removed.
        val broken = can(payload(vin)).lines().filterIndexed { i, _ -> i != 2 }.joinToString("\r")
        assertNull(VinDecoder.decode(broken))
        assertEquals("1HG**********4352", Vin.masked(vin))
        // A non-North-American VIN has no mandatory check digit (WMI MA3: Maruti Suzuki, India).
        assertEquals("MA3FB31S1KC123456", Vin.validated("MA3FB31S1KC123456"))
    }

    @Test
    fun `one session reads stored codes, pending codes and the VIN`() {
        val adapter = Adapter(
            mapOf(
                "03" to "43 01 33 00 00 00 00\r",
                "07" to "47 01 03 01\r",
                "0902" to listOf("014", "0: 49 02 01 31 48 47", "1: 43 4D 38 32 36 33 33", "2: 41 30 30 34 33 35 32").joinToString("\r"),
            ),
        )
        val read = assertIs<DiagnosticsReading.Codes>(source(adapter).refresh())
        assertEquals(listOf(TroubleCode("P0133")), read.codes)
        assertEquals(listOf(TroubleCode("P0301")), read.pendingCodes)
        assertEquals(vin, read.vin)
    }

    @Test
    fun `an unreadable pending list or VIN never costs the stored codes`() {
        val adapter = Adapter(mapOf("03" to "43 01 33 00 00 00 00\r", "07" to "NO DATA\r", "0902" to "NO DATA\r"))
        val read = assertIs<DiagnosticsReading.Codes>(source(adapter).refresh())
        assertEquals(listOf(TroubleCode("P0133")), read.codes)
        assertNull(read.pendingCodes, "not read is null, never \"none pending\"")
        assertNull(read.vin)
    }
}
