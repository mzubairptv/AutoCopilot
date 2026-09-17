package com.aurocopilot.agent.conversation

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.memory.ConversationMemoryStore
import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import java.time.Instant
import java.util.UUID

/**
 * The L3 → L4 conversation WRITE path (Sprint 21, ADR-037): after a turn completes, both
 * speakers' turns are appended to the conversation store.
 *
 * ## Why every completed turn, including refusals
 *
 * Phase 0.4 §12 exists for *continuity* — "resolve references such as 'it'", "support
 * multi-turn commands", "support clarification loops" — and those needs are not limited to
 * turns that executed. "Aur kam" ("and lower") only resolves if the turn before it was
 * recorded, and a clarification loop is by definition a run of turns the system did not
 * understand. So the recorder writes the user utterance and the assistant reply for every
 * COMPLETED turn, and the store's own retention seams (§20: conversation is
 * "limited/session oriented") are what bound the total.
 *
 * ## What it deliberately does not do
 *
 * - **It does not consult consent.** The persistence control is enforced at the storage seam
 *   ([com.aurocopilot.memory.ConsentGatedMemoryStorage]), so revocation stops the write where
 *   it would happen instead of relying on this class to remember to check. With a revoked
 *   scope the record still lands in the store's in-session working set — the conversation
 *   continues normally, it simply is not persisted (Phase 0.5 §20).
 * - **It does not produce an intent summary or entities.** §12 lists both as optional
 *   (`intent summary?`), and producing them is the intent-classification path, not a turn
 *   bookkeeping concern. [summaryFor] derives the one summary the outcome genuinely carries
 *   (a pending §13.2 confirmation names its tool); everything else stays `null` rather than
 *   being invented. Entities are an empty map for the same reason.
 * - **It does not rewrite the utterance.** The stored text is what the user said, not the
 *   normalized form: Roman-Urdu normalization is an L3 pipeline stage, and L3's own
 *   ConversationManager is what context assembly reads. L4 keeps the user's words.
 * - **It does not invent a §23 audit class for a persistence failure.** The audit vocabulary
 *   is CLOSED at seven classes (ADR-021 D4: "no class beyond §23 is invented") and none of
 *   them describes a memory write that failed. A failure is therefore DISCLOSED to the
 *   response/presentation path via [lastWriteFailure] — the pattern
 *   `RagKnowledgeSourceAdapter.lastResult` already uses for a non-fatal retrieval failure —
 *   rather than being swallowed or retro-fitted onto an unrelated security class. The
 *   presentation half is wired: `AuroCopilotGraph` exposes this recorder and the L1 shell maps
 *   [lastWriteFailure] onto `UiScreenState.memoryWriteFailure`, which renders as a "last turn was
 *   not stored" line. A field nothing reads would be a disclosure that discloses nothing.
 *
 * @param store the L4 conversation store (in-memory or durable — the recorder cannot tell,
 *   and nothing downstream branches on which is bound: freeze principle 10)
 * @param clock timestamp source for the stored records
 * @param ids id source for the stored records
 */
class ConversationRecorder(
    private val store: ConversationMemoryStore,
    private val clock: () -> Instant = { Instant.now() },
    private val ids: () -> UUID = { UUID.randomUUID() },
) {

    /** One non-fatal persistence failure, named by store-facing facts only (§22: no free text). */
    data class WriteFailure(
        val sessionId: UUID,
        val speaker: ConversationSpeaker,
        /** The exception's class name — never its message, which could carry user text. */
        val cause: String,
    )

    /**
     * The most recent failed append, or null. NOT a security event (see the class KDoc): a
     * persistence failure must not fail the turn — the command has already run and its
     * verification is the success authority — but it must not vanish either.
     */
    @Volatile
    var lastWriteFailure: WriteFailure? = null
        private set

    /**
     * Records one completed turn: the user's utterance, then the assistant's reply. Called
     * after the outcome exists, so a turn that threw mid-pipeline records nothing (there is
     * no reply to pair with the utterance, and a half-turn in memory would be worse than
     * none).
     */
    fun recordTurn(
        sessionId: UUID,
        utterance: String,
        outcome: CommandTurnOutcome,
    ) {
        val language = outcome.response.language
        append(sessionId, ConversationSpeaker.USER, utterance, language.name, intentSummary = null)
        append(
            sessionId = sessionId,
            speaker = ConversationSpeaker.ASSISTANT,
            text = outcome.response.text,
            language = language.name,
            intentSummary = summaryFor(outcome),
        )
    }

    /** The §12 `intent summary?` the turn outcome actually carries, or null. */
    private fun summaryFor(outcome: CommandTurnOutcome): String? =
        outcome.pendingConfirmation?.let { pending -> "awaiting_confirmation:${pending.toolName}" }

    private fun append(
        sessionId: UUID,
        speaker: ConversationSpeaker,
        text: String,
        language: String,
        intentSummary: String?,
    ) {
        try {
            store.append(
                ConversationRecord(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    turnId = ids(),
                    sessionId = sessionId,
                    speaker = speaker,
                    text = text,
                    intentSummary = intentSummary,
                    entities = emptyMap(),
                    language = language,
                    timestamp = clock(),
                ),
            )
        } catch (e: Exception) {
            // The turn already produced its verified outcome; a storage fault must not
            // rewrite it. Disclose instead of propagating (class KDoc).
            lastWriteFailure = WriteFailure(
                sessionId = sessionId,
                speaker = speaker,
                cause = e.javaClass.simpleName,
            )
        }
    }
}
