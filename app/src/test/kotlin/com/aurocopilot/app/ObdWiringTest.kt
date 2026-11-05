package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.ObdTransportFactory
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import com.aurocopilot.vehicleintegration.obd.ObdLink
import com.aurocopilot.vehicleintegration.obd.ObdLinkOpener
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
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
        adapter = platformWiringStandIn(),
        permissions = platformWiringPermissions,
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
    fun `OBD_ADAPTER is a graph's origin only when the binding is the OBD-II adapter, both ways (ADR-099)`() {
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), dataOrigin = VehicleDataOrigin.OBD_ADAPTER)
        }
        for (wrong in listOf(VehicleDataOrigin.PLATFORM, VehicleDataOrigin.SIMULATED, null)) {
            assertFailsWith<IllegalArgumentException>("OBD vehicle declared $wrong") {
                AuroCopilotGraph(adapter = headUnitAdapter(Elm()), modelScript = DemoSlmScripts.standard(), dataOrigin = wrong)
            }
        }
        // One ELM327, one connection: a head-unit graph refuses a second RFCOMM factory.
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(
                adapter = headUnitAdapter(Elm()),
                modelScript = DemoSlmScripts.standard(),
                dataOrigin = VehicleDataOrigin.OBD_ADAPTER,
                obdAdapters = { null },
            )
        }
    }

    /** A head unit's ELM327: speed 0 and stored code P0133. */
    private class Elm : ObdLink {
        val sent = mutableListOf<String>()
        override fun send(command: String): String {
            sent += command
            return when (command) {
                // As the RFCOMM transport returns them: read up to the `>` prompt, prompt excluded.
                "0100" -> "4100" + "%08X".format(1L shl (31 - (0x0D - 1))) + "\r"
                "010D" -> "410D00\r"
                "03" -> "43 01 33 00 00 00 00\r"
                else -> "OK\r"
            }
        }
        override fun close() = Unit
    }

    private object BluetoothHeld : PermissionState {
        override fun granted(capabilityId: String): Boolean = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
    }

    private fun headUnitAdapter(elm: Elm) = ObdLiveVehicleAdapter(ObdLinkOpener { elm }, BluetoothHeld, clock = { now })

    @Test
    fun `a head-unit graph reads stored codes over the live adapter's own link, policed (ADR-099)`() {
        val elm = Elm()
        val obd = headUnitAdapter(elm)
        val g = AuroCopilotGraph(adapter = obd, modelScript = DemoSlmScripts.standard(), clock = { now }, dataOrigin = VehicleDataOrigin.OBD_ADAPTER)
        // No link yet: stated, never "no codes".
        assertEquals(
            DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE),
            assertIs<DiagnosticsReading.NotAvailable>(g.refreshObdDiagnostics()),
        )
        obd.connect()
        val read = assertIs<DiagnosticsReading.Codes>(g.refreshObdDiagnostics())
        assertEquals(listOf(TroubleCode("P0133")), read.codes)
        assertEquals(VehicleDataOrigin.OBD_ADAPTER, read.origin)
        // Reading the codes did not close the live link.
        obd.poll()
        assertEquals(0.0, (obd.getProperty("VEHICLE_SPEED") as com.aurocopilot.domain.Value.NumberValue).v)
        assertTrue(elm.sent.none { it.startsWith("04") })
    }
}
