package com.aurocopilot.agent.conversation

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import java.time.Instant
import java.util.UUID

/**
 * L3 Conversation Manager (Phase 0.2 Part 2 L3 / roadmap §22 "conversation manager"): owns
 * the [ConversationSession] / [ConversationTurn] lifecycle per spec §10 and produces the
 * trimmed [ConversationTurnSummary]s that [com.aurocopilot.agent.context.ContextAssembler]
 * packs into ConversationContext (Part 11: conversation context is session-scoped, owned
 * here, in-memory).
 *
 * Fail-closed discipline (Part 21, applied to the lifecycle):
 *  - an operation naming an unknown session/turn throws — the caller never gets a silent
 *    no-op that leaves the pipeline assuming progress;
 *  - a completed turn is immutable: attaching ids to it or completing it again throws;
 *  - attaching the same id twice throws (an overwrite would silently hide a pipeline bug);
 *  - a blank utterance is refused — the utterance is the audit/summary backbone of the turn
 *    (Intent.rawUtterance and ConversationTurnSummary.utteranceSummary both derive from it).
 *
 * Deliberately in-memory and non-persistent (Part 13: short-term conversation memory is
 * session-scoped; durable stores are Sprint 5's :memory, a different module).
 *
 * @param idGenerator injectable UUID source (deterministic tests)
 * @param clock injectable time source (deterministic tests)
 */
class ConversationManager(
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    private data class TurnRecord(
        val turn: ConversationTurn,
        val utterance: String,
        val detectedLanguage: Language?,
    )

    private val lock = Any()
    private val sessionsById = LinkedHashMap<UUID, ConversationSession>()
    private val turnsById = LinkedHashMap<UUID, TurnRecord>()

    /** Creates a fresh, empty session. */
    fun createSession(): ConversationSession {
        val now = clock()
        val session = ConversationSession(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            sessionId = idGenerator(),
            startedAt = now,
            lastActivityAt = now,
            turnIds = emptyList(),
        )
        synchronized(lock) { sessionsById[session.sessionId] = session }
        return session
    }

    /** Unknown id -> `null` (fail-closed by shape; callers never receive a fabricated session). */
    fun session(sessionId: UUID): ConversationSession? =
        synchronized(lock) { sessionsById[sessionId] }

    /**
     * Opens a new turn on [sessionId]. Appends the turn to the session's turnIds and
     * refreshes lastActivityAt. Fail-closed: unknown session or blank utterance throws.
     *
     * @param language ADR-020 D1 additive channel: the register carried from the input
     *   channel (L2 voice LangID). null = no voice metadata (text input); it is NEVER
     *   coerced to EN — downstream consumers treat null as "unknown" and resolve via the
     *   §29 response-language priority chain.
     */
    fun startTurn(sessionId: UUID, utterance: String, language: Language? = null): ConversationTurn {
        require(utterance.isNotBlank()) { "startTurn: utterance must not be blank" }
        val now = clock()
        val turn: ConversationTurn
        synchronized(lock) {
            val session = sessionsById[sessionId]
                ?: throw IllegalArgumentException("startTurn: unknown session $sessionId")
            turn = ConversationTurn(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                turnId = idGenerator(),
                sessionId = sessionId,
                userRequestId = idGenerator(),
                intentId = null,
                toolCallId = null,
                aiResponseId = null,
                startedAt = now,
                completedAt = null,
                detectedLanguage = language,
            )
            turnsById[turn.turnId] = TurnRecord(turn, utterance.trim(), language)
            sessionsById[sessionId] = session.copy(
                lastActivityAt = now,
                turnIds = session.turnIds + turn.turnId,
            )
        }
        return turn
    }

    /** Unknown id -> `null`. */
    fun turn(turnId: UUID): ConversationTurn? =
        synchronized(lock) { turnsById[turnId]?.turn }

    /** Attaches the produced [Intent] id to the (open) turn. Fail-closed: see class KDoc. */
    fun attachIntent(turnId: UUID, intentId: UUID) = attach(turnId) { it.copy(intentId = intentId) }

    /** Attaches the produced [com.aurocopilot.domain.ToolCall] id to the (open) turn. */
    fun attachToolCall(turnId: UUID, toolCallId: UUID) =
        attach(turnId) { it.copy(toolCallId = toolCallId) }

    /** Attaches the AI response id to the (open) turn. */
    fun attachAiResponse(turnId: UUID, aiResponseId: UUID) =
        attach(turnId) { it.copy(aiResponseId = aiResponseId) }

    /**
     * Completes the turn (sets completedAt; one-way). Fail-closed: unknown turn or
     * already-completed turn throws.
     */
    fun completeTurn(turnId: UUID): ConversationTurn {
        synchronized(lock) {
            val record = turnsById[turnId]
                ?: throw IllegalArgumentException("completeTurn: unknown turn $turnId")
            check(!record.turn.isCompleted) {
                "completeTurn: turn $turnId is already completed (${record.turn.completedAt})"
            }
            val completed = record.turn.copy(completedAt = clock())
            turnsById[turnId] = record.copy(turn = completed)
            return completed
        }
    }

    /**
     * Summaries for the session's turns, in turn order (oldest first), so the CURRENT
     * turn's summary is the LAST element — the channel by which the current utterance
     * reaches the SLM (see [ConversationTurnSummary]). Open turns summarize as
     * [OUTCOME_OPEN], completed ones as [OUTCOME_COMPLETED].
     */
    fun summaries(sessionId: UUID, limit: Int = DEFAULT_SUMMARY_LIMIT): List<ConversationTurnSummary> {
        require(limit > 0) { "summaries: limit must be positive" }
        synchronized(lock) {
            val session = sessionsById[sessionId]
                ?: throw IllegalArgumentException("summaries: unknown session $sessionId")
            return session.turnIds.asSequence()
                .mapNotNull { turnsById[it] }
                .toList()
                .takeLast(limit)
                .map { record ->
                    ConversationTurnSummary(
                        turnId = record.turn.turnId,
                        utteranceSummary = record.utterance,
                        outcome = if (record.turn.isCompleted) OUTCOME_COMPLETED else OUTCOME_OPEN,
                        utteranceLanguage = record.detectedLanguage,
                    )
                }
        }
    }

    /** Single-turn lookup for the assembler's fail-closed current-turn check. Unknown -> `null`. */
    fun summaryFor(turnId: UUID): ConversationTurnSummary? = synchronized(lock) {
        turnsById[turnId]?.let { record ->
            ConversationTurnSummary(
                turnId = record.turn.turnId,
                utteranceSummary = record.utterance,
                outcome = if (record.turn.isCompleted) OUTCOME_COMPLETED else OUTCOME_OPEN,
                utteranceLanguage = record.detectedLanguage,
            )
        }
    }

    /** Precondition: caller holds [lock]. An id, once set, is immutable (no silent overwrite). */
    private inline fun attach(turnId: UUID, transform: (ConversationTurn) -> ConversationTurn) {
        synchronized(lock) {
            val record = turnsById[turnId]
                ?: throw IllegalArgumentException("attach: unknown turn $turnId")
            check(!record.turn.isCompleted) {
                "attach: turn $turnId is already completed — no id may be attached to it"
            }
            val updated = transform(record.turn)
            check(updated.intentId == record.turn.intentId || record.turn.intentId == null) {
                "attach: turn $turnId already has intentId ${record.turn.intentId}"
            }
            check(updated.toolCallId == record.turn.toolCallId || record.turn.toolCallId == null) {
                "attach: turn $turnId already has toolCallId ${record.turn.toolCallId}"
            }
            check(updated.aiResponseId == record.turn.aiResponseId || record.turn.aiResponseId == null) {
                "attach: turn $turnId already has aiResponseId ${record.turn.aiResponseId}"
            }
            turnsById[turnId] = record.copy(turn = updated)
        }
    }

    companion object {
        /**
         * Conversation context is trimmed to the last N turns (Part 11: "current session or
         * last N turns"; N is an MVP constant pending the Part 25 latency benchmark).
         */
        const val DEFAULT_SUMMARY_LIMIT: Int = 10

        const val OUTCOME_OPEN: String = "open"
        const val OUTCOME_COMPLETED: String = "completed"
    }
}
