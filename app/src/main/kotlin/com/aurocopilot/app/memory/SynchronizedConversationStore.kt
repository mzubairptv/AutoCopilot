package com.aurocopilot.app.memory

import com.aurocopilot.memory.ConversationMemoryStore
import com.aurocopilot.memory.ConversationRecord
import java.time.Instant
import java.util.UUID

/**
 * ADR-089 (guardian): one lock around the conversation store. Since the retention sweep, the store
 * has two writers on two threads — the turn recorder (the turn thread) and the age-based purge (the
 * store dispatcher) — and neither store implementation is synchronized: a lost update could drop a
 * turn the driver consented to keep, or write a purged one back to disk. Every call takes the same
 * monitor; the decorator adds no behaviour beyond that.
 */
class SynchronizedConversationStore(
    /** The store every call is forwarded to (exposed so wiring tests can see which one is bound). */
    val delegate: ConversationMemoryStore,
) : ConversationMemoryStore {
    private val lock = Any()

    override fun append(record: ConversationRecord) = synchronized(lock) { delegate.append(record) }

    override fun turnsForSession(sessionId: UUID): List<ConversationRecord> =
        synchronized(lock) { delegate.turnsForSession(sessionId) }

    override fun recentTurns(limit: Int): List<ConversationRecord> = synchronized(lock) { delegate.recentTurns(limit) }

    override fun deleteByTurn(turnId: UUID): Boolean = synchronized(lock) { delegate.deleteByTurn(turnId) }

    override fun deleteBySession(sessionId: UUID): Int = synchronized(lock) { delegate.deleteBySession(sessionId) }

    override fun purgeOlderThan(cutoff: Instant): Int = synchronized(lock) { delegate.purgeOlderThan(cutoff) }

    override fun countAll(): Int = synchronized(lock) { delegate.countAll() }

    override fun clear() = synchronized(lock) { delegate.clear() }
}
