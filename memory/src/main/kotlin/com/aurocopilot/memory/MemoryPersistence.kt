package com.aurocopilot.memory

/**
 * Phase 0.5 §20 memory-privacy control for PERSISTENCE: whether the app may write a given
 * logical store to durable storage.
 *
 * §20 requires **independent** controls per store ("Provide independent controls for:
 * Conversation Memory / Preference Memory / Vehicle Memory / Diagnostics") and Phase 0.4 §13
 * states the rule for preferences directly — *"The user must control memory persistence."*
 * This port is that control, expressed as the one question the write path asks.
 *
 * ## What this gates, and what it deliberately does not
 *
 * It gates **recording** (writes). It does NOT gate reads or deletion:
 *
 *  - **Reads are always allowed.** §20 grants the user *view*; data already on disk is the
 *    user's own and withholding it would be a privacy control that hides rather than
 *    protects. Gating reads would also cause silent DATA LOSS: a store that skipped its
 *    load would hold only the current session, and the first consented write afterwards
 *    would publish a snapshot missing everything that came before it.
 *  - **Deletion is always allowed.** Turning persistence off is not an erasure request, and
 *    a gate that could block `clear()` would let a consent flag stand between a user and
 *    the deletion of their own data (§20 view/clear/reset).
 *
 * So a revoked scope means *"stop recording from now on"*, never *"forget what is stored"*
 * and never *"show me nothing"*. Existing data is removed only by the explicit deletion
 * seams ([ConversationMemoryStore.clear] and siblings), which stay available in every state.
 *
 * ## Fail-closed
 *
 * Implementations MUST answer `false` for any scope the user has not explicitly allowed —
 * an absent or unreadable preference is DENY, matching the platform's standing invariant
 * *"missing authorization → DENY"*. [MemoryPersistenceSettings] defaults every scope to
 * `false` for exactly this reason.
 */
fun interface MemoryPersistenceControl {

    /** True iff the app may WRITE [store] to durable storage. Unknown/ungranted => false. */
    fun allowsPersistence(store: MemoryStoreId): Boolean

    companion object {
        /**
         * The fail-closed control: nothing may be persisted. This is the default for every
         * caller that does not opt in, so an unwired composition root cannot persist by
         * accident.
         */
        val DENY_ALL: MemoryPersistenceControl = MemoryPersistenceControl { false }
    }
}

/**
 * Mutable per-scope [MemoryPersistenceControl] — the state a privacy control surface
 * (Phase 0.5 §20) flips, and the object the composition root hands to the storage gate.
 *
 * Every §19 logical store is present in [snapshot] and starts `false`: the control is
 * *explicit* rather than *absent*, so "the user has not granted this" is a stated fact
 * rather than a missing entry a reader has to infer.
 *
 * Thread-safe (guarded by a single lock) because the UI toggles it while turn processing
 * reads it. It is deliberately NOT persisted: consent is a runtime privacy state, and
 * re-granting after a restart is the privacy-correct default — a remembered "yes" would
 * mean the app resumed writing on the strength of a decision made in a previous process.
 *
 * @param initial scopes to grant at construction. Absent keys and `false` values both mean
 *   DENY; there is no way to express "unknown ⇒ allow".
 */
class MemoryPersistenceSettings(
    initial: Map<MemoryStoreId, Boolean> = emptyMap(),
) : MemoryPersistenceControl {

    private val lock = Any()

    private val allowed: MutableMap<MemoryStoreId, Boolean> =
        LinkedHashMap<MemoryStoreId, Boolean>().apply {
            MemoryStoreId.entries.forEach { store -> put(store, initial[store] == true) }
        }

    override fun allowsPersistence(store: MemoryStoreId): Boolean =
        synchronized(lock) { allowed[store] == true }

    /** Grants or revokes one scope. The only way a scope ever becomes `true`. */
    fun setAllowed(store: MemoryStoreId, allow: Boolean) {
        synchronized(lock) { allowed[store] = allow }
    }

    /** Revokes every scope at once (the "stop recording everything" control). */
    fun revokeAll() {
        synchronized(lock) { MemoryStoreId.entries.forEach { allowed[it] = false } }
    }

    /** Every §19 logical store with its current state, in enum order — the §20 view surface. */
    fun snapshot(): Map<MemoryStoreId, Boolean> =
        synchronized(lock) { LinkedHashMap(allowed) }
}
