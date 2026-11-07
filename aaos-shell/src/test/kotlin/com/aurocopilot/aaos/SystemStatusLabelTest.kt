package com.aurocopilot.aaos

import com.aurocopilot.app.ModelStatus
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Plan Phase 6: the System surface's status lines and the cockpit's destinations. */
class SystemStatusLabelTest {

    private fun status(
        vehicle: VehicleLink = VehicleLink.CONNECTED,
        origin: VehicleDataOrigin? = VehicleDataOrigin.PLATFORM,
        model: ModelStatus? = ModelStatus.DEMO_SCRIPT,
        sections: Int? = 51,
    ) = UiSystemStatus(vehicle, origin, model, sections)

    @Test
    fun `every model state has its own resource - an absent model never reads as a working one`() {
        val ids = ModelStatus.entries.map { modelStatusLabel(it).id }
        assertEquals(ids.size, ids.toSet().size, "two model states share a label")
    }

    @Test
    fun `a bound vehicle states where its data comes from`() {
        assertEquals(R.string.shell_status_vehicle_platform, systemStatusLines(status(), UxMode.PARKED).first().id)
        assertEquals(
            R.string.shell_status_vehicle_simulated,
            systemStatusLines(status(origin = VehicleDataOrigin.SIMULATED), UxMode.PARKED).first().id,
        )
    }

    @Test
    fun `connecting and not connected are distinct from connected, whatever the origin`() {
        assertEquals(R.string.shell_status_vehicle_connecting, systemStatusLines(status(vehicle = VehicleLink.CONNECTING), UxMode.UNKNOWN).first().id)
        assertEquals(
            R.string.shell_status_vehicle_not_connected,
            systemStatusLines(status(vehicle = VehicleLink.NOT_CONNECTED, origin = VehicleDataOrigin.SIMULATED), UxMode.UNKNOWN).first().id,
        )
    }

    @Test
    fun `the lines are vehicle, driving mode, model, knowledge - in that order`() {
        val lines = systemStatusLines(status(model = ModelStatus.ON_DEVICE_MODEL_ABSENT), UxMode.DRIVING)
        assertEquals(
            listOf(
                R.string.shell_status_vehicle_platform,
                drivingModeLabel(UxMode.DRIVING).id,
                R.string.shell_status_model_absent,
                R.string.shell_status_knowledge,
            ),
            lines.map { it.id },
        )
        assertEquals(listOf("51"), lines.last().args)
    }

    @Test
    fun `an unbound graph states no model line and an unloaded knowledge base`() {
        val lines = systemStatusLines(status(vehicle = VehicleLink.NOT_CONNECTED, model = null, sections = null), UxMode.UNKNOWN)
        assertEquals(3, lines.size)
        assertEquals(R.string.shell_status_knowledge_unavailable, lines.last().id)
    }

    @Test
    fun `every destination has a distinct label and the device-proven surface comes first`() {
        assertEquals(ShellDestination.COPILOT, ShellDestination.entries.first())
        val ids = ShellDestination.entries.map { destinationLabel(it).id }
        assertTrue(ids.size == ids.toSet().size)
    }

    @Test
    fun `a head unit's OBD-II origin is named as the adapter, never as the car's own system (ADR-099)`() {
        assertEquals(
            R.string.shell_status_vehicle_obd,
            systemStatusLines(status(origin = VehicleDataOrigin.OBD_ADAPTER), UxMode.PARKED).first().id,
        )
    }

    /** ADR-135 (ACR-H3): bound to no vehicle — stated as unavailable, never as connected, simulated or live. */
    @Test
    fun `an INFO_ONLY origin is stated as vehicle data unavailable, with its own resource`() {
        val line = systemStatusLines(status(origin = VehicleDataOrigin.INFO_ONLY), UxMode.UNKNOWN).first().id
        assertEquals(R.string.shell_status_vehicle_info_only, line)
        val others = listOf(null, VehicleDataOrigin.PLATFORM, VehicleDataOrigin.SIMULATED, VehicleDataOrigin.OBD_ADAPTER)
            .map { systemStatusLines(status(origin = it), UxMode.UNKNOWN).first().id }
        assertFalse(line in others, "INFO_ONLY shares a status line with another origin")
    }

    @Test
    fun `an undeclared origin is stated as plain connected, never as from the car`() {
        assertEquals(R.string.shell_status_vehicle_connected, systemStatusLines(status(origin = null), UxMode.PARKED).first().id)
    }

    @Test
    fun `while driving or unknown the conversation surface is shown, whatever was selected`() {
        for (selected in ShellDestination.entries) {
            for (mode in listOf(UxMode.DRIVING, UxMode.UNKNOWN)) {
                assertEquals(ShellDestination.COPILOT, effectiveDestination(selected, mode, needsAttention = false), "$selected/$mode")
            }
        }
    }

    @Test
    fun `the rail is offered only when a tap on it can take effect`() {
        assertTrue(railOffered(UxMode.PARKED, needsAttention = false))
        kotlin.test.assertFalse(railOffered(UxMode.PARKED, needsAttention = true), "a forced destination would ignore the tap")
        kotlin.test.assertFalse(railOffered(UxMode.DRIVING, needsAttention = false))
        kotlin.test.assertFalse(railOffered(UxMode.UNKNOWN, needsAttention = false))
    }

    @Test
    fun `parked, the selection is honoured unless something needs the driver`() {
        for (selected in ShellDestination.entries) {
            assertEquals(selected, effectiveDestination(selected, UxMode.PARKED, needsAttention = false))
            assertEquals(ShellDestination.COPILOT, effectiveDestination(selected, UxMode.PARKED, needsAttention = true))
        }
    }
}
