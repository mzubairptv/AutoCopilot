package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Wire-shape discipline for :memory records (ADR-015 schemaVersion + spec §0 closed enums). */
class MemoryWireShapeTest {

    private val now = java.time.Instant.ofEpochMilli(1_700_000_000_000L)

    @Test
    fun `preference entry rejects a future schema version - fail closed`() {
        assertFailsWith<IllegalArgumentException> {
            PreferenceEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION + 1,
                key = "preferred_hvac_temperature",
                value = Value.NumberValue(23.0),
                confidence = 0.9f,
                provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
                updatedAt = now,
            )
        }
    }

    @Test
    fun `preference entry rejects blank keys and out-of-range confidence`() {
        assertFailsWith<IllegalArgumentException> {
            PreferenceEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                key = " ",
                value = Value.NumberValue(23.0),
                confidence = 0.9f,
                provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
                updatedAt = now,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            PreferenceEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                key = "k",
                value = Value.NumberValue(23.0),
                confidence = 1.4f,
                provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
                updatedAt = now,
            )
        }
    }

    @Test
    fun `preference provenance is a closed set - unknown wire rejected never coerced`() {
        assertFailsWith<IllegalArgumentException> {
            PreferenceProvenance.fromWire("i_think_so")
        }
        assertEquals(PreferenceProvenance.EXPLICIT_USER_STATEMENT, PreferenceProvenance.fromWire("explicit_user_statement"))
    }

    @Test
    fun `conversation speaker is a closed set - unknown wire rejected never coerced`() {
        assertFailsWith<IllegalArgumentException> {
            ConversationSpeaker.fromWire("SYSTEM")
        }
        assertEquals(ConversationSpeaker.USER, ConversationSpeaker.fromWire("USER"))
    }

    @Test
    fun `conversation record rejects blank text and blank language`() {
        assertFailsWith<IllegalArgumentException> {
            ConversationRecord(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                turnId = java.util.UUID.randomUUID(),
                sessionId = java.util.UUID.randomUUID(),
                speaker = ConversationSpeaker.USER,
                text = "  ",
                intentSummary = null,
                entities = emptyMap(),
                language = "EN",
                timestamp = now,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ConversationRecord(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                turnId = java.util.UUID.randomUUID(),
                sessionId = java.util.UUID.randomUUID(),
                speaker = ConversationSpeaker.USER,
                text = "AC on kar do",
                intentSummary = null,
                entities = emptyMap(),
                language = " ",
                timestamp = now,
            )
        }
    }

    @Test
    fun `vehicle memory entry rejects blank vehicle ids`() {
        assertFailsWith<IllegalArgumentException> {
            VehicleMemoryEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                vehicleId = "",
                record = VehicleMemoryRecord.CapabilityFact("seat_ventilation", present = false),
                cachedAt = now,
            )
        }
    }

    @Test
    fun `oem identifier must carry a name when known`() {
        assertFailsWith<IllegalArgumentException> {
            VehicleMemoryRecord.OemIdentifier(known = true, oemName = null)
        }
        VehicleMemoryRecord.OemIdentifier(known = false, oemName = null) // valid
    }

    @Test
    fun `agentic checkpoint rejects future schema versions and negative steps`() {
        assertFailsWith<IllegalArgumentException> {
            AgenticCheckpoint(
                schemaVersion = CURRENT_SCHEMA_VERSION + 1,
                threadId = "t1",
                stepIndex = 0,
                state = emptyMap(),
                savedAt = now,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AgenticCheckpoint(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                threadId = "t1",
                stepIndex = -1,
                state = emptyMap(),
                savedAt = now,
            )
        }
    }
}

class PreferenceMemoryStoreTest {

    private val now = java.time.Instant.ofEpochMilli(1_700_000_000_000L)

    private fun entry(key: String, value: Double, provenance: PreferenceProvenance) = PreferenceEntry(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        key = key,
        value = Value.NumberValue(value),
        confidence = 0.9f,
        provenance = provenance,
        updatedAt = now,
    )

    @Test
    fun `put get all delete roundtrip - user-controlled persistence only`() {
        val store = InMemoryPreferenceMemoryStore()
        assertNull(store.get("preferred_hvac_temperature"))

        store.put(entry("preferred_hvac_temperature", 23.0, PreferenceProvenance.EXPLICIT_USER_STATEMENT))
        assertEquals(23.0, (store.get("preferred_hvac_temperature")!!.value as Value.NumberValue).v)
        assertEquals(1, store.all().size)

        assertTrue(store.delete("preferred_hvac_temperature"))
        assertFalse(store.delete("preferred_hvac_temperature"))
        assertNull(store.get("preferred_hvac_temperature"))
    }

    @Test
    fun `put overwrites and returns the previous entry`() {
        val store = InMemoryPreferenceMemoryStore()
        val first = store.put(entry("preferred_audio_volume", 30.0, PreferenceProvenance.EXPLICIT_USER_STATEMENT))
        assertNull(first)
        val previous = store.put(entry("preferred_audio_volume", 45.0, PreferenceProvenance.EXPLICIT_USER_STATEMENT))
        assertEquals(30.0, (previous!!.value as Value.NumberValue).v)
    }

    @Test
    fun `clear is the full-scope deletion seam`() {
        val store = InMemoryPreferenceMemoryStore()
        store.put(entry("a", 1.0, PreferenceProvenance.INFERRED_USAGE))
        store.put(entry("b", 2.0, PreferenceProvenance.INFERRED_USAGE))
        store.clear()
        assertTrue(store.all().isEmpty())
    }
}

class ConversationMemoryStoreTest {

    private val now = java.time.Instant.ofEpochMilli(1_700_000_000_000L)

    private fun record(
        turnId: java.util.UUID = java.util.UUID.randomUUID(),
        sessionId: java.util.UUID = java.util.UUID.randomUUID(),
        offsetMs: Long = 0,
        speaker: ConversationSpeaker = ConversationSpeaker.USER,
    ) = ConversationRecord(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        turnId = turnId,
        sessionId = sessionId,
        speaker = speaker,
        text = "turn at $offsetMs",
        intentSummary = null,
        entities = emptyMap(),
        language = "EN",
        timestamp = now.plusMillis(offsetMs),
    )

    @Test
    fun `chronological primary access pattern`() {
        val store = InMemoryConversationMemoryStore()
        val session = java.util.UUID.randomUUID()
        store.append(record(sessionId = session, offsetMs = 0))
        store.append(record(sessionId = session, offsetMs = 1, speaker = ConversationSpeaker.ASSISTANT))
        store.append(record(sessionId = session, offsetMs = 2))

        val turns = store.turnsForSession(session)
        assertEquals(listOf(0L, 1L, 2L), turns.map { it.timestamp.toEpochMilli() - now.toEpochMilli() })
        assertEquals(3, store.recentTurns(10).size)
        assertEquals(2, store.recentTurns(2).size)
    }

    @Test
    fun `deleteByTurn removes exactly one turn`() {
        val store = InMemoryConversationMemoryStore()
        val target = java.util.UUID.randomUUID()
        store.append(record(turnId = target))
        store.append(record())

        assertTrue(store.deleteByTurn(target))
        assertEquals(1, store.recentTurns(10).size)
    }

    @Test
    fun `deleteBySession removes only that session's turns and returns the count`() {
        val store = InMemoryConversationMemoryStore()
        val s1 = java.util.UUID.randomUUID()
        val s2 = java.util.UUID.randomUUID()
        repeat(3) { store.append(record(sessionId = s1)) }
        repeat(2) { store.append(record(sessionId = s2)) }

        assertEquals(3, store.deleteBySession(s1))
        assertEquals(2, store.turnsForSession(s2).size)
        assertTrue(store.turnsForSession(s1).isEmpty())
    }

    @Test
    fun `purgeOlderThan implements age-based retention`() {
        val store = InMemoryConversationMemoryStore()
        store.append(record(offsetMs = 0))
        store.append(record(offsetMs = 10))

        val purged = store.purgeOlderThan(now.plusMillis(5))
        assertEquals(1, purged)
        assertEquals(1, store.recentTurns(10).size)
    }
}

class VehicleMemoryStoreTest {

    private val now = java.time.Instant.ofEpochMilli(1_700_000_000_000L)

    private fun entry(vehicleId: String, record: VehicleMemoryRecord) = VehicleMemoryEntry(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        vehicleId = vehicleId,
        record = record,
        cachedAt = now,
    )

    @Test
    fun `records are isolated per vehicle identity`() {
        val store = InMemoryVehicleMemoryStore()
        store.put(entry("VIN-1", VehicleMemoryRecord.CapabilityFact("seat_ventilation", present = false)))
        store.put(entry("VIN-2", VehicleMemoryRecord.CapabilityFact("seat_ventilation", present = true)))

        assertEquals(false, store.capabilityFact("VIN-1", "seat_ventilation")?.present)
        assertEquals(true, store.capabilityFact("VIN-2", "seat_ventilation")?.present)
        assertNull(store.capabilityFact("VIN-3", "seat_ventilation"))
    }

    @Test
    fun `put replaces the previous record of the same kind and returns it`() {
        val store = InMemoryVehicleMemoryStore()
        store.put(entry("VIN-1", VehicleMemoryRecord.CapabilityFact("seat_ventilation", present = false)))
        val previous = store.put(entry("VIN-1", VehicleMemoryRecord.CapabilityFact("seat_ventilation", present = true)))
        assertEquals(false, (previous!!.record as VehicleMemoryRecord.CapabilityFact).present)
        assertEquals(1, store.records("VIN-1").size)
    }

    @Test
    fun `remove forgets one vehicle`() {
        val store = InMemoryVehicleMemoryStore()
        store.put(entry("VIN-1", VehicleMemoryRecord.CapabilityFact("seat_ventilation", present = false)))
        store.put(entry("VIN-1", VehicleMemoryRecord.CapabilitySetSnapshot(setOf("hvac.temperature"))))
        store.put(entry("VIN-2", VehicleMemoryRecord.OemIdentifier(known = true, oemName = "OEM-X")))

        assertEquals(2, store.remove("VIN-1"))
        assertTrue(store.records("VIN-1").isEmpty())
        assertEquals(1, store.records("VIN-2").size)
    }
}

class AgenticMemoryStoreTest {

    private val now = java.time.Instant.ofEpochMilli(1_700_000_000_000L)

    @Test
    fun `save load overwrite - workflow state only, latest checkpoint per thread`() {
        val store = InMemoryAgenticMemoryStore()
        assertNull(store.loadCheckpoint("thread-1"))

        store.saveCheckpoint(AgenticCheckpoint(CURRENT_SCHEMA_VERSION, "thread-1", 1, mapOf("step" to "route"), now))
        store.saveCheckpoint(AgenticCheckpoint(CURRENT_SCHEMA_VERSION, "thread-1", 2, mapOf("step" to "retrieve"), now.plusMillis(1)))

        val loaded = store.loadCheckpoint("thread-1")
        assertEquals(2, loaded?.stepIndex)
        assertEquals("retrieve", loaded?.state?.get("step"))
    }

    @Test
    fun `checkpoints are short-lived - clear per thread and clearAll`() {
        val store = InMemoryAgenticMemoryStore()
        store.saveCheckpoint(AgenticCheckpoint(CURRENT_SCHEMA_VERSION, "t1", 0, emptyMap(), now))
        store.saveCheckpoint(AgenticCheckpoint(CURRENT_SCHEMA_VERSION, "t2", 0, emptyMap(), now))

        assertTrue(store.clearCheckpoint("t1"))
        assertFalse(store.clearCheckpoint("t1"))
        assertNull(store.loadCheckpoint("t1"))
        store.clearAll()
        assertNull(store.loadCheckpoint("t2"))
    }
}
