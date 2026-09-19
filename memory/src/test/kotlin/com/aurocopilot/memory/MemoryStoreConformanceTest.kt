package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 20 (ADR-035): ONE conformance suite, run against BOTH implementations of each of
 * the four store ports.
 *
 * The durable stores are a second implementation of contracts that already had one. Two
 * implementations of one contract drift — the durable one is the newer, less-exercised, and
 * the one that will be silently wrong if someone "simplifies" a filter while adding
 * persistence. Asserting their equivalence once here means a divergence is a build failure
 * rather than a behavioural difference discovered in the car.
 *
 * ## Two dimensions, and why both are needed
 *
 * 1. **Semantics** — every assertion runs against both implementations, so the port's
 *    observable contract is identical either way.
 * 2. **Persistence fidelity** — where the store has a backing, the suite also REOPENS a fresh
 *    store over the same backing and compares observable state.
 *
 * Dimension 2 is not redundant. Without it the suite would pass a durable store that
 * implemented every in-memory query correctly but silently dropped records when persisting —
 * every assertion reads the live instance, which is correct in memory. `reopen` is null for
 * the in-memory implementations because they have no backing to reopen over; asserting a
 * fresh empty store equals a populated one would be a meaningless assertion, and a test that
 * asserts nothing is worse than no test.
 */
class MemoryStoreConformanceTest {

    private val schema = CURRENT_SCHEMA_VERSION
    private val t0 = Instant.ofEpochMilli(1_700_000_000_000L)
    private val sessionA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val sessionB = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")

    private fun turn(id: String, session: UUID, text: String, at: Instant = t0) = ConversationRecord(
        schemaVersion = schema,
        turnId = UUID.fromString(id),
        sessionId = session,
        speaker = ConversationSpeaker.USER,
        text = text,
        intentSummary = null,
        entities = emptyMap(),
        language = "EN",
        timestamp = at,
    )

    private fun preference(key: String, value: Value) =
        PreferenceEntry(schema, key, value, 0.5f, PreferenceProvenance.DEFAULT, t0)

    private fun fact(vehicleId: String, featureId: String, present: Boolean) =
        VehicleMemoryEntry(schema, vehicleId, VehicleMemoryRecord.CapabilityFact(featureId, present), t0)

    // ---- conversation ----

    @Test
    fun `in-memory conversation store conforms`() =
        conversationConformance(open = { InMemoryConversationMemoryStore() }, reopen = null)

    @Test
    fun `durable conversation store conforms`() {
        val storage = InMemoryByteStorage()
        conversationConformance(
            open = { DurableConversationMemoryStore(storage) },
            reopen = { DurableConversationMemoryStore(storage) },
        )
    }

    /**
     * Sprint 24 (ADR-040): the same shared suite with a payload codec between the store and the
     * medium. Sealing is supposed to be invisible to store semantics; a decorator that changed
     * any of them would be a second implementation of the port, not a decoration of it. The
     * four variants below are what makes that a checked claim rather than a comment.
     */
    @Test
    fun `durable conversation store conforms with a payload codec in the path`() {
        val storage = InMemoryByteStorage()
        val coded = { EncryptingMemoryStorage(storage, TestPayloadCodec()) }
        conversationConformance(
            open = { DurableConversationMemoryStore(coded()) },
            reopen = { DurableConversationMemoryStore(coded()) },
        )
    }

    private fun conversationConformance(
        open: () -> ConversationMemoryStore,
        reopen: (() -> ConversationMemoryStore)?,
    ) {
        val store = open()
        store.append(turn("11111111-1111-1111-1111-111111111111", sessionA, "first"))
        store.append(turn("22222222-2222-2222-2222-222222222222", sessionB, "other session"))
        store.append(turn("33333333-3333-3333-3333-333333333333", sessionA, "third"))

        assertEquals(listOf("first", "third"), store.turnsForSession(sessionA).map { it.text })
        assertEquals(listOf("other session"), store.turnsForSession(sessionB).map { it.text })

        // recentTurns is chronological with the newest LAST, and clamps to the store size.
        assertEquals(listOf("other session", "third"), store.recentTurns(2).map { it.text })
        assertEquals(3, store.recentTurns(99).size)
        assertTrue(store.recentTurns(0).isEmpty())
        assertFailsWith<IllegalArgumentException> { store.recentTurns(-1) }

        reopen?.let {
            val fresh = it()
            assertEquals(store.recentTurns(1000), fresh.recentTurns(1000), "reopened store lost turns")
            assertEquals(store.turnsForSession(sessionA), fresh.turnsForSession(sessionA), "reopened store lost a session")
        }

        // deleteByTurn reports whether the turn existed.
        assertTrue(store.deleteByTurn(UUID.fromString("11111111-1111-1111-1111-111111111111")))
        assertFalse(store.deleteByTurn(UUID.fromString("11111111-1111-1111-1111-111111111111")))

        // deleteBySession reports the number removed.
        assertEquals(1, store.deleteBySession(sessionA))
        assertEquals(0, store.deleteBySession(sessionA))

        // purgeOlderThan is STRICTLY before the cutoff, and reports the count.
        store.append(turn("44444444-4444-4444-4444-444444444444", sessionB, "old", t0))
        store.append(turn("55555555-5555-5555-5555-555555555555", sessionB, "new", t0.plusMillis(10)))
        // The two t0 turns go; the turn exactly AT the cutoff stays.
        assertEquals(2, store.purgeOlderThan(t0.plusMillis(10)))
        assertEquals(listOf("new"), store.recentTurns(10).map { it.text })
        assertEquals(0, store.purgeOlderThan(t0.plusMillis(10)))

        store.clear()
        assertTrue(store.recentTurns(10).isEmpty())

        reopen?.let {
            assertTrue(it().recentTurns(10).isEmpty(), "a cleared store came back populated")
        }
    }

    // ---- preference ----

    @Test
    fun `in-memory preference store conforms`() =
        preferenceConformance(open = { InMemoryPreferenceMemoryStore() }, reopen = null)

    @Test
    fun `durable preference store conforms`() {
        val storage = InMemoryByteStorage()
        preferenceConformance(
            open = { DurablePreferenceMemoryStore(storage) },
            reopen = { DurablePreferenceMemoryStore(storage) },
        )
    }

    /** See the conversation variant above for why the codec copies of this suite exist. */
    @Test
    fun `durable preference store conforms with a payload codec in the path`() {
        val storage = InMemoryByteStorage()
        val coded = { EncryptingMemoryStorage(storage, TestPayloadCodec()) }
        preferenceConformance(
            open = { DurablePreferenceMemoryStore(coded()) },
            reopen = { DurablePreferenceMemoryStore(coded()) },
        )
    }

    private fun preferenceConformance(
        open: () -> PreferenceMemoryStore,
        reopen: (() -> PreferenceMemoryStore)?,
    ) {
        val store = open()
        assertNull(store.get("absent"))

        // put returns the PREVIOUS entry: null when the key was new, the old value otherwise.
        assertNull(store.put(preference("a", Value.NumberValue(1.0))))
        assertEquals(Value.NumberValue(1.0), store.put(preference("a", Value.NumberValue(2.0)))?.value)
        store.put(preference("b", Value.BooleanValue(true)))

        assertEquals(Value.NumberValue(2.0), store.get("a")?.value)
        assertEquals(listOf("a", "b"), store.all().keys.toList())

        reopen?.let {
            val fresh = it()
            assertEquals(store.all(), fresh.all(), "reopened store lost preferences")
            assertEquals(listOf("a", "b"), fresh.all().keys.toList(), "reopened store lost insertion order")
        }

        assertTrue(store.delete("a"))
        assertFalse(store.delete("a"))
        assertNull(store.get("a"))

        store.clear()
        assertTrue(store.all().isEmpty())

        reopen?.let {
            assertTrue(it().all().isEmpty(), "a cleared store came back populated")
        }
    }

    // ---- vehicle memory ----

    @Test
    fun `in-memory vehicle store conforms`() =
        vehicleConformance(open = { InMemoryVehicleMemoryStore() }, reopen = null)

    @Test
    fun `durable vehicle store conforms`() {
        val storage = InMemoryByteStorage()
        vehicleConformance(
            open = { DurableVehicleMemoryStore(storage) },
            reopen = { DurableVehicleMemoryStore(storage) },
        )
    }

    /** See the conversation variant above for why the codec copies of this suite exist. */
    @Test
    fun `durable vehicle store conforms with a payload codec in the path`() {
        val storage = InMemoryByteStorage()
        val coded = { EncryptingMemoryStorage(storage, TestPayloadCodec()) }
        vehicleConformance(
            open = { DurableVehicleMemoryStore(coded()) },
            reopen = { DurableVehicleMemoryStore(coded()) },
        )
    }

    private fun vehicleConformance(
        open: () -> VehicleMemoryStore,
        reopen: (() -> VehicleMemoryStore)?,
    ) {
        val store = open()
        assertTrue(store.records("v1").isEmpty())
        assertNull(store.capabilityFact("v1", "seat_ventilation"))

        assertNull(store.put(fact("v1", "seat_ventilation", false)))
        // One record per record KIND: re-caching the same kind replaces and returns the old.
        val replaced = assertNotNull(store.put(fact("v1", "seat_ventilation", true)))
        assertFalse((replaced.record as VehicleMemoryRecord.CapabilityFact).present)
        assertEquals(1, store.records("v1").size)

        // A different record kind coexists rather than replacing.
        store.put(VehicleMemoryEntry(schema, "v1", VehicleMemoryRecord.OemIdentifier(true, "Acme"), t0))
        assertEquals(2, store.records("v1").size)
        assertTrue(store.capabilityFact("v1", "seat_ventilation")!!.present)

        store.put(fact("v2", "fan_speed", true))

        reopen?.let {
            val fresh = it()
            assertEquals(store.records("v1"), fresh.records("v1"), "reopened store lost vehicle records")
            assertEquals(store.records("v2"), fresh.records("v2"), "reopened store lost a second vehicle")
            assertEquals(
                store.capabilityFact("v1", "seat_ventilation"),
                fresh.capabilityFact("v1", "seat_ventilation"),
                "reopened store lost a capability fact",
            )
        }

        assertEquals(2, store.remove("v1"))
        assertEquals(0, store.remove("v1"))
        assertEquals(1, store.records("v2").size)

        store.clear()
        assertTrue(store.records("v2").isEmpty())
    }

    // ---- agentic checkpoints ----

    @Test
    fun `in-memory agentic store conforms`() =
        agenticConformance(open = { InMemoryAgenticMemoryStore() }, reopen = null)

    @Test
    fun `durable agentic store conforms`() {
        val storage = InMemoryByteStorage()
        agenticConformance(
            open = { DurableAgenticMemoryStore(storage) },
            reopen = { DurableAgenticMemoryStore(storage) },
        )
    }

    /** See the conversation variant above for why the codec copies of this suite exist. */
    @Test
    fun `durable agentic store conforms with a payload codec in the path`() {
        val storage = InMemoryByteStorage()
        val coded = { EncryptingMemoryStorage(storage, TestPayloadCodec()) }
        agenticConformance(
            open = { DurableAgenticMemoryStore(coded()) },
            reopen = { DurableAgenticMemoryStore(coded()) },
        )
    }

    private fun agenticConformance(
        open: () -> AgenticMemoryStore,
        reopen: (() -> AgenticMemoryStore)?,
    ) {
        val store = open()
        assertNull(store.loadCheckpoint("thread-a"))

        store.saveCheckpoint(AgenticCheckpoint(schema, "thread-a", 1, mapOf("stage" to "one"), t0))
        // save is insert-or-OVERWRITE: a thread resumes from its LAST checkpoint, not a history.
        store.saveCheckpoint(AgenticCheckpoint(schema, "thread-a", 2, mapOf("stage" to "two"), t0))
        assertEquals(2, store.loadCheckpoint("thread-a")?.stepIndex)
        assertEquals("two", store.loadCheckpoint("thread-a")?.state?.get("stage"))

        store.saveCheckpoint(AgenticCheckpoint(schema, "thread-b", 1, emptyMap(), t0))

        reopen?.let {
            val fresh = it()
            assertEquals(store.loadCheckpoint("thread-a"), fresh.loadCheckpoint("thread-a"), "reopened store lost a checkpoint")
            assertEquals(store.loadCheckpoint("thread-b"), fresh.loadCheckpoint("thread-b"), "reopened store lost a second thread")
        }

        assertTrue(store.clearCheckpoint("thread-a"))
        assertFalse(store.clearCheckpoint("thread-a"))
        assertEquals(1, store.loadCheckpoint("thread-b")?.stepIndex)

        store.clearAll()
        assertNull(store.loadCheckpoint("thread-b"))
    }
}
