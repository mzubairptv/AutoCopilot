package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.ObdTransportFactory
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-O1 (ADR-091): the OBD-II path through the composition root — a PLATFORM graph reads stored
 * codes through the chosen adapter (and only when asked), keeps the platform's answer with none
 * chosen, a SIMULATED graph keeps its demo codes, and OBD_ADAPTER is never a graph's origin.
 */
class ObdWiringTest {

    private val now = Instant.parse("2026-10-17T08:00:00Z")

    private class Adapter(private val codes: String) : ObdTransport {
        val sent = mutableListOf<String>()
        override fun send(command: String): String = codes.takeIf { command == "03" }.also { sent += command } ?: "OK"
        override fun close() = Unit
    }

    private fun platform(factory: ObdTransportFactory) = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        clock = { now },
        dataOrigin = VehicleDataOrigin.PLATFORM,
        obdAdapters = factory,
    )

    @Test
    fun `codes arrive only when asked, labelled OBD_ADAPTER, through the read-only policy`() {
        val adapter = Adapter("43 01 33 00 00 00 00")
        val g = platform { adapter }
        assertEquals(
            DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API),
            g.diagnosticsSource?.readDiagnostics(),
            "nothing is read from the car until the driver asks",
        )
        assertTrue(adapter.sent.isEmpty())

        val read = assertIs<DiagnosticsReading.Codes>(g.refreshObdDiagnostics())
        assertEquals(VehicleDataOrigin.OBD_ADAPTER, read.origin)
        assertEquals(listOf(TroubleCode("P0133")), read.codes)
        assertEquals(read, g.diagnosticsSource?.readDiagnostics(), "the surfaces read the kept reading")
        assertTrue(adapter.sent.none { it.startsWith("04") })

        g.forgetObdDiagnostics()
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API), g.diagnosticsSource?.readDiagnostics())
    }

    @Test
    fun `with no adapter chosen the platform's answer stands`() {
        val g = platform { null }
        assertEquals(DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API), g.refreshObdDiagnostics())
    }

    @Test
    fun `a simulated build keeps its labelled demo codes and has no adapter path`() {
        val g = AuroCopilotGraph(
            adapter = ScriptedDriveVehicleAdapter(clock = { now }),
            modelScript = DemoSlmScripts.standard(),
            clock = { now },
            dataOrigin = VehicleDataOrigin.SIMULATED,
            obdAdapters = { error("a simulated build must never open an adapter") },
        )
        assertNull(g.refreshObdDiagnostics())
        assertEquals(VehicleDataOrigin.SIMULATED, assertIs<DiagnosticsReading.Codes>(g.diagnosticsSource?.readDiagnostics()).origin)
    }

    @Test
    fun `OBD_ADAPTER is a reading's origin, never a graph's`() {
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), dataOrigin = VehicleDataOrigin.OBD_ADAPTER)
        }
    }
}
