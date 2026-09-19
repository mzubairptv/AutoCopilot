package com.aurocopilot.memory

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 24 (ADR-040): the [EncryptingMemoryStorage] decorator on its own.
 *
 * These are not cipher tests — the real cipher is `:safety`'s, and `AesGcmEncryptionTest` pins
 * it. What is pinned here is the DECORATION contract, which is the part that could be wrong in
 * a way no cipher test would catch:
 *
 *  - sealing happens on the way to the medium (the medium never holds plaintext),
 *  - recovery happens on the way back, and
 *  - a payload that will not open FAILS, and fails without leaking what it was failing to open.
 *
 * The last one is the whole reason the class is not a two-line `with` block. A fallback that
 * read the raw bytes when [MemoryPayloadCodec.open] threw would make every assertion above pass
 * while turning tamper detection into a suggestion.
 */
class EncryptingMemoryStorageTest {

    private val secret = "the driver said the cabin is cold"
    private val payload = secret.encodeToByteArray()

    private fun decorator(
        delegate: MemoryStorage = InMemoryByteStorage(),
        codec: MemoryPayloadCodec = TestPayloadCodec(),
    ) = EncryptingMemoryStorage(delegate, codec) to delegate

    @Test
    fun `the medium never holds the plaintext payload`() {
        val (storage, medium) = decorator()

        storage.write(MemoryStoreId.CONVERSATION, payload)

        val onMedium = assertNotNull(medium.read(MemoryStoreId.CONVERSATION))
        assertFalse(
            onMedium.decodeToString().contains(secret),
            "the stored bytes still contain the plaintext: the codec is beside the path, not in it",
        )
        assertEquals(
            TestPayloadCodec.MARKER,
            onMedium[0],
            "the payload on the medium is not the codec's output",
        )
    }

    @Test
    fun `read recovers exactly what was written`() {
        val (storage, _) = decorator()

        storage.write(MemoryStoreId.PREFERENCE, payload)

        assertContentEquals(payload, storage.read(MemoryStoreId.PREFERENCE))
    }

    @Test
    fun `a store holding nothing reads as null and never consults the codec`() {
        // The codec throws on ANY open, so a null read that consulted it could not pass. An
        // absent store is not a failure case and must not be reported as one — the durable
        // stores treat a null read as "never written", and a thrown error here would turn every
        // first launch into a refusal to start.
        val (storage, _) = decorator(codec = ThrowingPayloadCodec())

        assertNull(storage.read(MemoryStoreId.VEHICLE_MEMORY))
    }

    @Test
    fun `a payload that will not open fails closed as a decryption failure`() {
        val (storage, medium) = decorator(codec = ThrowingPayloadCodec())
        medium.write(MemoryStoreId.AGENTIC_CHECKPOINT, payload)

        val failure = assertFailsWith<MemoryPayloadDecryptionException> {
            storage.read(MemoryStoreId.AGENTIC_CHECKPOINT)
        }

        assertTrue(
            failure.message!!.contains(MemoryStoreId.AGENTIC_CHECKPOINT.logicalName),
            "the failure must name the store it could not read: ${failure.message}",
        )
        assertEquals(
            "IllegalStateException",
            failure.cause?.let { it::class.simpleName },
            "the underlying failure must be preserved as the cause",
        )
    }

    @Test
    fun `a plaintext payload written before encryption fails closed rather than being read through`() {
        // The migration case, and the one that matters most: a snapshot on disk from a build
        // that had no cipher. Reading it "helpfully" would mean the decorator cannot distinguish
        // unencrypted data from data it failed to authentic — which is the same hole as having
        // no cipher at all.
        val (storage, medium) = decorator()
        medium.write(MemoryStoreId.CONVERSATION, payload)

        assertFailsWith<MemoryPayloadDecryptionException> { storage.read(MemoryStoreId.CONVERSATION) }
    }

    @Test
    fun `the failure message carries the store and the cause class but never the payload`() {
        // Phase 0.5 §22: an error path must not become the channel the ciphertext protection
        // was there to close. The text below is user content; it must not appear in any
        // exception a log will receive.
        val (storage, medium) = decorator(codec = ThrowingPayloadCodec("could not open"))
        medium.write(MemoryStoreId.CONVERSATION, payload)

        val failure = assertFailsWith<MemoryPayloadDecryptionException> {
            storage.read(MemoryStoreId.CONVERSATION)
        }

        val message = failure.message.orEmpty()
        assertFalse(message.contains(secret), "the failure message leaks stored content: $message")
        assertTrue(message.contains(MemoryStoreId.CONVERSATION.logicalName))
        assertTrue(message.contains("IllegalStateException"), "the cause class must be named: $message")
    }

    @Test
    fun `delete and stores pass straight through - erasure is never gated on a key`() {
        val (storage, medium) = decorator()
        storage.write(MemoryStoreId.CONVERSATION, payload)

        assertEquals(setOf(MemoryStoreId.CONVERSATION), storage.stores())

        storage.delete(MemoryStoreId.CONVERSATION)

        assertTrue(storage.stores().isEmpty())
        assertNull(medium.read(MemoryStoreId.CONVERSATION))

        // Deleting an absent store stays idempotent through the decorator: §20's erase must not
        // acquire a failure mode on the second press.
        storage.delete(MemoryStoreId.CONVERSATION)
    }
}
