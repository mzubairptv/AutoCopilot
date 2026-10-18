package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.analytics.UnavailableReasons
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * ADR-092: the composition root binds the narrator's sensor gate to the executor's policy engine,
 * so the RULE LEG — which had no authorization before — is restricted to permitted sensors too.
 */
class AnalyticsSensorGateWiringTest {

    /** A runtime-permission speed signal, so a permission state can actually deny it. */
    private val speed = MockVehicleAdapter.DEFAULT_CAPABILITIES.first().copy(
        id = "VEHICLE_SPEED",
        category = "POWERTRAIN",
        writable = false,
        protectionLevel = ProtectionLevel.DANGEROUS,
    )

    private fun graph(speedGranted: Boolean) = AuroCopilotGraph(
        adapter = MockVehicleAdapter(capabilities = MockVehicleAdapter.DEFAULT_CAPABILITIES + speed),
        permissions = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = capabilityId != "VEHICLE_SPEED" || speedGranted
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = capabilityId != "VEHICLE_SPEED" || speedGranted
        },
        modelScript = DemoSlmScripts.standard(),
        enableAnalytics = true,
    )

    @Test
    fun `the rule leg refuses a speed answer when the speed permission is denied, and audits it`() {
        val g = graph(speedGranted = false)
        val answer = assertNotNull(assertNotNull(g.analyticsNarrator).answer("what is my current speed", Language.EN))
        assertEquals(UnavailableReasons.SENSOR_NOT_PERMITTED, answer.unavailableReason)
        assertTrue(g.auditLog.events().any { it.type == SecurityEventType.PERMISSION_DENIAL }, "the denial is on the audit trail")
    }

    @Test
    fun `with the permission granted the same question is not refused`() {
        val answer = assertNotNull(assertNotNull(graph(speedGranted = true).analyticsNarrator).answer("what is my current speed", Language.EN))
        assertNotEquals(UnavailableReasons.SENSOR_NOT_PERMITTED, answer.unavailableReason)
    }
}
