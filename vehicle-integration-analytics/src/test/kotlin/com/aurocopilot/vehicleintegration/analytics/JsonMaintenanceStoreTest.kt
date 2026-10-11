package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceLog
import com.aurocopilot.domain.analytics.ServiceRecord
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Dashboard-features rung: the schedule survives a round trip and fails closed like the trip store. */
class JsonMaintenanceStoreTest {

    private val dir = Files.createTempDirectory("maint")
    private val file = dir.resolve("maintenance.json")
    private val id = UUID.nameUUIDFromBytes("oil".toByteArray())
    private val log = MaintenanceLog(
        items = listOf(
            MaintenanceItem(id, "Oil change", 10_000.0, 12, 50_000.0, LocalDate.of(2026, 3, 1)),
            MaintenanceItem(UUID.nameUUIDFromBytes("wipers".toByteArray()), "Wiper blades", null, 6, null, LocalDate.of(2026, 5, 2)),
        ),
        history = listOf(ServiceRecord(id, "Oil change", LocalDate.of(2026, 3, 1), 50_000.0)),
    )

    @Test
    fun `a missing file is an empty schedule, not a problem`() {
        val loaded = JsonMaintenanceStore(file).load()
        assertEquals(MaintenanceLog(), loaded.log)
        assertNull(loaded.problem)
    }

    @Test
    fun `the schedule round-trips exactly, nulls included`() {
        JsonMaintenanceStore(file).save(log)
        val loaded = JsonMaintenanceStore(file).load()
        assertEquals(log, loaded.log)
        assertNull(loaded.problem)
        assertTrue(Files.notExists(dir.resolve("maintenance.json.tmp")), "the temp file is renamed away")
    }

    @Test
    fun `an unknown format version is disclosed and the file left untouched`() {
        Files.writeString(file, """{"formatVersion": 9, "items": []}""")
        val loaded = JsonMaintenanceStore(file).load()
        assertTrue(assertNotNull(loaded.problem).contains("version 9"))
        assertEquals(com.aurocopilot.domain.analytics.StoreProblem.UNSUPPORTED_VERSION, loaded.kind)
        assertEquals(MaintenanceLog(), loaded.log)
        assertEquals("""{"formatVersion": 9, "items": []}""", Files.readString(file))
    }

    @Test
    fun `the first save after a lossy load keeps the original as a backup, so unread entries survive`() {
        Files.writeString(file, """{"formatVersion": 9, "items": [{"id":"kept"}]}""")
        val store = JsonMaintenanceStore(file)
        assertNotNull(store.load().problem)
        store.save(MaintenanceLog(items = log.items.take(1)))
        assertEquals("""{"formatVersion": 9, "items": [{"id":"kept"}]}""", Files.readString(store.backupFile))
        // A second save does not overwrite the backup with already-rewritten content.
        store.save(log)
        assertEquals("""{"formatVersion": 9, "items": [{"id":"kept"}]}""", Files.readString(store.backupFile))
    }

    @Test
    fun `a clean load makes no backup`() {
        JsonMaintenanceStore(file).save(log)
        val store = JsonMaintenanceStore(file)
        assertNull(store.load().problem)
        store.save(log)
        assertTrue(Files.notExists(store.backupFile))
    }

    @Test
    fun `a wrongly typed interval skips the whole entry instead of dropping one half`() {
        JsonMaintenanceStore(file).save(log)
        Files.writeString(file, Files.readString(file).replaceFirst("\"intervalKm\":10000.0", "\"intervalKm\":\"ten thousand\""))
        val loaded = JsonMaintenanceStore(file).load()
        assertEquals(listOf("Wiper blades"), loaded.log.items.map { it.name })
        assertTrue(assertNotNull(loaded.problem).contains("1 unreadable"))
    }

    @Test
    fun `a malformed entry is skipped and disclosed, the rest recovered`() {
        JsonMaintenanceStore(file).save(log)
        val broken = Files.readString(file).replaceFirst("\"name\":\"Wiper blades\"", "\"name\":\"\"")
        Files.writeString(file, broken)
        val loaded = JsonMaintenanceStore(file).load()
        assertEquals(listOf("Oil change"), loaded.log.items.map { it.name })
        assertTrue(assertNotNull(loaded.problem).contains("1 unreadable"))
        assertEquals(com.aurocopilot.domain.analytics.StoreProblem.ENTRIES_SKIPPED, loaded.kind)
    }
}
