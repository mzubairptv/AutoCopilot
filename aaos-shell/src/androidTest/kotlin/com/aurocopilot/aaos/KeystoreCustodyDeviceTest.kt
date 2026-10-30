package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AndroidKeystoreKeySource
import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.MemoryPayloadDecryptionException
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.safety.AesGcmEncryptionProvider
import com.aurocopilot.safety.AtRestEncryptionException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 27 (ADR-040 D2/D3 closure): the Keystore custody proof, ON THE EMULATOR.
 *
 * ADR-040 D2 split at-rest custody from the cipher precisely so the binding could change later
 * without changing how bytes are protected; rung 27 lands that binding — the key material is
 * wrapped under a NON-EXPORTABLE AndroidKeyStore key and stored beside the payloads — and
 * ADR-040 D3 deferred its proof to this rung. This file discharges it: a full round-trip through
 * the real encryption path with the Keystore-wrapped key, and the tamper refusals, on a real
 * Android runtime with a real TEE-backed Keystore.
 *
 * What this proves and what it cannot:
 *  - PROVED: the wrapped blob is framed and carries no usable key material; the cipher seals
 *    and reopens payloads under the unwrapped key; a tampered BLOB and a tampered PAYLOAD each
 *    fail closed at construction (never degrade); erase removes the blob with the data.
 *  - NOT PROVED here, and stated rather than implied: non-exportability against a rooted
 *    device, and in-process key residency. AndroidKeyStore never returns key bytes — that is
 *    the platform's own contract, and no test of ours can strengthen it.
 *
 * Conventions follow the rung-22 harness: graph-level proofs on the mock rung (no CarService in
 * the assertions), real filesystem, honest comments at every "cannot prove" line.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreCustodyDeviceTest {

    private val clock = { Instant.parse("2026-09-22T00:00:00Z") }

    private val spokenText = "remember that the garage code changed to 4417"

    private fun newDirectory(): Path =
        Files.createTempDirectory(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(),
            "rung27-keystore-custody",
        )

    private fun turn(text: String) = ConversationRecord(
        schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
        turnId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        sessionId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
        speaker = ConversationSpeaker.USER,
        text = text,
        intentSummary = null,
        entities = emptyMap(),
        language = "EN",
        timestamp = clock(),
    )

    private fun graph(directory: Path): AuroCopilotGraph = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        clock = clock,
        memoryDirectory = directory,
        memoryPersistence = MemoryPersistenceSettings().apply {
            setAllowed(MemoryStoreId.CONVERSATION, true)
        },
        atRestKeySourceOverride = AndroidKeystoreKeySource(directory),
    )

    private fun conversationFile(directory: Path): Path =
        directory.listDirectoryEntries().single { it.name != AndroidKeystoreKeySource.WRAPPED_KEY_FILE_NAME }

    @Test(timeout = 180_000)
    fun `a full round-trip runs through the encryption path with the Keystore-wrapped key`() {
        val directory = newDirectory()
        graph(directory).conversationStore.append(turn(spokenText))

        // The custody blob is there, framed, and is NOT a usable key: no plaintext payload, and
        // nothing that could be mistaken for the 32-byte payload key FileKeySource writes.
        val blobPath = directory.resolve(AndroidKeystoreKeySource.WRAPPED_KEY_FILE_NAME)
        assertTrue("the Keystore custody rung must leave its wrapped blob beside the payloads", Files.exists(blobPath))
        val blob = blobPath.readBytes()
        assertTrue(
            "the wrapped blob is too small to be framing + nonce + ciphertext + tag (${blob.size} bytes)",
            blob.size > AndroidKeystoreKeySource.MAGIC.size + 12 + 16,
        )
        assertTrue(
            "the wrapped blob does not carry the custody framing header",
            blob.copyOfRange(0, AndroidKeystoreKeySource.MAGIC.size)
                .contentEquals(AndroidKeystoreKeySource.MAGIC),
        )
        assertFalse(
            "the wrapped blob must never carry payload content",
            blob.decodeToString().contains("garage"),
        )
        // The payloads themselves are sealed exactly as every other rung left them: the same
        // at-rest cipher, the same framing — ADR-040 D2's "nothing changes about how bytes are
        // protected" is the claim this asserts.
        val sealed = conversationFile(directory).readBytes()
        assertTrue(sealed.size > AesGcmEncryptionProvider.MAGIC.size)
        assertTrue(
            "the payload is not framed by the at-rest cipher",
            sealed.copyOfRange(0, AesGcmEncryptionProvider.MAGIC.size)
                .contentEquals(AesGcmEncryptionProvider.MAGIC),
        )
        assertFalse("plaintext reached the medium", sealed.decodeToString().contains("4417"))

        // A brand-new key source over the same directory — the app-restart shape — unwraps the
        // blob with the device's Keystore and reads the payload back. Same Keystore, new process.
        val restarted = graph(directory)
        assertEquals(
            "the Keystore custody rung broke durability",
            listOf(spokenText),
            restarted.conversationStore.recentTurns(10).map { it.text },
        )
    }

    @Test(timeout = 180_000)
    fun `a tampered wrapped blob fails closed and the recovery path restores a working bind`() {
        val directory = newDirectory()
        graph(directory).conversationStore.append(turn(spokenText))

        // Flip one byte INSIDE the wrapped region (past framing + nonce): the custody record no
        // longer authenticates. The correct response is a construction-time refusal — never a
        // fresh key over existing ciphertext, which would look like recovery while actually
        // destroying access to every payload in the directory.
        val blobPath = directory.resolve(AndroidKeystoreKeySource.WRAPPED_KEY_FILE_NAME)
        val tampered = blobPath.readBytes()
        val headerLen = AndroidKeystoreKeySource.MAGIC.size + 1 + 12
        tampered[headerLen + 4] = (tampered[headerLen + 4].toInt() xor 0x40).toByte()
        blobPath.writeBytes(tampered)

        val custodyFailure = runCatching { graph(directory) }.exceptionOrNull()
        assertTrue(
            "a tampered custody record must refuse at construction, got: $custodyFailure",
            custodyFailure is AtRestEncryptionException,
        )

        // Recovery is the shell's one recovery action (ADR-037 D10): erase and re-bind. The
        // tampered custody record is not "repaired" — a damaged custody record must never be
        // silently rebuilt over, because the driver's data is exactly what is at stake.
        AuroCopilotGraph.clearMemoryDirectory(directory)
        graph(directory).conversationStore.append(turn(spokenText))
        assertEquals(
            "a healthy custody bind must still round-trip after the tamper case",
            listOf(spokenText),
            graph(directory).conversationStore.recentTurns(10).map { it.text },
        )
    }

    @Test(timeout = 180_000)
    fun `a tampered payload fails closed while the custody is intact`() {
        val directory = newDirectory()
        graph(directory).conversationStore.append(turn(spokenText))

        // Flip a byte in the sealed payload body (past the cipher framing): the store's
        // fail-closed constructor must refuse to start over bytes it cannot authenticate —
        // the ADR-035 D5 rule, now measured with Keystore custody behind it.
        val payloadPath = conversationFile(directory)
        val tampered = payloadPath.readBytes()
        tampered[tampered.size - 3] = (tampered[tampered.size - 3].toInt() xor 0x20).toByte()
        payloadPath.writeBytes(tampered)

        val readFailure = runCatching { graph(directory) }.exceptionOrNull()
        assertTrue(
            "a tampered payload must refuse to start, got: $readFailure",
            readFailure is MemoryPayloadDecryptionException,
        )
    }

    @Test(timeout = 180_000)
    fun `the erase path removes the wrapped blob with the payloads`() {
        val directory = newDirectory()
        graph(directory).conversationStore.append(turn(spokenText))
        assertTrue(Files.exists(directory.resolve(AndroidKeystoreKeySource.WRAPPED_KEY_FILE_NAME)))

        assertEquals("erase must count every store it removes", 1, AuroCopilotGraph.clearMemoryDirectory(directory))
        assertTrue(
            "erase left something behind: ${directory.listDirectoryEntries().map { it.name }}",
            directory.listDirectoryEntries().isEmpty(),
        )

        // The next bind mints FRESH custody: the erased turn does not come back. The Keystore
        // KEY itself survives app erasure by design (it is not in the data directory); the
        // wrapped key material does not.
        assertTrue(graph(directory).conversationStore.recentTurns(10).isEmpty())
    }

    /**
     * ACR-D1 (ADR-118): the driving-data archive's key is wrapped by the AndroidKeyStore in the
     * archive's OWN custody directory. A sealed chunk is written and read back through it, the chunk
     * bytes carry no plaintext, and erase deletes chunks and wrapped key together.
     */
    @Test
    fun `the driving-data archive seals under its own Keystore-wrapped key and erase removes both`() {
        val directory = newDirectory().resolve("driving-data")
        var now = Instant.parse("2026-10-30T08:00:00Z")
        // Through the composition root, exactly as the shell binds it (its port type: SampleArchive).
        val archive = checkNotNull(
            AuroCopilotGraph(
                modelScript = DemoSlmScripts.standard(),
                clock = { now },
                drivingDataDirectory = directory,
                drivingDataKeySource = { custody -> AndroidKeystoreKeySource(custody) },
            ).drivingDataArchive,
        )
        archive.append(
            (0 until 90).map {
                now = now.plusSeconds(1)
                com.aurocopilot.domain.analytics.ArchivedSample("VEHICLE_SPEED", it / 3.0, "m/s", now, "PLATFORM")
            },
        )
        archive.flush()
        assertTrue("the wrapped key lives in the archive's custody", Files.exists(directory.resolve("custody").resolve(AndroidKeystoreKeySource.WRAPPED_KEY_FILE_NAME)))
        val chunk = Files.walk(directory).use { s -> s.filter { it.toString().endsWith(".chunk") }.collect(java.util.stream.Collectors.toList()) }.first()
        assertFalse("sealed, not plaintext", String(chunk.readBytes(), Charsets.ISO_8859_1).contains("VEHICLE_SPEED"))
        val read = archive.read(Instant.EPOCH, now.plusSeconds(1))
        assertTrue(read.problems.toString(), read.problems.isEmpty())
        assertTrue(read.samples.isNotEmpty())
        android.util.Log.i("AAOS_KEYSTORE", "DEVICE_PROOF|DRIVING_DATA|chunks=${archive.status().chunks}|samples=${read.samples.size}")

        assertTrue(archive.erase() > 0)
        assertFalse("chunks and the wrapped key are gone", Files.exists(directory))
    }
}
