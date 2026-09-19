package com.aurocopilot.safety

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sprint 24 (ADR-040): the REAL Phase 0.5 §21 cipher — the thing the Sprint 8 audit recorded as
 * `OPEN — EXPERIMENT REQUIRED` and the Sprint 21 shell rendered as `[DENIED]`-adjacent plaintext.
 *
 * The assertions are chosen so that each one fails for a DIFFERENT reason, because "it encrypts"
 * is not a property that can fail in only one way:
 *
 *  - **Confidentiality** — the bytes on the medium are not the plaintext.
 *  - **Recoverability** — `decrypt(encrypt(x)) == x`, including for the empty payload, which is
 *    what a store writes when it persists an emptied (but not erased) snapshot.
 *  - **Freshness** — the same plaintext sealed twice is not the same bytes twice. A static nonce
 *    reuses the keystream, and the failure is silent and total, so it is asserted rather than
 *    assumed from "we called SecureRandom".
 *  - **Integrity** — a flipped byte anywhere in the payload fails, rather than decrypting to
 *    something adjacent. This is the property that keeps tampered history from being presented
 *    to a driver as their own.
 *  - **Refusal** — plaintext, a foreign framing, an unknown version and a short key all throw
 *    instead of degrading.
 */
class AesGcmEncryptionTest {

    private val plaintext = "preferred_hvac_temperature=22".encodeToByteArray()

    private fun keyDir(): Path = createTempDirectory("aaos-atrest-key")

    private fun provider(dir: Path = keyDir()): AesGcmEncryptionProvider =
        AesGcmEncryptionProvider(FileKeySource(dir.resolve("at_rest_key")))

    // ---- confidentiality / recoverability ----

    @Test
    fun `decrypt recovers exactly what encrypt produced`() {
        val provider = provider()

        val sealed = provider.encrypt(plaintext)

        assertContentEquals(plaintext, provider.decrypt(sealed))
    }

    @Test
    fun `the sealed payload is not the plaintext and carries the framing header`() {
        val provider = provider()

        val sealed = provider.encrypt(plaintext)

        assertFalse(sealed.contentEquals(plaintext))
        assertFalse(
            sealed.decodeToString().contains("preferred_hvac_temperature"),
            "the ciphertext still contains the plaintext term",
        )
        assertContentEquals(AesGcmEncryptionProvider.MAGIC, sealed.copyOfRange(0, 2))
        assertEquals(AesGcmEncryptionProvider.FORMAT_VERSION, sealed[2])
    }

    @Test
    fun `an empty payload round-trips - an emptied snapshot is a legitimate write`() {
        val provider = provider()

        val sealed = provider.encrypt(ByteArray(0))

        assertEquals(0, provider.decrypt(sealed).size)
        assertTrue(sealed.size > 0, "an empty plaintext must still be a framed, authenticated payload")
    }

    @Test
    fun `sealing the same payload twice produces different bytes`() {
        val provider = provider()

        val first = provider.encrypt(plaintext)
        val second = provider.encrypt(plaintext)

        assertFalse(
            first.contentEquals(second),
            "a repeated nonce would reuse the keystream; at-rest storage is where that is most observable",
        )
        assertContentEquals(plaintext, provider.decrypt(second))
    }

    // ---- integrity / refusal ----

    @Test
    fun `a tampered payload fails instead of decrypting to something adjacent`() {
        val provider = provider()
        val sealed = provider.encrypt(plaintext)
        // Flip a bit in the ciphertext body, past the header the reader trusts.
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 0x01).toByte()

        assertFailsWith<AtRestEncryptionException> { provider.decrypt(sealed) }
    }

    @Test
    fun `a payload framed by a different key fails`() {
        val sealed = provider().encrypt(plaintext)

        assertFailsWith<AtRestEncryptionException> { provider().decrypt(sealed) }
    }

    @Test
    fun `an unknown framing version is refused rather than guessed at`() {
        val provider = provider()
        val sealed = provider.encrypt(plaintext)
        sealed[2] = 99

        val failure = assertFailsWith<AtRestEncryptionException> { provider.decrypt(sealed) }
        assertTrue(failure.message!!.contains("version"), "expected a version complaint, got: ${failure.message}")
    }

    @Test
    fun `a plaintext payload is refused by name - the migration case must be legible`() {
        val provider = provider()
        // A snapshot written before the cipher existed. Long enough to reach the framing check
        // rather than the length check, so this test pins the message a driver would see.
        val legacy = "conversation_store\u0001{\"schemaVersion\":1,\"turns\":[]}".encodeToByteArray()

        val failure = assertFailsWith<AtRestEncryptionException> { provider.decrypt(legacy) }

        assertTrue(
            failure.message!!.contains("plaintext"),
            "the failure must distinguish 'not ciphertext' from 'tampered', got: ${failure.message}",
        )
    }

    @Test
    fun `a truncated payload is refused`() {
        val provider = provider()
        val sealed = provider.encrypt(plaintext)

        assertFailsWith<AtRestEncryptionException> { provider.decrypt(sealed.copyOfRange(0, 8)) }
    }

    @Test
    fun `a short key is refused - a degraded key is a fail-open, not a warning`() {
        val short = object : AtRestKeySource {
            override fun key(): ByteArray = ByteArray(16) { 0x11 }
        }

        assertFailsWith<IllegalArgumentException> { AesGcmEncryptionProvider(short) }
    }

    @Test
    fun `the key source hands out copies, so a caller cannot corrupt the key`() {
        val source = FileKeySource(keyDir().resolve("at_rest_key"))

        val first = source.key()
        first.fill(0)

        assertFalse(source.key().all { it == 0.toByte() }, "the source's key was mutated through a returned array")
    }

    // ---- key custody ----

    @Test
    fun `a generated key is 32 bytes and survives being reopened`() {
        val path = keyDir().resolve("at_rest_key")
        val first = FileKeySource(path)

        assertEquals(FileKeySource.KEY_LENGTH_BYTES, first.key().size)
        assertTrue(Files.exists(path), "the key source must persist a key, not mint an ephemeral one")
        assertContentEquals(first.key(), FileKeySource(path).key(), "a reopened key source lost the key")

        // The consequence that matters: a payload sealed before a restart is readable after it.
        val sealed = AesGcmEncryptionProvider(first).encrypt(plaintext)
        assertContentEquals(plaintext, AesGcmEncryptionProvider(FileKeySource(path)).decrypt(sealed))
    }

    @Test
    fun `a malformed key file stops construction rather than degrading`() {
        val path = keyDir().resolve("at_rest_key")
        Files.write(path, ByteArray(4) { 0x01 })

        val failure = assertFailsWith<AtRestEncryptionException> { FileKeySource(path) }

        assertTrue(failure.message!!.contains("4 bytes"), "expected a length complaint, got: ${failure.message}")
    }

    @Test
    fun `permission enforcement is reported, not assumed`() {
        val path = keyDir().resolve("at_rest_key")
        val source = FileKeySource(path)

        if (source.permissionsEnforced) {
            // POSIX host: the mode must really be owner-only, not merely attempted.
            assertEquals(
                setOf("OWNER_READ", "OWNER_WRITE"),
                Files.getPosixFilePermissions(path).map { it.name }.toSet(),
            )
        } else {
            // Unenforced is legitimate ONLY where the filesystem has no POSIX view (Windows).
            // A silent "false" on a host that could have enforced it would be the fail-open
            // shape this project bans, so the excuse is checked rather than accepted.
            assertFalse(
                Files.getFileStore(path).supportsFileAttributeView("posix"),
                "permissions were reported as unenforced on a filesystem that supports them",
            )
        }
    }
}
