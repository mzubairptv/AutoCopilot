package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceLog
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Dashboard-features rung: the graph's maintenance store. A SIMULATED graph writes its own
 * `.simulated` file — the same separation the trip history has — so demo service entries can never
 * appear in a real car's schedule after a reinstall.
 */
class MaintenanceWiringTest {

    private val dir = Files.createTempDirectory("maint-wiring")
    private val file = dir.resolve("maintenance.json")
    private val log = MaintenanceLog(items = listOf(MaintenanceItem(UUID.randomUUID(), "Oil change", 10_000.0, null, 1.0, LocalDate.of(2026, 1, 1))))

    @Test
    fun `no file, no store`() {
        assertNull(AuroCopilotGraph(modelScript = DemoSlmScripts.standard()).maintenanceStore)
    }

    @Test
    fun `a platform graph writes the named file`() {
        val g = AuroCopilotGraph(adapter = MockVehicleAdapter(), modelScript = DemoSlmScripts.standard(), dataOrigin = VehicleDataOrigin.PLATFORM, maintenanceFile = file)
        assertNotNull(g.maintenanceStore).save(log)
        assertTrue(Files.exists(file))
    }

    @Test
    fun `a simulated graph writes a separate sibling and never the platform file`() {
        val g = AuroCopilotGraph(adapter = ScriptedDriveVehicleAdapter(), modelScript = DemoSlmScripts.standard(), dataOrigin = VehicleDataOrigin.SIMULATED, maintenanceFile = file)
        assertNotNull(g.maintenanceStore).save(log)
        assertFalse(Files.exists(file), "a demo entry must not land in the real schedule")
        val written = Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() }
        assertEquals(1, written.size)
        assertTrue(written.single().contains("simulated"), "$written")
    }

    @Test
    fun `the pinned-signals store is wired only when a file is named, and round-trips through the graph`() {
        assertNull(AuroCopilotGraph(modelScript = DemoSlmScripts.standard()).dashboardPreferencesStore)
        val pinsFile = dir.resolve("dashboard_pins.json")
        val g = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), dashboardPreferencesFile = pinsFile)
        assertNotNull(g.dashboardPreferencesStore).save(com.aurocopilot.domain.analytics.DashboardPreferences(listOf("COOLANT_TEMP")))
        assertEquals(listOf("COOLANT_TEMP"), AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), dashboardPreferencesFile = pinsFile)
            .dashboardPreferencesStore!!.load().preferences.pinnedMetricIds)
    }
}
