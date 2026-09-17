package com.aurocopilot.memory

import java.util.concurrent.atomic.AtomicInteger

/**
 * The consent gate over a [MemoryStorage] (Sprint 21, ADR-037): a decorator that refuses
 * to publish a store the user has not granted, so **no durable store can reach disk
 * without passing the control**.
 *
 * ## Why the gate sits at the byte seam
 *
 * Every durable store in this module writes through [MemoryStorage] and nothing else. Putting
 * the gate here means the four stores, the codec and the callers are all unchanged, and — more
 * importantly — a *future* store or a *future* caller inherits the gate instead of having to
 * remember it. Consent enforced at each call site would be a convention; enforced here it is a
 * property of the storage graph, which is the same reason [MemoryStorage] owns atomicity rather
 * than its callers.
 *
 * ## A policy refusal is not a failure — and it is not silent either
 *
 * [MemoryStorage]'s contract says a write that cannot be completed atomically THROWS, and that
 * implementations must not report success for a write that did not happen. A refusal by policy
 * is a different thing: nothing went wrong, the user simply has not granted this scope. §18's
 * "atomic" is not weakened (when a write does happen it is still all-or-nothing), because a
 * store whose scope is revoked has no in-flight write to tear.
 *
 * The refusal must still be *observable*, so it is counted rather than absorbed: see
 * [refusedWrites]. A caller that needs to know whether its data reached disk asks the control
 * ([MemoryPersistenceControl.allowsPersistence]) — the truthful answer — and a test can prove
 * the gate engaged rather than the write having been quietly dropped by a bug.
 *
 * ## Reads and deletion pass through
 *
 * Deliberately ungated; see [MemoryPersistenceControl] for why gating reads would lose data and
 * gating deletion would put a consent flag in front of a user's own erasure request.
 *
 * @param delegate the engine that actually touches disk (e.g. [FileMemoryStorage])
 * @param control the per-store consent state
 */
class ConsentGatedMemoryStorage(
    private val delegate: MemoryStorage,
    private val control: MemoryPersistenceControl,
) : MemoryStorage {

    private val refusals = AtomicInteger(0)

    /**
     * How many writes this gate has refused because the scope was not granted. Non-zero is not
     * an error condition: it is the gate doing its job, and it is what distinguishes "policy
     * said no" from "the write silently vanished".
     */
    val refusedWrites: Int get() = refusals.get()

    override fun read(store: MemoryStoreId): ByteArray? = delegate.read(store)

    override fun write(store: MemoryStoreId, payload: ByteArray) {
        if (control.allowsPersistence(store)) {
            delegate.write(store, payload)
        } else {
            refusals.incrementAndGet()
        }
    }

    override fun delete(store: MemoryStoreId) = delegate.delete(store)

    override fun stores(): Set<MemoryStoreId> = delegate.stores()
}
