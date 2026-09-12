package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Edge-case coverage for the four in-memory stores (conversation, preference, vehicle,
 * agentic) that the main store tests do not explicitly exercise.
 */
class MemoryStoreEdgeCaseTest {

    private val now = Instant.ofEpochMilli(1_700_000_000_000L)

    // ---- ConversationMemoryStore ----

    @Test
    fun recentTurnsZeroReturnsEmptyList() {
        val store = InMemoryConversationMemoryStore()
        val session = UUID.randomUUID()
        store.append(
            ConversationRecord(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                turnId = UUID.randomUUID(), sessionId = session,
                speaker = ConversationSpeaker.USER, text = "hello",
                intentSummary = null, entities = emptyMap(), language = "EN", timestamp = now,
            ),
        )
        assertTrue(store.recentTurns(0).isEmpty())
    }

    @Test
    fun interleavedSessionsReturnCorrectOrderPerSession() {
        val store = InMemoryConversationMemoryStore()
        val s1 = UUID.randomUUID()
        val s2 = UUID.randomUUID()

        store.append(record(sessionId = s1, offsetMs = 0, text = "s1-first"))
        store.append(record(sessionId = s2, offsetMs = 1, text = "s2-first"))
        store.append(record(sessionId = s1, offsetMs = 2, text = "s1-second"))
        store.append(record(sessionId = s2, offsetMs = 3, text = "s2-second"))

        val s1Turns = store.turnsForSession(s1)
        val s2Turns = store.turnsForSession(s2)

        assertEquals(listOf("s1-first", "s1-second"), s1Turns.map { it.text })
        assertEquals(listOf("s2-first", "s2-second"), s2Turns.map { it.text })
    }

    private fun record(
        sessionId: UUID = UUID.randomUUID(),
        offsetMs: Long = 0,
        text: String = "turn",
    ) = ConversationRecord(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        turnId = UUID.randomUUID(),
        sessionId = sessionId,
        speaker = ConversationSpeaker.USER,
        text = text,
        intentSummary = null,
        entities = emptyMap(),
        language = "EN",
        timestamp = now.plusMillis(offsetMs),
    )

    // ---- PreferenceMemoryStore ----

    @Test
    fun overwriteChangesProvenance() {
        val store = InMemoryPreferenceMemoryStore()
        val key = "preferred_temp"
        store.put(
            PreferenceEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                key = key,
                value = Value.NumberValue(21.0),
                confidence = 0.9f,
                provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
                updatedAt = now,
            ),
        )
        store.put(
            PreferenceEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                key = key,
                value = Value.NumberValue(23.0),
                confidence = 0.8f,
                provenance = PreferenceProvenance.INFERRED_USAGE,
                updatedAt = now.plusMillis(1),
            ),
        )

        val retrieved = store.get(key)!!
        assertEquals(23.0, (retrieved.value as Value.NumberValue).v)
        assertEquals(PreferenceProvenance.INFERRED_USAGE, retrieved.provenance)
    }

    // ---- VehicleMemoryStore ----

    @Test
    fun multipleRecordTypesPerVehicleAreRetrievable() {
        val store = InMemoryVehicleMemoryStore()
        val vin = "VIN-TEST"

        store.put(
            VehicleMemoryEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                vehicleId = vin,
                record = VehicleMemoryRecord.CapabilityFact("seat_ventilation", present = true),
                cachedAt = now,
            ),
        )
        store.put(
            VehicleMemoryEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                vehicleId = vin,
                record = VehicleMemoryRecord.OemIdentifier(known = true, oemName = "OEM-X"),
                cachedAt = now,
            ),
        )
        store.put(
            VehicleMemoryEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                vehicleId = vin,
                record = VehicleMemoryRecord.CapabilitySetSnapshot(setOf("hvac.temperature", "audio.volume")),
                cachedAt = now,
            ),
        )

        val records = store.records(vin)
        assertEquals(3, records.size)
        assertEquals(true, store.capabilityFact(vin, "seat_ventilation")?.present)
        assertEquals("OEM-X", (records.first { it.record is VehicleMemoryRecord.OemIdentifier }.record as VehicleMemoryRecord.OemIdentifier).oemName)
    }

    // ---- AgenticMemoryStore ----

    @Test
    fun checkpointOverwriteKeepsLatestOnly() {
        val store = InMemoryAgenticMemoryStore()
        val thread = "thread-1"

        store.saveCheckpoint(
            AgenticCheckpoint(CURRENT_SCHEMA_VERSION, thread, 1, mapOf("step" to "route"), now),
        )
        store.saveCheckpoint(
            AgenticCheckpoint(CURRENT_SCHEMA_VERSION, thread, 2, mapOf("step" to "retrieve"), now.plusMillis(1)),
        )
        store.saveCheckpoint(
            AgenticCheckpoint(CURRENT_SCHEMA_VERSION, thread, 3, mapOf("step" to "respond"), now.plusMillis(2)),
        )

        val loaded = store.loadCheckpoint(thread)!!
        assertEquals(3, loaded.stepIndex)
        assertEquals("respond", loaded.state["step"])
    }

    @Test
    fun checkpointsForDifferentThreadsAreIndependent() {
        val store = InMemoryAgenticMemoryStore()
        store.saveCheckpoint(AgenticCheckpoint(CURRENT_SCHEMA_VERSION, "t1", 5, mapOf("a" to "b"), now))
        store.saveCheckpoint(AgenticCheckpoint(CURRENT_SCHEMA_VERSION, "t2", 7, mapOf("c" to "d"), now))

        assertEquals(5, store.loadCheckpoint("t1")?.stepIndex)
        assertEquals(7, store.loadCheckpoint("t2")?.stepIndex)

        store.clearCheckpoint("t1")
        assertNull(store.loadCheckpoint("t1"))
        assertEquals(7, store.loadCheckpoint("t2")?.stepIndex)
    }
}
