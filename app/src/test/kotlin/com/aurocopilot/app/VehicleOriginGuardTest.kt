package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.vehicleintegration.MockPermissionState
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A test double for the graph's PLATFORM wiring, for tests about what a PLATFORM graph does around the
 * vehicle (files, diagnostics, reply paths). It behaves like the mock, and its name says it is no car.
 * The graph refuses a [MockVehicleAdapter] declared PLATFORM (ADR-131), which is the mislabel production
 * code could actually make; a deliberate wrapper like this one can only be written on purpose.
 */
internal fun platformWiringStandIn(): VehicleAdapter = object : VehicleAdapter by MockVehicleAdapter() {}

/** The stand-in's named permission state: the graph refuses grant-all on a PLATFORM graph (ADR-132). */
internal val platformWiringPermissions: PermissionState = MockPermissionState(defaultGranted = true, defaultSystemSigned = true)

/** ADR-131: the declared origin and the bound vehicle cannot disagree in the direction that would mislead. */
class VehicleOriginGuardTest {

    @Test
    fun `a mock can never be declared a real vehicle`() {
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), dataOrigin = VehicleDataOrigin.PLATFORM)
        }
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(adapter = MockVehicleAdapter(), modelScript = DemoSlmScripts.standard(), dataOrigin = VehicleDataOrigin.PLATFORM)
        }
    }

    @Test
    fun `a real vehicle cannot be bound with grant-all permissions`() {
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(
                adapter = platformWiringStandIn(),
                permissions = GrantAllPermissions,
                modelScript = DemoSlmScripts.standard(),
                dataOrigin = VehicleDataOrigin.PLATFORM,
            )
        }
        assertEquals(
            VehicleDataOrigin.PLATFORM,
            AuroCopilotGraph(
                adapter = platformWiringStandIn(),
                permissions = platformWiringPermissions,
                modelScript = DemoSlmScripts.standard(),
                dataOrigin = VehicleDataOrigin.PLATFORM,
            ).dataOrigin,
        )
    }

    @Test
    fun `a mock graph that claims no real vehicle still builds`() {
        assertNull(AuroCopilotGraph(modelScript = DemoSlmScripts.standard()).dataOrigin)
        assertEquals(
            VehicleDataOrigin.SIMULATED,
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), dataOrigin = VehicleDataOrigin.SIMULATED).dataOrigin,
        )
    }

    @Test
    fun `a verified command on the simulated car says it was simulated`() {
        val g = AuroCopilotGraph(
            adapter = ScriptedDriveVehicleAdapter(),
            modelScript = DemoSlmScripts.standard(),
            dataOrigin = VehicleDataOrigin.SIMULATED,
        )
        val outcome = g.textTurns.process(g.textTurns.openSession(), "set the temperature to 24")
        assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(outcome.response.text.endsWith("(Simulated data, not from a real vehicle.)"), outcome.response.text)
    }
}
