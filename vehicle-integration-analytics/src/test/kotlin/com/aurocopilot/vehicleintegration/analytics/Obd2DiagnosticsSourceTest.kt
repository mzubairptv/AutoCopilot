package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsSource
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.ObdCommandPolicy
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.PolicedObdTransport
import com.aurocopilot.domain.analytics.ObdTransportFactory
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * ACR-O1 (ADR-091): the OBD-II source over scripted adapter replies — the read-only command policy,
 * the mode-03 decoder's every arm, and the source's honest states. No Bluetooth, no car.
 */
class Obd2DiagnosticsSourceTest {

    private val t0 = Instant.parse("2026-10-17T08:00:00Z")
    private val platform = DiagnosticsSource { DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API) }

    /** Answers each command from [replies]; records every command it was sent. */
    private class ScriptedAdapter(
        private val replies: Map<String, String>,
        private val failOn: String? = null,
    ) : ObdTransport {
        val sent = mutableListOf<String>()
        var closed = false
        override fun send(command: String): String {
            sent += command
            if (command == failOn) throw IOException("socket closed")
            return replies[command] ?: "OK"
        }
        override fun close() {
            closed = true
        }
    }

    private fun source(adapter: ObdTransport?) = Obd2DiagnosticsSource(ObdTransportFactory { adapter }, platform) { t0 }

    // ------------------------------------------------------------------ the command policy

    @Test
    fun `only AT setup, read-only modes 01 to 03 and exactly the ACR-D2 reads may ever be sent`() {
        // ADR-119 (ACR-D2): the owner accepted exactly four more reads — mode 07 (no data bytes), mode 09
        // PIDs 00 and 02, and ATRV. Was: "07" refused. Every other command stays refused, mode 04 first.
        listOf("ATZ", "ATE0", "ATSP0", "03", "0100", "010D", "0200", "07", "0900", "0902", "ATRV")
            .forEach { assertTrue(ObdCommandPolicy.isAllowed(it), it) }
        listOf(
            "04", "0400", "05", "0701", "08", "09", "0901", "0903", "0904", "090A", "0A", "ATMA", "ATPP", "ATRV1", "AT RV",
            "AT Z", "atz", "atrv", "03\r04", "07\r04", "",
        ).forEach {
            assertFalse(ObdCommandPolicy.isAllowed(it), "'$it' must be refused")
        }
    }

    @Test
    fun `the policed transport refuses a clear-codes command before a byte is written`() {
        val adapter = ScriptedAdapter(emptyMap())
        assertFailsWith<IllegalArgumentException> { PolicedObdTransport(adapter).send("04") }
        assertTrue(adapter.sent.isEmpty(), "nothing reached the adapter")
    }

    @Test
    fun `a full read sends nothing above mode 03 and closes the adapter`() {
        val adapter = ScriptedAdapter(mapOf("03" to "43 01 33 00 00 00 00\r\r"))
        source(adapter).refresh()
        assertTrue(adapter.sent.all { ObdCommandPolicy.isAllowed(it) }, "sent: ${adapter.sent}")
        assertTrue(adapter.sent.none { it.startsWith("04") })
        // ADR-119 (ACR-D2): stored codes, then pending codes, then the VIN — in that order, in one
        // session (was: "03" last).
        assertEquals(listOf("03", "07", "0902"), adapter.sent.takeLast(3))
        assertTrue(adapter.closed)
    }

    // ------------------------------------------------------------------ the decoder

    @Test
    fun `SAE J2012 byte layout decodes into the four systems`() {
        assertEquals(TroubleCode("P0133"), Mode03Decoder.decodePair(0x01, 0x33))
        assertEquals(TroubleCode("C1234"), Mode03Decoder.decodePair(0x52, 0x34))
        assertEquals(TroubleCode("B0001"), Mode03Decoder.decodePair(0x80, 0x01))
        assertEquals(TroubleCode("U0100"), Mode03Decoder.decodePair(0xC1, 0x00))
    }

    @Test
    fun `pre-CAN frames - three pairs per frame, zero padding dropped`() {
        assertEquals(
            Mode03Result.Codes(listOf(TroubleCode("P0133"), TroubleCode("P0420"))),
            Mode03Decoder.decode("43 01 33 04 20 00 00\r"),
        )
        assertEquals(Mode03Result.Codes(emptyList()), Mode03Decoder.decode("43 00 00 00 00 00 00"), "the car answered: none stored")
    }

    @Test
    fun `CAN frames - a count byte then exactly that many pairs, across numbered lines`() {
        assertEquals(Mode03Result.Codes(listOf(TroubleCode("P0133"))), Mode03Decoder.decode("SEARCHING...\r4301 0133"))
        assertEquals(Mode03Result.Codes(emptyList()), Mode03Decoder.decode("43 00"))
        assertEquals(
            Mode03Result.Codes(listOf(TroubleCode("P0133"), TroubleCode("P0300"))),
            Mode03Decoder.decode("0: 43 02 01 33 03 00"),
        )
    }

    @Test
    fun `ISO-TP multi-frame - a byte count then numbered frames, reassembled in order and cut to the count`() {
        // Four codes from one ECU: 43 04 0133 0420 0300 0101 = 10 bytes, padded in the last frame.
        assertEquals(
            Mode03Result.Codes(listOf(TroubleCode("P0133"), TroubleCode("P0420"), TroubleCode("P0300"), TroubleCode("P0101"))),
            Mode03Decoder.decode("00A\r0: 43 04 01 33 04 20\r1: 03 00 01 01 00 00 00\r"),
        )
    }

    @Test
    fun `a multi-frame reply with a missing or out-of-order frame is unreadable, never partial`() {
        assertIs<Mode03Result.Unreadable>(Mode03Decoder.decode("00A\r0: 43 04 01 33 04 20"))
        assertIs<Mode03Result.Unreadable>(Mode03Decoder.decode("00A\r1: 03 00 01 01 00 00 00\r0: 43 04 01 33 04 20"))
    }

    @Test
    fun `a policy refusal is loud, never relabelled as an unreachable adapter`() {
        val refusing = object : ObdTransport {
            override fun send(command: String): String = throw com.aurocopilot.domain.analytics.ObdCommandRefusedException()
            override fun close() = Unit
        }
        assertFailsWith<com.aurocopilot.domain.analytics.ObdCommandRefusedException> { source(refusing).refresh() }
    }

    @Test
    fun `NO DATA is no response from the car - never 'no codes'`() {
        assertEquals(Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_NO_RESPONSE), Mode03Decoder.decode("NO DATA"))
        assertEquals(Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_NO_RESPONSE), Mode03Decoder.decode(" \r "))
    }

    @Test
    fun `every malformed or error reply is unreadable - never a partial list`() {
        listOf(
            "?", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT: ...ERROR", "STOPPED", "BUFFER FULL",
            "41 0C 1A F8", // a mode-01 reply where a mode-03 one was expected
            "43 02 01 33", // CAN count says two codes, one is present
            "43 01 3", // odd hex
            "43 0G 33 00 00 00 00", // not hex
        ).forEach { reply ->
            assertIs<Mode03Result.Unreadable>(Mode03Decoder.decode(reply), "'$reply'")
        }
    }

    // ------------------------------------------------------------------ the source

    @Test
    fun `codes from the car are origin OBD_ADAPTER and served without touching the adapter again`() {
        val adapter = ScriptedAdapter(mapOf("03" to "43 01 33 00 00 00 00"))
        val src = source(adapter)
        val read = assertIs<DiagnosticsReading.Codes>(src.refresh())
        assertEquals(VehicleDataOrigin.OBD_ADAPTER, read.origin)
        assertEquals(listOf(TroubleCode("P0133")), read.codes)
        val sentBefore = adapter.sent.size
        assertEquals(read, src.readDiagnostics())
        assertEquals(sentBefore, adapter.sent.size, "readDiagnostics is synchronous and does no I/O")
    }

    @Test
    fun `with no adapter configured the platform's answer stands, unchanged`() {
        val src = source(null)
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API), src.readDiagnostics())
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API), src.refresh())
    }

    @Test
    fun `an adapter that cannot be reached, or drops mid-read, is stated - not a clean bill of health`() {
        val unreachable = Obd2DiagnosticsSource(ObdTransportFactory { throw IOException("no route") }, platform) { t0 }
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE), unreachable.refresh())

        val drops = ScriptedAdapter(emptyMap(), failOn = "03")
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE), source(drops).refresh())
        assertTrue(drops.closed, "the socket is released on failure too")
    }

    @Test
    fun `a missing Bluetooth permission is its own stated reason`() {
        val noPermission = Obd2DiagnosticsSource(ObdTransportFactory { throw SecurityException("BLUETOOTH_CONNECT") }, platform) { t0 }
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_PERMISSION_NEEDED), noPermission.refresh())
    }

    @Test
    fun `an adapter that rejects a setup command is unreadable, and no code request is sent`() {
        val adapter = ScriptedAdapter(mapOf("ATSP0" to "?"))
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE), source(adapter).refresh())
        assertFalse("03" in adapter.sent)
    }
}
