package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DashboardPreferences
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Favourites rung: pins round-trip, and a bad file loads as "no pins" with the problem stated. */
class JsonDashboardPreferencesStoreTest {

    private val file = Files.createTempDirectory("pins").resolve("dashboard_pins.json")

    @Test
    fun `pins round-trip in order, and a missing file is no pins and no problem`() {
        val store = JsonDashboardPreferencesStore(file)
        assertEquals(DashboardPreferences(), store.load().preferences)
        assertNull(store.load().problem)
        store.save(DashboardPreferences(listOf("COOLANT_TEMP", "VEHICLE_SPEED")))
        assertEquals(listOf("COOLANT_TEMP", "VEHICLE_SPEED"), JsonDashboardPreferencesStore(file).load().preferences.pinnedMetricIds)
    }

    @Test
    fun `an unknown version or a rule-breaking list is stated and loads as no pins`() {
        Files.writeString(file, """{"formatVersion": 2, "pinned": ["A"]}""")
        val v = JsonDashboardPreferencesStore(file).load()
        assertTrue(assertNotNull(v.problem).contains("version 2"))
        assertEquals(com.aurocopilot.domain.analytics.StoreProblem.UNSUPPORTED_VERSION, v.kind)
        assertEquals(DashboardPreferences(), v.preferences)

        Files.writeString(file, """{"formatVersion": 1, "pinned": ["A", "A"]}""")
        val dup = JsonDashboardPreferencesStore(file).load()
        assertNotNull(dup.problem, "a duplicate list is rejected whole, never trimmed")
        assertEquals(DashboardPreferences(), dup.preferences)
    }

    @Test
    fun `a missing list or a non-text entry is rejected, never turned into ids`() {
        for (bad in listOf("""{"formatVersion": 1}""", """{"formatVersion": 1, "pinned": ["A", 5]}""", """{"formatVersion": 1, "pinned": [null]}""")) {
            Files.writeString(file, bad)
            val r = JsonDashboardPreferencesStore(file).load()
            assertNotNull(r.problem, bad)
            assertEquals(DashboardPreferences(), r.preferences, bad)
        }
    }

    @Test
    fun `the first save after a rejected load keeps the original as a backup`() {
        Files.writeString(file, """{"formatVersion": 1, "pinned": ["A", "A"]}""")
        val store = JsonDashboardPreferencesStore(file)
        assertNotNull(store.load().problem)
        store.save(DashboardPreferences(listOf("B")))
        assertEquals("""{"formatVersion": 1, "pinned": ["A", "A"]}""", Files.readString(store.backupFile))
        assertEquals(listOf("B"), JsonDashboardPreferencesStore(file).load().preferences.pinnedMetricIds)
    }
}
