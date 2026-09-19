package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.FileMemoryStorage
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceProvenance
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sprint 21 (ADR-037): the composed conversation WRITE path — the end-to-end shape the shell
 * actually runs (turn → recorder → store → consent gate → disk).
 *
 * This is the test that answers "does the app remember across a restart", and it is written to
 * answer it *precisely*:
 *
 *  - **Default (no grant): nothing persists.** Every §20 scope starts revoked, so a real turn
 *    still completes and still fills the session's conversation, and not one byte reaches disk.
 *  - **Granted: a real turn survives a full restart.** The whole composition root is rebuilt
 *    and only the directory carries over. Consent is granted again in the second graph because
 *    consent is deliberately NOT persisted (see [MemoryPersistenceSettings]).
 *  - **Exactly one pair per turn.** The recorder is reached through one wrapped entry point per
 *    channel, so this pins that a turn is not double-recorded — including the voice channel,
 *    which reaches the SAME recorder through its delegate (ADR-026).
 *  - **§20's view survives revocation.** Reads are not gated, so what is stored stays visible
 *    while recording is off — and stays deletable.
 */
class MemoryWritePathWiringTest {

    private val clock = { Instant.parse("2026-09-21T00:00:00Z") }

    private fun withTempDir(body: (Path) -> Unit) {
        val dir = createTempDirectory("aaos-write-path-test")
        try {
            body(dir)
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    /** Raw directory contents. Only for assertions that the filesystem was never TOUCHED. */
    private fun filesIn(dir: Path): List<String> =
        Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }

    /**
     * The logical stores that hold a payload, as the STORAGE sees them.
     *
     * Consent assertions use this rather than a directory listing. Sprint 24 (ADR-040) puts the
     * at-rest key file in the same directory, so "what is in the directory" stopped being the
     * same question as "which stores were written" — and a raw listing would now fail on a file
     * that is not a store, while a store-scoped listing keeps saying exactly what it means.
     */
    private fun storesOn(dir: Path): Set<MemoryStoreId> = FileMemoryStorage(dir).stores()

    private fun graph(dir: Path?, granted: Set<MemoryStoreId> = emptySet()) = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        clock = clock,
        memoryDirectory = dir,
        memoryPersistence = MemoryPersistenceSettings(granted.associateWith { true }),
    )

    private fun preference(value: Double) = PreferenceEntry(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        key = "preferred_hvac_temperature",
        value = Value.NumberValue(value),
        confidence = 0.9f,
        provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
        updatedAt = clock(),
    )

    @Test
    fun `the graph's own default grants no persistence scope`() {
        val g = AuroCopilotGraph(modelScript = emptyMap(), clock = clock)
        MemoryStoreId.entries.forEach { store ->
            assertFalse(g.memoryPersistence.allowsPersistence(store), "scope $store must default to revoked")
        }
    }

    @Test
    fun `with nothing granted a real turn completes and persists nothing at all`() {
        withTempDir { dir ->
            val g = graph(dir)
            val session = g.textTurns.openSession()

            g.textTurns.process(session, "set the temperature to 24")

            assertTrue(storesOn(dir).isEmpty(), "no scope was granted, so no store may reach disk")
            assertEquals(
                2,
                g.conversationStore.turnsForSession(session).size,
                "the session still records in memory — revocation stops persistence, not the conversation",
            )
        }
    }

    @Test
    fun `with the conversation scope granted a real turn survives a full restart`() {
        withTempDir { dir ->
            val first = graph(dir, granted = setOf(MemoryStoreId.CONVERSATION))
            val session = first.textTurns.openSession()
            first.textTurns.process(session, "set the temperature to 24")

            assertEquals(setOf(MemoryStoreId.CONVERSATION), storesOn(dir), "the consent gate let exactly this store through")

            // The app-restart shape: a brand-new composition root, only the directory carrying over.
            val restarted = graph(dir, granted = setOf(MemoryStoreId.CONVERSATION))
            val restored = restarted.conversationStore.recentTurns(10)

            assertEquals(2, restored.size, "one pair — the user's utterance and the reply")
            assertEquals(ConversationSpeaker.USER, restored.first().speaker)
            assertEquals("set the temperature to 24", restored.first().text)
            assertEquals(ConversationSpeaker.ASSISTANT, restored.last().speaker)
        }
    }

    @Test
    fun `one turn is recorded exactly once - the processor records its own turn only`() {
        withTempDir { dir ->
            val g = graph(dir, granted = setOf(MemoryStoreId.CONVERSATION))
            val session = g.textTurns.openSession()

            g.textTurns.process(session, "set the temperature to 24")

            assertEquals(2, g.conversationStore.turnsForSession(session).size, "2 records per turn, not 4")
        }
    }

    @Test
    fun `a spoken turn records once through the delegate, and a misheard turn records nothing`() {
        withTempDir { dir ->
            val g = graph(dir, granted = setOf(MemoryStoreId.CONVERSATION))
            val session = g.textTurns.openSession()

            // Past the ASR-confidence gate: the voice turn delegates to the SAME recorder.
            g.voiceTurns.process(session, "set the temperature to 24", 0.95f, Language.EN)
            assertEquals(2, g.conversationStore.turnsForSession(session).size, "voice must not double-record")

            // Below the gate: no turn opens at all, so no misheard utterance enters memory.
            g.voiceTurns.process(session, "unclear noise", 0.20f, Language.EN)
            assertEquals(
                2,
                g.conversationStore.turnsForSession(session).size,
                "a repeat-request turn must not record a misheard utterance as if the user said it",
            )
        }
    }

    @Test
    fun `stored history stays visible and deletable while the scope is revoked`() {
        withTempDir { dir ->
            graph(dir, granted = setOf(MemoryStoreId.CONVERSATION)).let { g ->
                g.textTurns.process(g.textTurns.openSession(), "set the temperature to 24")
            }

            // Restarted with every scope revoked: the app may not RECORD, but §20's view and
            // clear are the user's rights over data already stored.
            val revoked = graph(dir)
            assertEquals(2, revoked.conversationStore.recentTurns(10).size, "view is not gated by consent")

            revoked.conversationStore.clear()
            assertTrue(storesOn(dir).isEmpty(), "erasure is a delete, so a revoked scope cannot refuse it")
            assertEquals(
                0,
                graph(dir).conversationStore.recentTurns(10).size,
                "and the erasure is durable — a restart must not resurrect what the user cleared",
            )
        }
    }

    @Test
    fun `preference writes are gated by their own scope`() {
        withTempDir { dir ->
            val revoked = graph(dir)
            revoked.preferenceStore.put(preference(22.0))
            assertTrue(storesOn(dir).isEmpty(), "a revoked preference scope must not persist")
            assertEquals(1, revoked.preferenceStore.all().size, "but the entry is live in session")

            val granted = graph(dir, granted = setOf(MemoryStoreId.PREFERENCE))
            granted.preferenceStore.put(preference(23.0))
            assertEquals(setOf(MemoryStoreId.PREFERENCE), storesOn(dir))
            assertEquals(Value.NumberValue(23.0), graph(dir).preferenceStore.get("preferred_hvac_temperature")?.value)
        }
    }

    @Test
    fun `the in-memory default still touches no filesystem`() {
        withTempDir { dir ->
            val g = graph(dir = null)
            val session = g.textTurns.openSession()
            g.textTurns.process(session, "set the temperature to 24")
            g.preferenceStore.put(preference(22.0))

            assertTrue(
                Files.list(dir).use { it.toList() }.isEmpty(),
                "the default rung never receives the directory, so nothing can be written",
            )
        }
    }
}
