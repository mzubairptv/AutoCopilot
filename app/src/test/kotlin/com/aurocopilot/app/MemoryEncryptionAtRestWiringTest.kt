package com.aurocopilot.app

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.FileMemoryStorage
import com.aurocopilot.memory.MemoryPayloadDecryptionException
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemorySnapshotFormatException
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceProvenance
import com.aurocopilot.safety.AesGcmEncryptionProvider
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sprint 24 (ADR-040): the additive at-rest-encryption rung at the COMPOSED rung — the memory
 * counterpart of [SlmOverrideWiringTest] and [MemoryDurabilityWiringTest], shaped the same way.
 *
 *  - `memoryDirectory` null: no medium exists, so there is nothing to seal and nothing changes.
 *  - `memoryDirectory` non-null: the medium is sealed. **There is deliberately no third case** —
 *    no `encrypt = false` — because Phase 0.5 §21's requirement is not a preference, and a flag
 *    would make fail-open a configuration mistake rather than a build failure.
 *
 * ## What only this file can prove
 *
 * `:safety` proves the cipher, `:memory` proves the decoration. Neither can prove the thing the
 * rung actually asked for: that **the bytes the app leaves on disk are not the driver's words**.
 * That claim spans the composition root, the file engine and the cipher, so it is asserted here,
 * against a real directory, by reading the file the app wrote.
 */
class MemoryEncryptionAtRestWiringTest {

    private val clock = { Instant.parse("2026-09-19T00:00:00Z") }
    private val session = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

    /** Distinctive enough that a substring search over the raw file is a real assertion. */
    private val spokenText = "remember that I prefer the cabin at twenty-two degrees"

    private fun graph(dir: Path?) = graphGranting(dir, setOf(MemoryStoreId.CONVERSATION))

    private fun graphGranting(dir: Path?, granted: Set<MemoryStoreId>) = AuroCopilotGraph(
        modelScript = emptyMap(),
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

    private fun turn(text: String) = ConversationRecord(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        turnId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        sessionId = session,
        speaker = ConversationSpeaker.USER,
        text = text,
        intentSummary = null,
        entities = emptyMap(),
        language = "EN",
        timestamp = clock(),
    )

    private fun filesIn(dir: Path): Set<String> =
        Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.toList() }.toSet()

    @Test
    fun `the bytes the app leaves on disk are not the driver's words`() {
        val dir = createTempDirectory("aaos-encrypted-memory")

        graph(dir).conversationStore.append(turn(spokenText))

        val onDisk = FileMemoryStorage(dir).read(MemoryStoreId.CONVERSATION)!!
        assertFalse(
            onDisk.decodeToString().contains(spokenText),
            "the conversation was written to disk as plaintext",
        )
        assertFalse(
            onDisk.decodeToString().contains("remember"),
            "a fragment of the turn survived into the stored bytes",
        )
        // Positive half of the same claim: what IS there is this platform's framed ciphertext,
        // so the test cannot pass by the file merely being absent or unreadable.
        assertContentEquals(
            AesGcmEncryptionProvider.MAGIC,
            onDisk.copyOfRange(0, 2),
            "the stored payload is not framed by the at-rest cipher",
        )
    }

    @Test
    fun `a restarted app reads its own sealed memory back`() {
        val dir = createTempDirectory("aaos-encrypted-restart")
        graph(dir).conversationStore.append(turn(spokenText))

        val restarted = graph(dir)

        assertEquals(
            listOf(spokenText),
            restarted.conversationStore.recentTurns(10).map { it.text },
            "sealing broke durability: the restarted store could not recover the turn",
        )
    }

    @Test
    fun `the key lives with the data, so one erase removes both`() {
        val dir = createTempDirectory("aaos-encrypted-erase")
        graph(dir).conversationStore.append(turn(spokenText))

        assertEquals(
            setOf(MemoryStoreId.CONVERSATION.logicalName, "at_rest_key"),
            filesIn(dir),
            "the durable directory should hold the sealed payload and its key, and nothing else",
        )

        assertEquals(1, AuroCopilotGraph.clearMemoryDirectory(dir))

        assertTrue(filesIn(dir).isEmpty(), "erase left something behind: ${filesIn(dir)}")
        // The observable consequence, rather than the file listing: a fresh app over the erased
        // directory starts clean and mints a NEW key rather than reopening the old one.
        assertTrue(graph(dir).conversationStore.recentTurns(10).isEmpty())
    }

    @Test
    fun `a plaintext snapshot from before encryption fails closed, and the erase path recovers`() {
        val dir = createTempDirectory("aaos-encrypted-legacy")
        // Exactly what the previous build wrote: an unsealed conversation snapshot.
        FileMemoryStorage(dir).write(
            MemoryStoreId.CONVERSATION,
            "conversation_store\u0001{\"schemaVersion\":1,\"turns\":[\"$spokenText\"]}".encodeToByteArray(),
        )

        // Fail closed, not read through. The store refuses to start over a payload it cannot
        // authenticate, which is ADR-035 D5's rule holding through the new decorator.
        assertFailsWith<MemoryPayloadDecryptionException> { graph(dir) }

        // The recovery the shell already offers (ADR-037 D10) is the migration path ADR-040
        // chose instead of a silent read-through: explicit, destructive, and the driver's call.
        AuroCopilotGraph.clearMemoryDirectory(dir)

        assertTrue(graph(dir).conversationStore.recentTurns(10).isEmpty())
    }

    @Test
    fun `a sealed payload swapped between two stores is refused - GCM binds the bytes, the header binds the place`() {
        val dir = createTempDirectory("aaos-encrypted-swap")
        graphGranting(dir, setOf(MemoryStoreId.CONVERSATION, MemoryStoreId.PREFERENCE)).let { g ->
            g.conversationStore.append(turn(spokenText))
            g.preferenceStore.put(preference(22.0))
        }

        // Both payloads are sealed under ONE key, so each is perfectly valid CIPHERTEXT for the
        // other: GCM authenticates that bytes came from this key, not which store they belong to.
        // The location binding is the snapshot header's job (MemorySnapshotCodec), which is why
        // the store id is deliberately NOT used as AEAD associated data (ADR-040) — the layering
        // already covers it, and this test is the proof rather than an assurance that it does.
        Files.write(
            dir.resolve(MemoryStoreId.CONVERSATION.logicalName),
            Files.readAllBytes(dir.resolve(MemoryStoreId.PREFERENCE.logicalName)),
        )

        val failure = assertFailsWith<MemorySnapshotFormatException> { graph(dir) }
        assertTrue(
            failure.message!!.contains("belongs to logical store"),
            "the swap must be caught by the store binding, got: ${failure.message}",
        )
    }

    @Test
    fun `no durable directory means no cipher and no filesystem`() {
        val graph = graph(null)

        graph.conversationStore.append(turn(spokenText))

        assertEquals(listOf(spokenText), graph.conversationStore.recentTurns(10).map { it.text })
    }
}
