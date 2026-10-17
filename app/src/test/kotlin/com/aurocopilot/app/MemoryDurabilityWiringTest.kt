package com.aurocopilot.app

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.DurableConversationMemoryStore
import com.aurocopilot.memory.DurablePreferenceMemoryStore
import com.aurocopilot.memory.FileMemoryStorage
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceProvenance
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Sprint 20 (ADR-035): the additive DURABLE-memory rung wiring, at the composed rung —
 * the memory counterpart of [SlmOverrideWiringTest], and deliberately shaped the same way.
 *
 *  - DEFAULT: `memoryDirectory` is null, so the graph binds the `InMemory*` stores. Every
 *    deterministic rung (the §28 demo, the CI gate) is byte-for-byte unchanged, and no
 *    filesystem is touched — which also keeps the demo free of cross-test state.
 *  - OPT-IN: a non-null `memoryDirectory` binds the `Durable*` variants at the SAME ports
 *    over a `FileMemoryStorage` rooted there. Nothing downstream changes: the ports are
 *    identical and the semantics are pinned by the shared conformance suite in `:memory`.
 *  - OPT-IN TWICE (Sprint 21, ADR-037): the durable engine sits behind the §20 consent gate,
 *    whose default is fail-closed, so a durable write needs a granted scope as well as a
 *    directory. These tests grant the scope they exercise; the consent policy itself is
 *    pinned in `MemoryPersistenceGateTest` and [MemoryWritePathWiringTest].
 *
 * ## What this test does NOT claim
 *
 * That a user's conversation persists with no further action. Durability here is still an
 * opt-in binding at the STORAGE rung, and every test in this file drives the stores DIRECTLY
 * rather than through a turn. Sprint 21 (ADR-037) supplied the missing half — the conversation
 * write path plus the Phase 0.5 §20 persistence control — and its end-to-end shape is pinned in
 * [MemoryWritePathWiringTest], which is the file to read for "does the app remember". ADR-035
 * describes the state this file was written against, when no write path existed yet and
 * preference writes were reserved for the memory-consent UI (Phase 0.4 §13).
 */
class MemoryDurabilityWiringTest {

    private val clock = { Instant.parse("2026-09-17T00:00:00Z") }

    private fun preference(value: Double) = PreferenceEntry(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        key = "preferred_hvac_temperature",
        value = Value.NumberValue(value),
        confidence = 0.9f,
        provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
        updatedAt = clock(),
    )

    /**
     * Sprint 21 (ADR-037): a durable graph must now also GRANT the scope it writes, because
     * persistence is gated by the Phase 0.5 §20 control and every scope defaults to revoked.
     * This file tests the STORAGE rung, so it grants the scope under test explicitly — the
     * end-to-end write path is covered by [MemoryWritePathWiringTest].
     */
    private fun graph(dir: Path?, granted: Set<MemoryStoreId> = emptySet()) = AuroCopilotGraph(
        modelScript = emptyMap(),
        clock = clock,
        memoryDirectory = dir,
        memoryPersistence = MemoryPersistenceSettings(granted.associateWith { true }),
    )

    private fun withTempDir(body: (Path) -> Unit) {
        val dir = createTempDirectory("aaos-graph-memory-test")
        try {
            body(dir)
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    /**
     * Grants exactly the scopes a test exercises. Sprint 21 (ADR-037) put the §20 consent gate in
     * front of the durable engine and made its default fail-closed, so a durable write now needs
     * BOTH a directory and a granted scope — this file tests the durability rung, so it grants
     * what it writes rather than re-testing the consent policy (that lives in
     * [MemoryWritePathWiringTest] and `MemoryPersistenceGateTest`).
     */
    private fun granted(vararg stores: MemoryStoreId) =
        MemoryPersistenceSettings(stores.associateWith { true })

    @Test
    fun `default graph binds the in-memory stores - the deterministic rung is unchanged`() {
        val graph = graph(dir = null)
        assertIs<InMemoryPreferenceMemoryStore>(graph.preferenceStore)
    }

    @Test
    fun `a memory directory binds the durable stores at the same ports`() {
        withTempDir { dir ->
            val graph = graph(dir)
            assertIs<DurablePreferenceMemoryStore>(graph.preferenceStore)
            // ADR-089: the durable store sits behind one lock (two writers, two threads).
            assertIs<DurableConversationMemoryStore>(assertIs<com.aurocopilot.app.memory.SynchronizedConversationStore>(graph.conversationStore).delegate)
        }
    }

    @Test
    fun `a preference written through the graph survives a graph restart`() {
        withTempDir { dir ->
            AuroCopilotGraph(
                modelScript = emptyMap(),
                clock = clock,
                memoryDirectory = dir,
                memoryPersistence = granted(MemoryStoreId.PREFERENCE),
            ).preferenceStore.put(preference(22.0))

            // A brand-new graph — the whole composition root is rebuilt, only the directory
            // carries over. This is the app-restart shape.
            val restarted = AuroCopilotGraph(
                modelScript = emptyMap(),
                clock = clock,
                memoryDirectory = dir,
                memoryPersistence = granted(MemoryStoreId.PREFERENCE),
            )
            assertEquals(Value.NumberValue(22.0), restarted.preferenceStore.get("preferred_hvac_temperature")?.value)
        }
    }

    @Test
    fun `conversation turns written through the graph survive a graph restart`() {
        withTempDir { dir ->
            val session = UUID.fromString("22222222-2222-2222-2222-222222222222")
            AuroCopilotGraph(
                modelScript = emptyMap(),
                clock = clock,
                memoryDirectory = dir,
                memoryPersistence = granted(MemoryStoreId.CONVERSATION),
            ).conversationStore.append(
                ConversationRecord(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    turnId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
                    sessionId = session,
                    speaker = ConversationSpeaker.USER,
                    text = "turn on the ac",
                    intentSummary = null,
                    entities = emptyMap(),
                    language = "EN",
                    timestamp = clock(),
                )
            )

            val restarted = AuroCopilotGraph(
                modelScript = emptyMap(),
                clock = clock,
                memoryDirectory = dir,
                memoryPersistence = granted(MemoryStoreId.CONVERSATION),
            )
            assertEquals(listOf("turn on the ac"), restarted.conversationStore.turnsForSession(session).map { it.text })
        }
    }

    @Test
    fun `the durable rung actually writes files - the persistence is on disk, not in a field`() {
        withTempDir { dir ->
            val graph = AuroCopilotGraph(
                modelScript = emptyMap(),
                clock = clock,
                memoryDirectory = dir,
                memoryPersistence = granted(MemoryStoreId.PREFERENCE),
            )
            graph.preferenceStore.put(preference(23.0))

            // Asserted through the STORAGE rather than a directory listing: Sprint 24
            // (ADR-040) keeps the at-rest key file in this directory, and it is not a store.
            // Reading it back through FileMemoryStorage is also the stronger claim — the bytes
            // are recoverable from disk, not merely present on it.
            assertEquals(setOf(MemoryStoreId.PREFERENCE), FileMemoryStorage(dir).stores())
        }
    }

    @Test
    fun `the in-memory default writes nothing to disk`() {
        withTempDir { dir ->
            val graph = graph(dir = null)
            graph.preferenceStore.put(preference(23.0))

            // The directory the caller offered is untouched because the default binding
            // never received it.
            assertTrue(Files.list(dir).use { it.toList() }.isEmpty())
        }
    }
}
