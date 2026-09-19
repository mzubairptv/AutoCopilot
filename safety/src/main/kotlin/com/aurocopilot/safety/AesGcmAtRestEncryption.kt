package com.aurocopilot.safety

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Where an at-rest key comes from (Phase 0.5 §21 "key management" — one half of the §28
 * `OPEN — EXPERIMENT REQUIRED` item that this file closes).
 *
 * Kept separate from [AtRestEncryptionProvider] because cipher choice and key custody are
 * independent decisions: the cipher is settled here and is not expected to change, whereas
 * custody has a pure-JVM answer today ([FileKeySource]) and a hardware-backed answer that
 * belongs on a device (Android Keystore — **DEFERRED, ADR-040**). Splitting them means
 * swapping custody later touches nothing about how bytes are protected.
 *
 * Implementations MUST NOT return a degraded key. A short, empty or default key is a
 * fail-open in the same class as returning plaintext, so it is a thrown error rather than a
 * warning ([AtRestEncryptionException]).
 */
interface AtRestKeySource {
    /**
     * The 32-byte AES-256 key. Returns a COPY: a caller that mutates the result must not be
     * able to corrupt the key held by the source, because that would break every subsequent
     * decryption with no diagnostic pointing at the cause.
     */
    fun key(): ByteArray
}

/**
 * Thrown for every at-rest cryptographic failure: a malformed key, an unframed payload, or a
 * payload that fails authenticated decryption.
 *
 * The message names no payload content (§22 — a decryption error message must not become a
 * channel for the plaintext it is protecting) and no ciphertext, only the shape of the
 * failure.
 */
class AtRestEncryptionException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * File-backed [AtRestKeySource]: a 32-byte AES-256 key in a single file, generated with
 * [SecureRandom] on first use.
 *
 * ## What this is, and what it is not
 *
 * The key sits beside the data it protects. That is **not** protection against an attacker who
 * can read the device's filesystem — they get the key and the ciphertext in the same read.
 * What it does buy, and the only claim made for it, is that the stored payloads are not
 * plaintext: a copy of the data files alone (a backup, a snapshot, a diagnostic dump, a
 * misplaced directory) is not readable content, and casual inspection of the store files
 * reveals nothing. ADR-040 records this limit explicitly; the fix is hardware-backed custody
 * (`Android Keystore`, non-exportable key), which is rung 27's business.
 *
 * The key file is created with owner-only permissions where the filesystem supports them.
 * On a filesystem without a POSIX view the mode is not enforced by this class, and the
 * [permissionsEnforced] flag records which of the two happened rather than leaving the
 * caller to assume.
 *
 * ## Fail-closed
 *
 * A key file that exists but is not exactly [KEY_LENGTH_BYTES] long throws from the
 * constructor. Truncating a key does not degrade to a weaker cipher here — it stops the
 * caller before any payload is touched, so a damaged key surfaces while the ciphertext is
 * still on disk rather than after a read has silently failed.
 *
 * @param path location of the key file. Must be inside the directory the caller already
 *   erases when the driver asks for a reset, so "erase my data" removes the key too.
 */
class FileKeySource(private val path: Path) : AtRestKeySource {

    /** False when the platform has no POSIX permission view (e.g. Windows): mode not enforced. */
    val permissionsEnforced: Boolean

    private val bytes: ByteArray

    init {
        val parent = path.parent
        if (parent != null) Files.createDirectories(parent)
        val (loaded, enforced) = if (Files.exists(path)) readExisting() else generate()
        permissionsEnforced = enforced
        bytes = loaded
    }

    private fun readExisting(): Pair<ByteArray, Boolean> {
        val existing = Files.readAllBytes(path)
        if (existing.size != KEY_LENGTH_BYTES) {
            throw AtRestEncryptionException(
                "at-rest key file is ${existing.size} bytes, expected $KEY_LENGTH_BYTES — refusing to use a " +
                    "degraded key. The stored payloads cannot be read without the original key; erase the " +
                    "memory directory to start over (ADR-040).",
            )
        }
        // Re-assert the mode on open rather than trusting creation-time state: a key file
        // whose permissions drifted must be corrected, not silently tolerated.
        return existing to applyOwnerOnlyPermissions()
    }

    private fun generate(): Pair<ByteArray, Boolean> {
        val generated = ByteArray(KEY_LENGTH_BYTES)
        SecureRandom().nextBytes(generated)
        val enforced = runCatching {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
            true
        }.getOrElse {
            // Either the filesystem has no POSIX view, or the file appeared concurrently
            // (CREATE_NEW semantics). Re-read in the second case so both processes agree on
            // one key instead of racing to overwrite it.
            if (Files.exists(path)) return readExisting()
            Files.createFile(path)
            false
        }
        Files.write(path, generated, StandardOpenOption.WRITE)
        return generated to enforced
    }

    private fun applyOwnerOnlyPermissions(): Boolean = runCatching {
        Files.setPosixFilePermissions(path, OWNER_ONLY)
        true
    }.getOrDefault(false)

    override fun key(): ByteArray = bytes.copyOf()

    companion object {
        /** AES-256. */
        const val KEY_LENGTH_BYTES: Int = 32

        private val OWNER_ONLY: Set<PosixFilePermission> = PosixFilePermissions.fromString("rw-------")
    }
}

/**
 * The REAL Phase 0.5 §21 at-rest cipher (Sprint 24 / ADR-040): AES-256-GCM through the
 * [AtRestEncryptionProvider] seam that Sprint 8 pinned, replacing
 * [PlaintextPlaceholderEncryptionProvider] as the only thing production may bind.
 *
 * ## Why AES-GCM rather than a "encrypt then MAC" construction
 *
 * GCM is AEAD: confidentiality and integrity arrive as one primitive, so there is no
 * ordering to get wrong (encrypt-then-MAC vs MAC-then-encrypt) and no way for a caller to
 * accidentally ship confidentiality without integrity. Integrity is the half that matters
 * most for stored memory — a payload that decrypts to *something* is far more dangerous than
 * one that refuses to decrypt, because tampered history would be presented to the driver as
 * their own.
 *
 * ## Framing
 *
 *     [ "AS" | version 1 | 12-byte nonce | ciphertext ++ 16-byte tag ]
 *
 * The magic and version are not decoration. They make a **plaintext** payload — a snapshot
 * written before encryption was enabled, or a file from another tool — fail with a message
 * that names the actual problem, instead of an authentication failure that would be
 * indistinguishable from tampering. That distinction is the difference between a driver
 * being told "this car's stored memory predates encryption, erase it to continue" and being
 * told "your memory was modified".
 *
 * The nonce is fresh per [encrypt] call from [SecureRandom], so encrypting the same snapshot
 * twice yields different bytes on disk. Nothing in the store layer may rely on ciphertext
 * equality — and nothing does; equality checks in this codebase happen on decoded records.
 *
 * ## Deterministic-inverse, sharpened
 *
 * The seam's contract is `decrypt(encrypt(x)) == x`. Because GCM authenticates, the converse
 * also holds: `decrypt` on anything it did not produce throws ([AtRestEncryptionException])
 * rather than returning a best guess.
 *
 * @param keySource custody of the AES-256 key. Read once, at construction, so a key that
 *   cannot be loaded fails before the caller believes it can protect anything.
 */
class AesGcmEncryptionProvider(keySource: AtRestKeySource) : AtRestEncryptionProvider {

    private val random = SecureRandom()
    private val key: SecretKeySpec = SecretKeySpec(
        keySource.key().also { material ->
            require(material.size == FileKeySource.KEY_LENGTH_BYTES) {
                "at-rest key must be ${FileKeySource.KEY_LENGTH_BYTES} bytes for AES-256, was: ${material.size}"
            }
        },
        KEY_ALGORITHM,
    )

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LENGTH_BYTES).also { random.nextBytes(it) }
        val sealed = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(plaintext)
        val framed = ByteArray(MAGIC.size + VERSION_LENGTH_BYTES + NONCE_LENGTH_BYTES + sealed.size)
        MAGIC.copyInto(framed)
        framed[MAGIC.size] = FORMAT_VERSION
        nonce.copyInto(framed, MAGIC.size + VERSION_LENGTH_BYTES)
        sealed.copyInto(framed, MAGIC.size + VERSION_LENGTH_BYTES + NONCE_LENGTH_BYTES)
        return framed
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        val header = MAGIC.size + VERSION_LENGTH_BYTES + NONCE_LENGTH_BYTES
        if (ciphertext.size < header + TAG_LENGTH_BYTES) {
            throw AtRestEncryptionException(
                "payload is ${ciphertext.size} bytes, shorter than the smallest framed payload ($header + " +
                    "$TAG_LENGTH_BYTES) — not produced by this provider",
            )
        }
        if (!ciphertext.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw AtRestEncryptionException(
                "payload does not carry the at-rest framing header — it is plaintext or foreign data, not " +
                    "ciphertext from this provider (ADR-040)",
            )
        }
        val version = ciphertext[MAGIC.size]
        if (version != FORMAT_VERSION) {
            throw AtRestEncryptionException(
                "payload carries framing version ${version.toInt()}, this build writes and reads version " +
                    "${FORMAT_VERSION.toInt()} — refusing to guess at an unknown layout",
            )
        }
        val nonce = ciphertext.copyOfRange(MAGIC.size + VERSION_LENGTH_BYTES, header)
        val sealed = ciphertext.copyOfRange(header, ciphertext.size)
        return try {
            cipher(Cipher.DECRYPT_MODE, nonce).doFinal(sealed)
        } catch (badTag: AEADBadTagException) {
            throw AtRestEncryptionException(
                "payload failed authenticated decryption — it was modified, truncated, or sealed with a " +
                    "different key",
                badTag,
            )
        } catch (other: Exception) {
            throw AtRestEncryptionException("payload could not be decrypted", other)
        }
    }

    private fun cipher(mode: Int, nonce: ByteArray): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply {
            init(mode, key, GCMParameterSpec(TAG_LENGTH_BYTES * 8, nonce))
        }

    companion object {
        /** Framing magic: "AS" (At-rest Seal). A plaintext payload never starts with this. */
        val MAGIC: ByteArray = byteArrayOf(0x41, 0x53)

        /** Bumped only for a layout change that older readers cannot parse. */
        const val FORMAT_VERSION: Byte = 1

        const val NONCE_LENGTH_BYTES: Int = 12
        const val TAG_LENGTH_BYTES: Int = 16
        private const val VERSION_LENGTH_BYTES = 1
        private const val KEY_ALGORITHM = "AES"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
