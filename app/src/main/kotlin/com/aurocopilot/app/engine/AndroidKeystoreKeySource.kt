package com.aurocopilot.app.engine

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.aurocopilot.safety.AtRestEncryptionException
import com.aurocopilot.safety.AtRestKeySource
import com.aurocopilot.safety.FileKeySource
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * Rung 27 (ADR-040 D2/D3 closure): the hardware-backed half of the at-rest key custody — the
 * implementation ADR-040 D2 deferred to this rung when it split custody from the cipher.
 *
 * ## What "AndroidKeyStore-backed" means HERE, precisely
 *
 * Android Keystore keys are non-exportable: there is no call that returns their bytes. The
 * frozen [AtRestKeySource] port, on the other hand, hands raw 32 bytes to
 * `AesGcmEncryptionProvider`, whose key handling (and therefore whose byte protection) rung 27
 * was required to leave untouched — "the binding changes nothing about how bytes are protected"
 * (ADR-040 D2). Those two facts decide the shape: this class does NOT seal the payloads with the
 * Keystore key. It **wraps** the ordinary AES-256 payload key under a non-exportable Keystore key
 * and persists only the wrapped blob:
 *
 * ```text
 * payload key  (32 SecureRandom bytes)  --AES-GCM under-->  Keystore key (never leaves the TEE)
 *                                                          |
 *                          wrapped blob: [ "AW" | version 1 | 12-byte nonce | ct ++ 16-byte tag ]
 *                          lives in the memory directory, beside the payloads it protects
 * ```
 *
 * The cipher runs on exactly the same key material in exactly the same way as with
 * [FileKeySource]; every byte of payload protection is unchanged. What changes is custody: a
 * copy of the data directory alone — backup, snapshot, diagnostic dump — now carries a wrapped
 * blob that is useless without THIS device's Keystore, which closes the specific gap ADR-040 D6
 * named ("the key sits beside the data; anyone who can read the filesystem gets the key and the
 * ciphertext in the same read").
 *
 * What it does NOT claim, stated rather than implied: while the process runs, the unwrapped
 * payload key exists in the app's heap (the frozen cipher consumes raw bytes, so there is no
 * in-memory alternative), and the Keystore key survives app-data erasure by design — the erase
 * path removes the wrapped blob and the payloads, so the next bind mints a fresh payload key,
 * but an attacker holding BOTH a pre-erase directory copy AND a running process on the same
 * device is outside what at-rest custody addresses (ADR-040 D6 already draws that line).
 *
 * ## Fail-closed, mirroring [FileKeySource]
 *
 * A short, unframed, unknown-version, truncated or tampered wrapped blob is a thrown
 * [AtRestEncryptionException], never a warning and never a fallback — a degraded custody path is
 * the fail-open shape this platform refuses everywhere else. The same applies to every Keystore
 * refusal (alias present but not a secret key, unwrapping rejected, key of the wrong length).
 * Failure at construction means the graph cannot be built over this directory, which is exactly
 * where a custody problem must surface: while the ciphertext is still on disk.
 *
 * ## Placement and edges
 *
 * `:app` holds it, behind the same build-time-only stub mechanism as the audio bindings
 * (ADR-041 D1): `android.security` is not on a JVM module's classpath, so this file compiles
 * against `mediaStubs` and the platform's own classes satisfy the symbols on a device. No module
 * edge moved; the JVM demo/eval entries keep [FileKeySource] because they never pass the
 * composition root's custody override.
 *
 * @param directory the durable-memory directory the payloads live in. The wrapped blob is kept
 *   beside them so the driver's one destructive action — erase — removes both (the reasoning
 *   ADR-040 D4 records for the plain key's location).
 * @param alias the Keystore entry holding the non-exportable wrapping key. One alias, all
 *   stores, for the life of the installation.
 */
class AndroidKeystoreKeySource(
    private val directory: Path,
    private val alias: String = DEFAULT_KEY_ALIAS,
) : AtRestKeySource {

    /** The unwrapped payload key, held for the life of this source. `key()` returns a copy. */
    private val bytes: ByteArray

    init {
        bytes = try {
            loadOrCreate()
        } catch (failure: AtRestEncryptionException) {
            throw failure
        } catch (failure: Exception) {
            // Every Keystore refusal (provider missing, algorithm unavailable, device-credential
            // state) lands here and names itself — it must never degrade into "use a default key".
            throw AtRestEncryptionException(
                "AndroidKeyStore custody is unavailable: ${failure::class.simpleName} — " +
                    "refusing to fall back to an exportable key (rung 27, ADR-040 D2)",
                failure,
            )
        }
    }

    override fun key(): ByteArray = bytes.copyOf()

    private fun loadOrCreate(): ByteArray {
        // Same construction-time discipline as FileKeySource: the directory exists before any
        // custody decision, so "the blob is absent" is a fact about a real directory, never
        // about a path that could not be created.
        Files.createDirectories(directory)
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        ensureWrappingKey(keyStore)
        val blobPath = directory.resolve(WRAPPED_KEY_FILE_NAME)
        return if (Files.exists(blobPath)) {
            unwrap(readWrappedBlob(blobPath), keyStore)
        } else {
            val minted = ByteArray(FileKeySource.KEY_LENGTH_BYTES).also { random.nextBytes(it) }
            writeWrappedBlob(blobPath, wrap(minted, keyStore))
            minted
        }
    }

    /** Creates the non-exportable AES wrapping key on first use; a no-op once it exists. */
    private fun ensureWrappingKey(keyStore: KeyStore) {
        if (keyStore.containsAlias(alias)) {
            // Fail closed on the wrong ENTRY kind rather than generating over it: a private-key
            // entry under our alias means someone else's state lives there, and overwriting it
            // would be a silent destructive guess.
            val entry = keyStore.getEntry(alias, null)
            if (entry !is KeyStore.SecretKeyEntry) {
                throw AtRestEncryptionException(
                    "AndroidKeyStore alias '$alias' does not hold a secret key — refusing to reuse it " +
                        "for at-rest custody",
                )
            }
            return
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER,
        )
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(FileKeySource.KEY_LENGTH_BYTES * 8)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                // The wrapping nonce is generated HERE (one SecureRandom draw per wrap, like the
                // payload cipher's), stored in the blob, and handed back at unwrap time. Keystore
                // would otherwise mint an IV it does not return, and a wrapped blob whose nonce
                // cannot be recovered is a blob that can never be unwrapped.
                .setRandomizedEncryptionRequired(false)
                .build(),
        )
        generator.generateKey()
    }

    /** AES-GCM over the payload key under the Keystore key, framed for storage. */
    private fun wrap(plainKey: ByteArray, keyStore: KeyStore): ByteArray {
        val nonce = ByteArray(NONCE_LENGTH_BYTES).also { random.nextBytes(it) }
        val sealed = cipher(Cipher.ENCRYPT_MODE, nonce, keyStore).doFinal(plainKey)
        val framed = ByteArray(MAGIC.size + VERSION_LENGTH_BYTES + NONCE_LENGTH_BYTES + sealed.size)
        MAGIC.copyInto(framed)
        framed[MAGIC.size] = FORMAT_VERSION
        nonce.copyInto(framed, MAGIC.size + VERSION_LENGTH_BYTES)
        sealed.copyInto(framed, MAGIC.size + VERSION_LENGTH_BYTES + NONCE_LENGTH_BYTES)
        return framed
    }

    private fun unwrap(blob: ByteArray, keyStore: KeyStore): ByteArray {
        val header = MAGIC.size + VERSION_LENGTH_BYTES + NONCE_LENGTH_BYTES
        if (blob.size < header + TAG_LENGTH_BYTES) {
            throw AtRestEncryptionException(
                "wrapped key is ${blob.size} bytes, shorter than the smallest framed blob ($header + " +
                    "$TAG_LENGTH_BYTES) — custody is damaged, not degraded",
            )
        }
        if (!blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw AtRestEncryptionException(
                "wrapped key does not carry the custody framing header — refusing to guess at its layout",
            )
        }
        if (blob[MAGIC.size] != FORMAT_VERSION) {
            throw AtRestEncryptionException(
                "wrapped key carries framing version ${blob[MAGIC.size].toInt()}, this build reads " +
                    "version ${FORMAT_VERSION.toInt()} — refusing to guess at an unknown layout",
            )
        }
        val nonce = blob.copyOfRange(MAGIC.size + VERSION_LENGTH_BYTES, header)
        val sealed = blob.copyOfRange(header, blob.size)
        val unwrapped = try {
            cipher(Cipher.DECRYPT_MODE, nonce, keyStore).doFinal(sealed)
        } catch (failure: Exception) {
            // Tampered blob, truncated blob, or a Keystore key that no longer matches (device
            // reset): indistinguishable by design, and all mean the same thing — refuse.
            throw AtRestEncryptionException(
                "wrapped key failed authenticated unwrapping — the custody record was modified, " +
                    "truncated, or does not belong to this device's Keystore",
                failure,
            )
        }
        if (unwrapped.size != FileKeySource.KEY_LENGTH_BYTES) {
            throw AtRestEncryptionException(
                "unwrapped key is ${unwrapped.size} bytes, expected ${FileKeySource.KEY_LENGTH_BYTES} — " +
                    "refusing to use a degraded key",
            )
        }
        return unwrapped
    }

    /** The same AES/GCM/NoPadding cipher the payload cipher uses — the Keystore key selects the provider. */
    private fun cipher(mode: Int, nonce: ByteArray, keyStore: KeyStore): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, secretKey(keyStore), GCMParameterSpec(TAG_LENGTH_BYTES * 8, nonce))
        }

    private fun secretKey(keyStore: KeyStore): java.security.Key {
        val entry = keyStore.getEntry(alias, null)
        if (entry !is KeyStore.SecretKeyEntry) {
            throw AtRestEncryptionException(
                "AndroidKeyStore alias '$alias' does not hold a secret key — custody cannot proceed",
            )
        }
        return entry.secretKey
    }

    private fun readWrappedBlob(path: Path): ByteArray = try {
        Files.readAllBytes(path)
    } catch (failure: Exception) {
        throw AtRestEncryptionException(
            "wrapped key could not be read from the memory directory — custody is unreadable, " +
                "which must not degrade into a fresh key over existing ciphertext",
            failure,
        )
    }

    private fun writeWrappedBlob(path: Path, blob: ByteArray) {
        Files.createDirectories(directory)
        Files.write(path, blob, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
    }

    companion object {

        /**
         * Name of the wrapped-key blob inside a durable-memory directory, under the same
         * erase-with-the-data contract as the plain-JVM key file (`AuroCopilotGraph`'s
         * `clearMemoryDirectory` deletes both).
         */
        const val WRAPPED_KEY_FILE_NAME: String = "at_rest_key_wrapped"

        /** The one Keystore entry holding the non-exportable wrapping key. */
        const val DEFAULT_KEY_ALIAS: String = "aurocopilot_at_rest_wrap"

        /** Framing magic: "AW" (At-rest Wrap). A payload or a plain key file never starts with this. */
        val MAGIC: ByteArray = byteArrayOf(0x41, 0x57)

        /** Bumped only for a layout change older readers cannot parse. */
        const val FORMAT_VERSION: Byte = 1

        const val NONCE_LENGTH_BYTES: Int = 12
        const val TAG_LENGTH_BYTES: Int = 16

        private const val VERSION_LENGTH_BYTES = 1
        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"

        private val random = SecureRandom()
    }
}
