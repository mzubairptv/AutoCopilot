package com.aurocopilot.memory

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
