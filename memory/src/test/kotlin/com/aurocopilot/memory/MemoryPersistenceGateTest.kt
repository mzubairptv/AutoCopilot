package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sprint 21 (ADR-037): the Phase 0.5 §20 persistence control and the storage gate that
 * enforces it.
 *
 * The properties pinned here, and why each one is worth a test:
 *
 *  - **Fail-closed default.** Every scope is revoked until granted, so an unwired composition
 *    root cannot persist by accident ("missing authorization → DENY").
 *  - **Revoked means "no write reaches the engine".** Asserted at the byte seam, because the
 *    gate is the only thing standing between a store and disk.
 *  - **Revoked does NOT mean "no session".** The store's working set still fills, so the
 *    conversation continues; only the durable mirror is withheld.
 *  - **A mid-session grant cannot lose history.** The regression this test exists for: if the
 *    gate withheld READS, a store constructed while revoked would start empty and its first
 *    consented write would publish a snapshot missing everything already on disk. Reads are
 *    ungated precisely so that cannot happen — and the test fails if anyone "hardens" the gate
 *    by gating them.
 *  - **Scopes are independent (§20).** Granting one store must not persist another.
 */
class MemoryPersistenceGateTest {

    private val clock = { Instant.parse("2026-09-21T00:00:00Z") }

    private fun record(sessionId: UUID, text: String, speaker: ConversationSpeaker = ConversationSpeaker.USER) =
        ConversationRecord(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = UUID.randomUUID(),
            sessionId = sessionId,
            speaker = speaker,
            text = text,
            intentSummary = null,
            entities = emptyMap(),
            language = "EN",
            timestamp = clock(),
        )

    private fun preference(value: Double) = PreferenceEntry(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        key = "preferred_hvac_temperature",
        value = com.aurocopilot.domain.Value.NumberValue(value),
        confidence = 0.9f,
        provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
        updatedAt = clock(),
    )

    private fun withTempDir(body: (Path) -> Unit) {
        val dir = createTempDirectory("aaos-consent-gate-test")
        try {
            body(dir)
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private fun filesIn(dir: Path): List<String> =
        Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }

    // ---- the control itself -------------------------------------------------------------

    @Test
    fun `every logical store starts revoked - the default is fail-closed`() {
        val settings = MemoryPersistenceSettings()
        MemoryStoreId.entries.forEach { store ->
            assertFalse(settings.allowsPersistence(store), "scope $store must start revoked")
        }
        assertEquals(MemoryStoreId.entries.size, settings.snapshot().size, "every §19 store is explicit")
        assertTrue(settings.snapshot().values.none { it }, "no scope may be granted implicitly")
    }

    @Test
    fun `a grant is per scope and does not leak to the others`() {
        val settings = MemoryPersistenceSettings()
        settings.setAllowed(MemoryStoreId.CONVERSATION, true)
        assertTrue(settings.allowsPersistence(MemoryStoreId.CONVERSATION))
        assertFalse(settings.allowsPersistence(MemoryStoreId.PREFERENCE))
        assertFalse(settings.allowsPersistence(MemoryStoreId.VEHICLE_MEMORY))
        assertFalse(settings.allowsPersistence(MemoryStoreId.AGENTIC_CHECKPOINT))
    }

    @Test
    fun `revokeAll takes every scope back`() {
        val settings = MemoryPersistenceSettings(
            mapOf(MemoryStoreId.CONVERSATION to true, MemoryStoreId.PREFERENCE to true),
        )
        settings.revokeAll()
        MemoryStoreId.entries.forEach { assertFalse(settings.allowsPersistence(it)) }
    }

    @Test
    fun `the deny-all control refuses every store`() {
        MemoryStoreId.entries.forEach { assertFalse(MemoryPersistenceControl.DENY_ALL.allowsPersistence(it)) }
    }

    // ---- the gate over the byte seam ----------------------------------------------------

    @Test
    fun `a write to a revoked store never reaches the engine`() {
        val engine = InMemoryByteStorage()
        val gate = ConsentGatedMemoryStorage(engine, MemoryPersistenceSettings())

        gate.write(MemoryStoreId.CONVERSATION, "payload".toByteArray())

        assertTrue(engine.stores().isEmpty(), "nothing may be written while the scope is revoked")
        assertEquals(0, engine.writeCount)
        assertEquals(1, gate.refusedWrites, "the refusal is observable, not silent")
    }

    @Test
    fun `a granted write reaches the engine`() {
        val engine = InMemoryByteStorage()
        val settings = MemoryPersistenceSettings(mapOf(MemoryStoreId.CONVERSATION to true))
        val gate = ConsentGatedMemoryStorage(engine, settings)

        gate.write(MemoryStoreId.CONVERSATION, "payload".toByteArray())

        assertEquals(setOf(MemoryStoreId.CONVERSATION), engine.stores())
        assertEquals(0, gate.refusedWrites)
    }

    @Test
    fun `reads and deletion pass through a revoked scope - §20 view and clear stay available`() {
        val engine = InMemoryByteStorage()
        val settings = MemoryPersistenceSettings(mapOf(MemoryStoreId.CONVERSATION to true))
        val gate = ConsentGatedMemoryStorage(engine, settings)
        gate.write(MemoryStoreId.CONVERSATION, "stored".toByteArray())

        // The user revokes the scope AFTER data exists.
        settings.setAllowed(MemoryStoreId.CONVERSATION, false)

        assertNotNull(gate.read(MemoryStoreId.CONVERSATION), "view must not be blocked by consent")
        gate.delete(MemoryStoreId.CONVERSATION)
        assertTrue(engine.stores().isEmpty(), "deletion must never be gated by consent")
    }

    // ---- the durable store behind the gate ----------------------------------------------

    @Test
    fun `a revoked conversation scope keeps the session but writes no file`() {
        withTempDir { dir ->
            val settings = MemoryPersistenceSettings()
            val store = DurableConversationMemoryStore(
                ConsentGatedMemoryStorage(FileMemoryStorage(dir), settings),
            )
            val session = UUID.randomUUID()

            store.append(record(session, "turn on the ac"))

            assertEquals(1, store.turnsForSession(session).size, "the session continues while revoked")
            assertTrue(filesIn(dir).isEmpty(), "and nothing at all was persisted")
        }
    }

    @Test
    fun `granting a scope mid-session cannot drop the history already on disk`() {
        withTempDir { dir ->
            val session = UUID.randomUUID()

            // Phase 1 — consented: one turn reaches disk.
            val consented = MemoryPersistenceSettings(mapOf(MemoryStoreId.CONVERSATION to true))
            DurableConversationMemoryStore(
                ConsentGatedMemoryStorage(FileMemoryStorage(dir), consented),
            ).append(record(session, "set the temperature to 24"))
            assertEquals(listOf("conversation_store"), filesIn(dir))

            // Phase 2 — revoked at construction, then granted mid-session. This is the shape
            // that loses data if the gate withholds READS: the store would start empty and
            // its first consented write would publish a snapshot without phase 1's turn.
            val revoked = MemoryPersistenceSettings()
            val store = DurableConversationMemoryStore(
                ConsentGatedMemoryStorage(FileMemoryStorage(dir), revoked),
            )
            assertEquals(
                1,
                store.turnsForSession(session).size,
                "a revoked scope must still LOAD what is stored — view is not persistence",
            )
            revoked.setAllowed(MemoryStoreId.CONVERSATION, true)
            store.append(record(session, "make it 24"))

            // Phase 3 — a fresh consented store over the same directory: BOTH turns present.
            val restarted = DurableConversationMemoryStore(
                ConsentGatedMemoryStorage(
                    FileMemoryStorage(dir),
                    MemoryPersistenceSettings(mapOf(MemoryStoreId.CONVERSATION to true)),
                ),
            )
            assertEquals(
                listOf("set the temperature to 24", "make it 24"),
                restarted.turnsForSession(session).map { it.text },
            )
        }
    }

    @Test
    fun `scopes are independent - granting preference does not persist conversation`() {
        withTempDir { dir ->
            val settings = MemoryPersistenceSettings(mapOf(MemoryStoreId.PREFERENCE to true))
            val gate = ConsentGatedMemoryStorage(FileMemoryStorage(dir), settings)

            val conversation = DurableConversationMemoryStore(gate)
            val preferences = DurablePreferenceMemoryStore(gate)
            val session = UUID.randomUUID()

            conversation.append(record(session, "turn on the ac"))
            preferences.put(preference(22.0))

            assertEquals(
                listOf("preference_store"),
                filesIn(dir),
                "only the granted scope may reach disk (§20 independent controls)",
            )
            // The un-granted store still serves the session — it just never reached disk.
            assertEquals(1, conversation.turnsForSession(session).size)
        }
    }

    @Test
    fun `clearing a revoked store still erases what is on disk`() {
        withTempDir { dir ->
            val session = UUID.randomUUID()

            // Consented: one turn reaches disk.
            val consented = MemoryPersistenceSettings(mapOf(MemoryStoreId.CONVERSATION to true))
            DurableConversationMemoryStore(ConsentGatedMemoryStorage(FileMemoryStorage(dir), consented))
                .append(record(session, "forget me"))
            assertEquals(listOf("conversation_store"), filesIn(dir))

            // Revoked, then cleared. clear() is a DELETE rather than a write (ADR-037), so the
            // gate cannot refuse it. The regression this pins: when clear() persisted an empty
            // snapshot it went through the gated WRITE path, a revoked scope refused it, the
            // bytes survived — and the next restart resurrected the "deleted" history.
            val revoked = MemoryPersistenceSettings()
            DurableConversationMemoryStore(ConsentGatedMemoryStorage(FileMemoryStorage(dir), revoked))
                .clear()

            assertTrue(filesIn(dir).isEmpty(), "erasure must never be gated by consent")
            assertEquals(
                0,
                DurableConversationMemoryStore(ConsentGatedMemoryStorage(FileMemoryStorage(dir), revoked))
                    .recentTurns(10).size,
                "and the erasure is durable — a restart must not bring the history back",
            )
        }
    }
}
