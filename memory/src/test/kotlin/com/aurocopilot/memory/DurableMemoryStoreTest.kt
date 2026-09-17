package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 20 (ADR-035): the properties that make the durable stores durable — survival across
 * a store instance, the persist-before-commit invariant, and fail-closed loading.
 */
class DurableMemoryStoreTest {

    private val schema = CURRENT_SCHEMA_VERSION
    private val t0 = Instant.ofEpochMilli(1_700_000_000_000L)
    private val session = UUID.fromString("22222222-2222-2222-2222-222222222222")

    private fun turn(id: String, text: String) = ConversationRecord(
        schemaVersion = schema,
        turnId = UUID.fromString(id),
        sessionId = session,
        speaker = ConversationSpeaker.USER,
        text = text,
        intentSummary = null,
        entities = emptyMap(),
        language = "EN",
        timestamp = t0,
    )

    private fun preference(key: String, value: Value, at: Instant = t0) =
        PreferenceEntry(schema, key, value, 0.9f, PreferenceProvenance.EXPLICIT_USER_STATEMENT, at)

    /** Runs [body] against a fresh temp directory and removes it afterwards. */
    private fun withTempDir(body: (Path) -> Unit) {
        val dir = createTempDirectory("aaos-memory-test")
        try {
            body(dir)
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    // ---- survival across an instance (the whole point of the sprint) ----

    @Test
    fun `conversation turns survive a restart`() {
        val storage = InMemoryByteStorage()
        DurableConversationMemoryStore(storage).apply {
            append(turn("11111111-1111-1111-1111-111111111111", "turn on the ac"))
            append(turn("33333333-3333-3333-3333-333333333333", "set it to 22"))
        }

        // A brand-new store over the same storage — the store object did not survive, the
        // bytes did.
        val reopened = DurableConversationMemoryStore(storage)
        assertEquals(2, reopened.turnsForSession(session).size)
        assertEquals("turn on the ac", reopened.turnsForSession(session).first().text)
        assertEquals(2, reopened.recentTurns(10).size)
    }

    @Test
    fun `preferences survive a restart and keep their insertion order`() {
        val storage = InMemoryByteStorage()
        DurablePreferenceMemoryStore(storage).apply {
            put(preference("zebra", Value.NumberValue(1.0)))
            put(preference("alpha", Value.NumberValue(2.0)))
            put(preference("middle", Value.StringValue("x")))
        }

        val reopened = DurablePreferenceMemoryStore(storage)
        assertEquals(listOf("zebra", "alpha", "middle"), reopened.all().keys.toList())
        assertEquals(Value.NumberValue(2.0), reopened.get("alpha")?.value)
    }

    @Test
    fun `vehicle memory survives a restart`() {
        val storage = InMemoryByteStorage()
        DurableVehicleMemoryStore(storage).put(
            VehicleMemoryEntry(schema, "vehicle-1", VehicleMemoryRecord.CapabilityFact("seat_ventilation", false), t0)
        )

        val reopened = DurableVehicleMemoryStore(storage)
        assertFalse(reopened.capabilityFact("vehicle-1", "seat_ventilation")!!.present)
        assertEquals(1, reopened.records("vehicle-1").size)
    }

    @Test
    fun `checkpoints survive a restart`() {
        val storage = InMemoryByteStorage()
        DurableAgenticMemoryStore(storage).saveCheckpoint(
            AgenticCheckpoint(schema, "thread-a", 7, mapOf("stage" to "confirm"), t0)
        )

        val reopened = DurableAgenticMemoryStore(storage)
        assertEquals(7, reopened.loadCheckpoint("thread-a")?.stepIndex)
    }

    @Test
    fun `deletion is durable too - a purged turn stays purged after a restart`() {
        val storage = InMemoryByteStorage()
        val store = DurableConversationMemoryStore(storage)
        store.append(turn("11111111-1111-1111-1111-111111111111", "first"))
        store.append(turn("33333333-3333-3333-3333-333333333333", "second"))
        assertTrue(store.deleteByTurn(UUID.fromString("11111111-1111-1111-1111-111111111111")))

        assertEquals(1, DurableConversationMemoryStore(storage).recentTurns(10).size)
    }

    // ---- the persist-before-commit invariant ----

    @Test
    fun `a failed write leaves the live state and the stored state agreeing`() {
        // Allow exactly one write, then fail every write after it.
        val backing = InMemoryByteStorage()
        val storage = FailAfterNWritesStorage(backing, succeedWrites = 1)
        val store = DurableConversationMemoryStore(storage)

        store.append(turn("11111111-1111-1111-1111-111111111111", "first"))

        assertFailsWith<java.io.IOException> {
            store.append(turn("33333333-3333-3333-3333-333333333333", "second"))
        }

        // The rejected append must have taken effect NOWHERE: not in the live store...
        assertEquals(1, store.recentTurns(10).size)
        // ...and not on disk. A mutate-then-persist implementation fails exactly here.
        assertEquals(1, DurableConversationMemoryStore(backing).recentTurns(10).size)
    }

    @Test
    fun `a failed erasure leaves the record still present everywhere`() {
        val backing = InMemoryByteStorage()
        val storage = FailAfterNWritesStorage(backing, succeedWrites = 1, failDeletes = true)
        val store = DurableConversationMemoryStore(storage)
        store.append(turn("11111111-1111-1111-1111-111111111111", "keep me"))

        assertFailsWith<java.io.IOException> { store.clear() }

        // Erasure is a delete (ADR-037), so this is the delete path's persist-before-commit
        // shape: the failure took effect nowhere.
        assertEquals(1, store.recentTurns(10).size)
        assertEquals(1, DurableConversationMemoryStore(backing).recentTurns(10).size)
    }

    // ---- fail-closed loading ----

    @Test
    fun `a corrupt stored payload refuses to construct rather than starting empty`() {
        val storage = InMemoryByteStorage()
        DurableConversationMemoryStore(storage).append(turn("11111111-1111-1111-1111-111111111111", "hello"))
        storage.corrupt(MemoryStoreId.CONVERSATION, "not a snapshot at all".toByteArray(Charsets.UTF_8))

        // Starting empty would present a wiped history as a fresh install.
        assertFailsWith<MemorySnapshotFormatException> { DurableConversationMemoryStore(storage) }
    }

    @Test
    fun `a payload written under a future format version refuses to load`() {
        val storage = InMemoryByteStorage()
        // A structurally complete header (6 fields; the checksum of an empty body is 0) that
        // declares a format version this build does not implement.
        storage.corrupt(
            MemoryStoreId.PREFERENCE,
            ("AUROCOPILOT-MEMORY\t${MemorySnapshotCodec.STORAGE_FORMAT_VERSION + 1}\t1\t" +
                "preference_store\t0\t0").toByteArray(Charsets.UTF_8),
        )
        assertFailsWith<MemorySnapshotFormatException> { DurablePreferenceMemoryStore(storage) }
    }

    // ---- the real file engine ----

    @Test
    fun `the file engine persists across a genuine process-shaped restart`() {
        withTempDir { dir ->
            DurablePreferenceMemoryStore(FileMemoryStorage(dir)).put(preference("preferred_hvac_temperature", Value.NumberValue(22.0)))

            // A completely independent engine instance over the same directory — this is the
            // closest a unit test gets to "the process died and started again".
            val reopened = DurablePreferenceMemoryStore(FileMemoryStorage(dir))
            assertEquals(Value.NumberValue(22.0), reopened.get("preferred_hvac_temperature")?.value)
        }
    }

    @Test
    fun `the file engine writes one file per logical store named after the Phase 04 store`() {
        withTempDir { dir ->
            DurablePreferenceMemoryStore(FileMemoryStorage(dir)).put(preference("k", Value.NumberValue(1.0)))
            DurableAgenticMemoryStore(FileMemoryStorage(dir)).saveCheckpoint(
                AgenticCheckpoint(schema, "thread-a", 1, emptyMap(), t0)
            )

            val files = Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }
            assertEquals(listOf("agent_checkpoint_store", "preference_store"), files)
        }
    }

    @Test
    fun `the file engine leaves no temp files behind after a successful write`() {
        withTempDir { dir ->
            val store = DurableConversationMemoryStore(FileMemoryStorage(dir))
            store.append(turn("11111111-1111-1111-1111-111111111111", "one"))
            store.append(turn("33333333-3333-3333-3333-333333333333", "two"))

            val leftovers = Files.list(dir).use { stream ->
                stream.map { it.fileName.toString() }.filter { it.endsWith(".tmp") }.toList()
            }
            assertTrue(leftovers.isEmpty(), "temp files left behind: $leftovers")
        }
    }

    @Test
    fun `a second write replaces the snapshot completely rather than appending to it`() {
        withTempDir { dir ->
            val store = DurableConversationMemoryStore(FileMemoryStorage(dir))
            store.append(turn("11111111-1111-1111-1111-111111111111", "first turn"))
            store.append(turn("33333333-3333-3333-3333-333333333333", "second turn"))
            store.clear()
            store.append(turn("44444444-4444-4444-4444-444444444444", "only me"))

            val reopened = DurableConversationMemoryStore(FileMemoryStorage(dir))
            assertEquals(listOf("only me"), reopened.recentTurns(10).map { it.text })
        }
    }

    @Test
    fun `the file engine reports which stores hold a payload`() {
        withTempDir { dir ->
            val engine = FileMemoryStorage(dir)
            assertTrue(engine.stores().isEmpty())
            DurableAgenticMemoryStore(engine).saveCheckpoint(AgenticCheckpoint(schema, "t", 0, emptyMap(), t0))
            assertEquals(setOf(MemoryStoreId.AGENTIC_CHECKPOINT), engine.stores())
            engine.delete(MemoryStoreId.AGENTIC_CHECKPOINT)
            assertTrue(engine.stores().isEmpty())
        }
    }

    @Test
    fun `reading an absent store yields null and deleting it is not an error`() {
        withTempDir { dir ->
            val engine = FileMemoryStorage(dir)
            assertNull(engine.read(MemoryStoreId.CONVERSATION))
            engine.delete(MemoryStoreId.CONVERSATION)
            assertNull(engine.read(MemoryStoreId.CONVERSATION))
        }
    }

    @Test
    fun `clearing erases the payload instead of leaving an empty snapshot behind`() {
        // ADR-037 reversed the original choice here. Persisting an empty snapshot made clear()
        // a WRITE, which the §20 consent gate could refuse — so a revoked scope could silently
        // keep the "deleted" history on disk and a restart would resurrect it. Erasure is now a
        // delete, which the gate always passes through; the cost is that "holds nothing" and
        // "was never written" are no longer distinguishable through stores().
        val storage = InMemoryByteStorage()
        val store = DurableConversationMemoryStore(storage)
        store.append(turn("11111111-1111-1111-1111-111111111111", "forget me"))
        assertTrue(storage.stores().contains(MemoryStoreId.CONVERSATION))

        store.clear()

        assertFalse(storage.stores().contains(MemoryStoreId.CONVERSATION), "clear removes the payload")
        assertTrue(store.recentTurns(10).isEmpty(), "and the live store is empty")
        assertTrue(DurableConversationMemoryStore(storage).recentTurns(10).isEmpty(), "and so is a restart")
    }
}
