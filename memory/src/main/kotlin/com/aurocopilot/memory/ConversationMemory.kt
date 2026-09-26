package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.parseClosedEnum
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant

/**
 * L4 Conversation Memory (Phase 0.4 §12): short-term dialogue continuity — preserving
 * turns, resolving references ("it"), supporting multi-turn commands and clarification
 * loops. The primary access pattern is CHRONOLOGICAL, not semantic (§12) — this is a
 * structured turn store, deliberately NOT a vector database (memory ≠ RAG, Phase 0
 * Refinement §17).
 *
 * The store keeps exactly what §12 prescribes per turn: speaker, text, optional intent
 * summary, relevant entities, language/register, timestamp.
 *
 * Distinct from :agent's ConversationManager (Part 27): the manager owns the L3 turn
 * LIFECYCLE for the active session; this store is the L4 persistence/view of turns.
 * Wiring the two is a DI decision, not a code coupling — they share no type beyond this
 * module's own record.
 */
enum class ConversationSpeaker {
    USER,
    ASSISTANT;

    companion object {
        /** Closed-enum parse: unknown values REJECTED, never coerced (spec §0). */
        fun fromWire(raw: String): ConversationSpeaker = parseClosedEnum(raw, "ConversationSpeaker")
    }
}

/**
 * One stored conversation turn.
 *
 * @property schemaVersion wire-contract version (ADR-015) — this record crosses the
 *   :memory → :agent module boundary.
 * @property language language/register of the turn (e.g. "EN", "ROMAN_UR", "MIXED");
 *   free-form here because the store persists what the caller recorded (the closed
 *   `Language` enum lives at the voice/agent boundary, spec §11).
 */
data class ConversationRecord(
    val schemaVersion: Int,
    val turnId: java.util.UUID,
    val sessionId: java.util.UUID,
    val speaker: ConversationSpeaker,
    val text: String,
    val intentSummary: String?,
    val entities: Map<String, String>,
    val language: String,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(text.isNotBlank()) { "ConversationRecord.text must not be blank" }
        require(language.isNotBlank()) { "ConversationRecord.language must not be blank" }
    }
}

/**
 * Port for the conversation store (Phase 0.4 §19 logical store `conversation_store`).
 * Retention baseline (Phase 0.4 §20): conversation retention is "limited/session
 * oriented" — hence delete-by-turn, delete-by-session, and age-based purge seams
 * (Sprint 5 requirement: the deletion seam exists even before any UI consumes it).
 */
interface ConversationMemoryStore {
    /** Appends one turn to the chronological log. */
    fun append(record: ConversationRecord)

    /** All turns of [sessionId] in chronological (append) order. */
    fun turnsForSession(sessionId: java.util.UUID): List<ConversationRecord>

    /** The most recent [limit] turns across all sessions, newest last. */
    fun recentTurns(limit: Int): List<ConversationRecord>

    /** Deletes one turn. Returns true iff it existed. */
    fun deleteByTurn(turnId: java.util.UUID): Boolean

    /** Deletes every turn of [sessionId]. Returns the number of turns deleted. */
    fun deleteBySession(sessionId: java.util.UUID): Int

    /** Deletes turns strictly older than [cutoff] (age-based retention). Returns the count. */
    fun purgeOlderThan(cutoff: Instant): Int

    /**
     * The number of turns stored, across all sessions. P12 (ADR-059): the §20 "stored turns"
     * view consumed this as a size-of-recentTurns read, which decrypted the durable payloads
     * to count them; a count that reads no payloads makes the view O(1) instead of O(history).
     */
    fun countAll(): Int

    /** Deletes everything (full-scope deletion, Phase 0.4 §20). */
    fun clear()
}

/** In-memory conversation store (Phase 0.4 §19: physical engine is an implementation choice). */
class InMemoryConversationMemoryStore : ConversationMemoryStore {
    private val turns = ArrayList<ConversationRecord>()

    override fun append(record: ConversationRecord) {
        turns.add(record)
    }

    override fun turnsForSession(sessionId: java.util.UUID): List<ConversationRecord> =
        turns.filter { it.sessionId == sessionId }

    override fun recentTurns(limit: Int): List<ConversationRecord> {
        require(limit >= 0) { "recentTurns.limit must be >= 0, was: $limit" }
        return if (limit >= turns.size) turns.toList() else turns.subList(turns.size - limit, turns.size).toList()
    }

    override fun deleteByTurn(turnId: java.util.UUID): Boolean =
        turns.removeIf { it.turnId == turnId }

    override fun deleteBySession(sessionId: java.util.UUID): Int {
        val before = turns.size
        turns.removeIf { it.sessionId == sessionId }
        return before - turns.size
    }

    override fun purgeOlderThan(cutoff: Instant): Int {
        val before = turns.size
        turns.removeIf { it.timestamp.isBefore(cutoff) }
        return before - turns.size
    }

    override fun countAll(): Int = turns.size

    override fun clear() = turns.clear()
}
