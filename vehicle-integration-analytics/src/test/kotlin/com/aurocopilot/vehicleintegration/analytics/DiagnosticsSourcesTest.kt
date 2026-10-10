package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * OBD-UI plan P4: the platform states it has no code source (never an empty list, which would read
 * as "no faults"); the simulator reports a fixed, deterministic demo set, always as SIMULATED.
 */
class DiagnosticsSourcesTest {

    @Test
    fun `the platform source states the absence, never a clean bill of health`() {
        val reading = assertIs<DiagnosticsReading.NotAvailable>(PlatformDiagnosticsSource.readDiagnostics())
        assertEquals(DiagnosticsUnavailableReason.NO_APP_LEVEL_API, reading.reason)
    }

    @Test
    fun `the scripted source is deterministic and always simulated`() {
        val at = Instant.parse("2026-10-10T09:00:00Z")
        val source = ScriptedDiagnosticsSource(clock = { at })
        val first = assertIs<DiagnosticsReading.Codes>(source.readDiagnostics())
        assertEquals(first, source.readDiagnostics())
        assertEquals(VehicleDataOrigin.SIMULATED, first.origin)
        assertEquals(at, first.timestamp)
        assertEquals(listOf("P1001", "B1002", "U1003"), first.codes.map { it.code })
    }

    @Test
    fun `demo codes are manufacturer-specific so none can pass for a generic diagnosis`() {
        assertTrue(ScriptedDiagnosticsSource.DEMO_CODES.all { it.isManufacturerSpecific })
        assertFailsWith<IllegalArgumentException> { ScriptedDiagnosticsSource(codes = listOf(TroubleCode("P0301"))) }
    }
}
