package com.aurocopilot.app

import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.MemoryPayloadDecryptionException
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.safety.FileKeySource
import com.aurocopilot.safety.FileKeySource.Companion.KEY_LENGTH_BYTES
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * Rung 27 (ADR-040 D2/D3 closure): the composition root now has a custody seam. These tests pin
 * the PLUMBING on the JVM — what the override replaces, that the default key never appears when
 * a custody source is injected, and that restart under the wrong custody fails closed — because
 * the Keystore mechanics themselves are device-only ([com.aurocopilot.app.engine.AndroidKeystoreKeySource]
 * compiles against the mediaStubs and its proof is KeystoreCustodyDeviceTest in `:aaos-shell`).
 *
 * Deliberately NOT tested here: anything about the Keystore (non-exportability, TEE wrapping,
 * device rebind behavior). A JVM test cannot reach them, and a stub-driven facsimile would be
 * exactly the fake device proof rung 27 exists to stop. The seam is proven here; the custody is
 * proven on the emulator.
 */
class MemoryKeyCustodyWiringTest {

    private val session = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

    /** Distinctive enough that a substring search over the raw file is a real assertion. */
    private val spokenText = "remember that the garage code changed to 4417"

    /** A deterministic stand-in for real custody: 32 raw bytes, as the port contract requires. */
    private class FixedKeySource(seed: Byte) : com.aurocopilot.safety.AtRestKeySource {
        private val bytes = ByteArray(KEY_LENGTH_BYTES) { seed }
        override fun key(): ByteArray = bytes.copyOf()
    }

    private fun turn(text: String) = ConversationRecord(
        schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
        turnId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        sessionId = session,
        speaker = ConversationSpeaker.USER,
        text = text,
        intentSummary = null,
        entities = emptyMap(),
        language = "EN",
        timestamp = Instant.parse("2026-09-22T00:00:00Z"),
    )

    private fun graph(directory: java.nio.file.Path, custodySeed: Byte): AuroCopilotGraph =
        AuroCopilotGraph(
            modelScript = emptyMap(),
            clock = { Instant.parse("2026-09-22T00:00:00Z") },
            memoryDirectory = directory,
            memoryPersistence = MemoryPersistenceSettings(mapOf(MemoryStoreId.CONVERSATION to true)),
            atRestKeySourceOverride = FixedKeySource(custodySeed),
        )

    private fun allBytes(directory: java.nio.file.Path): Map<String, ByteArray> =
        directory.listDirectoryEntries().associate { it.name to it.readBytes() }

    @Test
    fun `the composition root seals with the injected custody and never mints the default key`() {
        val directory = Files.createTempDirectory("rung27-custody-bind")
        graph(directory, custodySeed = 0x2A).conversationStore.append(turn(spokenText))

        val onDisk = allBytes(directory)
        // The payload is sealed: framed, opaque, and never carrying the spoken plaintext.
        val conversation = onDisk.filterKeys { it != PLAIN_KEY_FILE_NAME }
        assertEquals(1, conversation.size, "exactly the conversation payload should be on disk")
        val sealed = conversation.values.single()
        assertFalse(sealed.decodeToString().contains("4417"), "plaintext must never reach the medium")
        assertFalse(sealed.contentEquals(spokenText.encodeToByteArray()))
        // The beside-the-data default key file must NOT exist: the override replaced it, and a
        // file that exists would mean two custody paths ran for one directory.
        assertFalse(
            onDisk.containsKey(PLAIN_KEY_FILE_NAME),
            "an injected custody source must not leave the default beside-the-data key behind",
        )
    }

    @Test
    fun `restart under the same injected custody reads the sealed payload back`() {
        val directory = Files.createTempDirectory("rung27-custody-restart")
        val first = graph(directory, custodySeed = 0x2A)
        first.conversationStore.append(turn(spokenText))

        val second = graph(directory, custodySeed = 0x2A)
        assertEquals(
            listOf(spokenText),
            second.conversationStore.recentTurns(10).map { it.text },
            "the same custody must reopen what it sealed",
        )
    }

    @Test
    fun `restart under different custody fails closed instead of garbling the payload`() {
        val directory = Files.createTempDirectory("rung27-custody-mismatch")
        graph(directory, custodySeed = 0x2A).conversationStore.append(turn(spokenText))

        // Wrong custody is a construction-time refusal, not a degraded read: the bytes on the
        // medium are intact and untouched, and the problem surfaces while they still are.
        val before = allBytes(directory).values.single().copyOf()
        assertFailsWith<MemoryPayloadDecryptionException> { graph(directory, custodySeed = 0x11) }
        assertEquals(
            before.toList(),
            allBytes(directory).values.single().toList(),
            "a failed custody match must not modify the sealed bytes",
        )
    }

    @Test
    fun `without the override the beside-the-data FileKeySource custody is unchanged`() {
        val directory = Files.createTempDirectory("rung27-custody-default")
        AuroCopilotGraph(
            modelScript = emptyMap(),
            clock = { Instant.parse("2026-09-22T00:00:00Z") },
            memoryDirectory = directory,
            memoryPersistence = MemoryPersistenceSettings(mapOf(MemoryStoreId.CONVERSATION to true)),
        ).conversationStore.append(turn(spokenText))

        // The default path still mints exactly the plain key file — the override must not have
        // disturbed the deterministic rungs' custody shape.
        val onDisk = allBytes(directory)
        assertContains(onDisk.keys, PLAIN_KEY_FILE_NAME)
        assertEquals(KEY_LENGTH_BYTES, onDisk.getValue(PLAIN_KEY_FILE_NAME).size)
        assertEquals(
            FileKeySource(directory.resolve(PLAIN_KEY_FILE_NAME)).key().toList(),
            onDisk.getValue(PLAIN_KEY_FILE_NAME).toList(),
        )
    }

    private companion object {
        /**
         * Duplicated from the composition root's private constant on purpose (the plaintext
         * test's convention): if the file name ever changes, THIS literal fails the test —
         * a shared constant could drift silently with the code it pins.
         */
        const val PLAIN_KEY_FILE_NAME = "at_rest_key"
    }
}
