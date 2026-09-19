package com.aurocopilot.memory

/**
 * Reversible [MemoryPayloadCodec] for tests that need a transform in the path without needing
 * a cipher (Sprint 24, ADR-040).
 *
 * Deliberately **integrity-free**: it frames the payload with a marker and masks the bytes, and
 * nothing more. That is what makes it usable by the shared conformance suite — a fake that also
 * authenticated would reject a corrupted payload before [MemorySnapshotCodec] could, so the
 * suite would silently stop covering the snapshot codec's own fail-closed path. Tamper
 * detection is the REAL cipher's half of the contract and is asserted where the real cipher
 * lives (`AesGcmEncryptionTest` in `:safety`).
 *
 * The marker is the part tests lean on: its absence is how a fake "foreign payload" and a
 * pre-encryption plaintext payload are simulated.
 */
class TestPayloadCodec : MemoryPayloadCodec {

    override fun seal(plaintext: ByteArray): ByteArray = ByteArray(plaintext.size + 1).also { framed ->
        framed[0] = MARKER
        plaintext.forEachIndexed { index, byte -> framed[index + 1] = mask(byte) }
    }

    override fun open(sealed: ByteArray): ByteArray {
        require(sealed.isNotEmpty() && sealed[0] == MARKER) {
            "payload does not carry the test codec marker — it is plaintext or foreign data"
        }
        return ByteArray(sealed.size - 1) { index -> mask(sealed[index + 1]) }
    }

    private fun mask(byte: Byte): Byte = (byte.toInt() xor MASK).toByte()

    companion object {
        const val MARKER: Byte = 0x7E
        private const val MASK = 0x5A
    }
}

/**
 * A codec whose [open] always throws, so a test can put the decorator in its failure state
 * without arranging a real key mismatch (Sprint 24, ADR-040).
 *
 * [seal] is a pass-through, which is the point: the bytes the test then re-reads are exactly
 * what was written, so the only reason a read can fail is the codec. Never a production
 * binding — `AtRestEncryptionBindingTest` in `:testing` enforces that this class cannot leave
 * the test source set.
 */
class ThrowingPayloadCodec(private val reason: String = "key unavailable") : MemoryPayloadCodec {

    override fun seal(plaintext: ByteArray): ByteArray = plaintext

    override fun open(sealed: ByteArray): ByteArray = throw IllegalStateException(reason)
}

/**
 * Byte-level in-memory [MemoryStorage] for tests that exercise store LOGIC without touching
 * a filesystem. Surviving "restart" is simulated by handing a second store instance the SAME
 * [InMemoryByteStorage] — the bytes outlive the store object, which is the only property the
 * durable stores depend on.
 */
class InMemoryByteStorage : MemoryStorage {
    private val payloads = LinkedHashMap<MemoryStoreId, ByteArray>()

    /** Number of [write] calls, so tests can assert that a no-op mutator still persisted. */
    var writeCount: Int = 0
        private set

    override fun read(store: MemoryStoreId): ByteArray? = payloads[store]?.copyOf()

    override fun write(store: MemoryStoreId, payload: ByteArray) {
        writeCount += 1
        payloads[store] = payload.copyOf()
    }

    override fun delete(store: MemoryStoreId) {
        payloads.remove(store)
    }

    override fun stores(): Set<MemoryStoreId> = payloads.keys.toSet()

    /** Overwrites a stored payload with arbitrary bytes, to simulate on-disk corruption. */
    fun corrupt(store: MemoryStoreId, payload: ByteArray) {
        payloads[store] = payload.copyOf()
    }
}

/**
 * A [MemoryStorage] that delegates to [delegate] for the first [succeedWrites] writes and
 * then fails every subsequent write; with [failDeletes] it fails every [delete] as well.
 *
 * This is what makes the persist-before-commit invariant testable rather than merely
 * asserted: a durable store that mutated memory first and persisted second would leave its
 * in-memory state ahead of [delegate] after the injected failure, and the test detects
 * exactly that divergence.
 *
 * [failDeletes] exists because erasure goes through [delete], not [write] (ADR-037), so the
 * clear family's failure mode is only reachable by failing a delete.
 */
class FailAfterNWritesStorage(
    private val delegate: MemoryStorage,
    private val succeedWrites: Int,
    private val failDeletes: Boolean = false,
) : MemoryStorage {

    private var writes = 0

    override fun read(store: MemoryStoreId): ByteArray? = delegate.read(store)

    override fun write(store: MemoryStoreId, payload: ByteArray) {
        if (writes >= succeedWrites) {
            throw java.io.IOException("injected storage failure on write #${writes + 1}")
        }
        writes += 1
        delegate.write(store, payload)
    }

    override fun delete(store: MemoryStoreId) {
        if (failDeletes) throw java.io.IOException("injected storage failure deleting $store")
        delegate.delete(store)
    }

    override fun stores(): Set<MemoryStoreId> = delegate.stores()
}
