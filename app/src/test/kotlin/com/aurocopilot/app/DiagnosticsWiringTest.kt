package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import com.aurocopilot.vehicleintegration.analytics.PlatformDiagnosticsSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

/** OBD-UI plan P4: the graph's diagnostics source follows the DECLARED origin, and only it. */
class DiagnosticsWiringTest {

    private fun graph(adapter: com.aurocopilot.domain.VehicleAdapter, origin: VehicleDataOrigin?) =
        AuroCopilotGraph(adapter = adapter, permissions = platformWiringPermissions, modelScript = DemoSlmScripts.standard(), dataOrigin = origin)

    @Test
    fun `a platform binding states that codes are not available`() {
        assertSame(PlatformDiagnosticsSource, graph(platformWiringStandIn(), VehicleDataOrigin.PLATFORM).diagnosticsSource)
    }

    @Test
    fun `a simulated binding reports simulated demo codes`() {
        val reading = graph(ScriptedDriveVehicleAdapter(), VehicleDataOrigin.SIMULATED).diagnosticsSource!!.readDiagnostics()
        assertEquals(VehicleDataOrigin.SIMULATED, assertIs<DiagnosticsReading.Codes>(reading).origin)
    }

    @Test
    fun `an undeclared binding has no diagnostics surface`() {
        assertNull(graph(MockVehicleAdapter(), null).diagnosticsSource)
    }
}
