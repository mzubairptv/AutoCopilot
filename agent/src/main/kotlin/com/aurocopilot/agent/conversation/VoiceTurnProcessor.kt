package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.agent.slm.LocalModelProvider
import com.aurocopilot.agent.slm.SlmProviderException
import com.aurocopilot.domain.Language
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandResult
import java.util.UUID

/**
 * The Sprint 6 L3 reply leg (ADR-020 D2, Option A): the narrow turn-level entry that `:voice`
 * (L2) depends on per Phase 0.2 Part 27 (":voice — L2, depends on :agent's turn API only").
 * This class is that turn API for spoken turns: it owns the session/turn lifecycle, runs the
 * L3 pipeline (normalize → turn → context assembly → local model → decode → respond), and
 * returns a [TurnResponse] — never a :voice type and never an execution claim.
 *
 * Pipeline per Phase 0.2 Part 15 / Phase 0.3 §24 (ASR → LangID → **normalization** → SLM;
 * ADR-009: normalization is a separate L3 stage, placed here at L3 entry):
 *
 * ```text
 * process(session, text, confidence, language)
 *   ├─ confidence < [minAsrConfidence]      → repeatRequest  (§30) — NO turn is opened (no
 *   │                                          user request was actually captured)
 *   ├─ delegate != null (Sprint 13, ADR-026 — the PRODUCTION path):
 *   │    [CommandTurnProcessor].process(session, text, language)
 *   │    (normalize → startTurn → assemble → model → decode+validate →
 *   │     policy → authorize → execute → observe → verify → deterministic reply)
 *   └─ delegate == null (Sprint-6 reply leg, kept for reply-only test rungs):
 *      ├─ TextNormalizer.normalize(text)       → canonical utterance (ADR-009 / §24–§27)
 *      ├─ ConversationManager.startTurn(+language) (ADR-020 D1 additive channel)
 *      ├─ ContextAssembler.assemble(session, turn, normalized)  (spec §9 pack; vehicle read is
 *      │                                          whole-snapshot fail-closed per ADR-019 D2)
 *      ├─ LocalModelProvider.generate(pack)    → Intent (untrusted model output)
 *      ├─ ConversationManager.attachIntent / completeTurn
 *      └─ TurnResponder.respondTo(intent, language)  → TurnResponse (deterministic, §30 families)
 *
 * Fail-closed notes:
 *  - a provider-level failure (engine/script absent) falls back to the §30 deterministic
 *    "not understood / repeat" reply instead of throwing into the voice loop;
 *  - the responder can never produce success wording (roadmap §30.6) — see [TurnResponder];
 *  - the normalized text is what the turn records and what reaches the model, and it is what
 *    the responder's deterministic restatement echoes.
 *
 * Construction requires the same injected ports the rest of L3 uses (vehicle port + capability
 * registry via [ContextAssembler], a [LocalModelProvider]) — Sprint 6 has no composition root
 * yet (:app), so the concrete adapter comes from the caller, exactly as Sprint 4/5 components
 * are constructed with test fakes until the app wiring exists.
 *
 * Sprint 8 (roadmap §26, ADR-021 D2): a provider-level failure (the §30 "SLM failure" row,
 * surfaced here as [SlmProviderException]) is audited as §23 MODEL_FAILURE with the turnId as
 * correlationId and the provider's own closed error type. The audit parameter is OPTIONAL
 * (null = no-op); behavior is unchanged.
 *
 * Sprint 13 (ADR-026): with a [delegate] bound, a voice turn is DELEGATED to the production
 * orchestrator ([CommandTurnProcessor]) — the same composed instance the text channel uses —
 * so spoken commands get the full freeze-§8 chain and verification-gated wording, exactly
 * like text turns. Delegation happens AFTER the ASR-confidence gate: the voice-specific L2
 * concern (was anything actually captured?) stays here and opens no turn; everything past
 * the gate is channel-agnostic L3. The delegate re-normalizes the raw transcript
 * ([TextNormalizer] rules are idempotent), so there is exactly ONE turn, ONE normalization
 * pipeline, and ONE execution chain. No new module edge (both processors live in `:agent`);
 * `:voice`'s dependency surface and this class's public API are unchanged (ADR-020 D2 holds).
 */
class VoiceTurnProcessor(
    private val conversationManager: ConversationManager,
    private val assembler: ContextAssembler,
    private val model: LocalModelProvider,
    private val responder: TurnResponder,
    private val normalizer: TextNormalizer = TextNormalizer(),
    private val minAsrConfidence: Float = DEFAULT_MIN_ASR_CONFIDENCE,
    private val audit: SecurityAuditLog? = null,
    /**
     * Sprint 13 (ADR-026): the production executor-chain orchestrator to delegate voice
     * turns to. Null keeps the Sprint-6 reply leg (normalize → … → respond, NO execution) —
     * which reply-only test rungs construct without the executor; the composed graph binds
     * the same [CommandTurnProcessor] instance the text channel uses.
     */
    private val delegate: CommandTurnProcessor? = null,
) {

    /** Opens a fresh conversation session for a voice interaction. */
    fun openSession(): UUID = conversationManager.createSession().sessionId

    /** A convenience alias matching the L2 module's vocabulary. */
    fun newSession(): UUID = openSession()

    /**
     * Sprint 14 (ADR-027 D3): the §13.2 confirmation answer, spoken. The SAME ASR-confidence
     * gate applies first — a mis-heard answer must never confirm a vehicle command — then
     * the delegate's deterministic confirmation entry (closed-set classification, registry
     * consume, full-chain re-drive). No confirmation logic lives here; this is the passthrough
     * that lets a voice L1 surface carry the pending form from a [VoiceTurnOutcome] back in.
     */
    fun processConfirmation(
        sessionId: UUID,
        text: String,
        confidence: Float?,
        pending: com.aurocopilot.agent.conversation.PendingConfirmation,
        language: Language? = null,
    ): VoiceTurnOutcome {
        require(confidence == null || confidence in 0.0f..1.0f) { "processConfirmation: confidence must be null or in [0.0, 1.0], was: $confidence" }
        val productionDelegate = requireNotNull(delegate) {
            "VoiceTurnProcessor: processConfirmation with no delegate — confirmations are a " +
                "production-orchestrator capability (fail closed)"
        }
        // ACR-S1: a reported score below the gate asks for a repeat; NO score is "not measured" — the
        // driver was heard, so it is not a repeat request (it just can never waive anything).
        if (confidence != null && confidence < minAsrConfidence) {
            return VoiceTurnOutcome(turnId = null, response = responder.repeatRequest(language))
        }
        val outcome = productionDelegate.processConfirmation(sessionId, text, pending, language, TurnChannel.VOICE)
        return VoiceTurnOutcome(
            turnId = outcome.turnId,
            response = outcome.response,
            result = outcome.result,
            pendingConfirmation = outcome.pendingConfirmation,
            decidedBy = outcome.decidedBy,
        )
    }

    /**
     * Processes one captured utterance and returns the deterministic reply. [turnId] is null
     * only for the repeat-request path (no turn was opened because no request was captured).
     */
    fun process(
        sessionId: UUID,
        text: String,
        confidence: Float?,
        language: Language?,
        /**
         * ACR-S1 (ADR-117): the recognizer's measured spoken-write gate for this language, or null
         * (uncalibrated). Only `confidence >= calibratedWriteGate` waives the ADR-112 confirmation.
         */
        calibratedWriteGate: Float? = null,
    ): VoiceTurnOutcome {
        require(confidence == null || confidence in 0.0f..1.0f) { "process: confidence must be null or in [0.0, 1.0], was: $confidence" }

        if (confidence != null && confidence < minAsrConfidence) {
            // §30 "low ASR confidence → request repetition"; Part 14: thresholds tuned
            // conservatively (favor asking over guessing). No turn — nothing was understood.
            return VoiceTurnOutcome(turnId = null, response = responder.repeatRequest(language))
        }

        // Sprint 13 (ADR-026): past the voice-specific gate, the turn is channel-agnostic —
        // hand it to the production orchestrator (full freeze-§8 chain, verification-gated
        // wording, §23 audits). The ASR transcript enters as the raw utterance; the delegate
        // owns normalization (idempotent), the turn lifecycle, and the outcome.
        val productionDelegate = delegate
        if (productionDelegate != null) {
            // ACR-S1: a spoken write confirms (ADR-112) unless a CALIBRATED confidence clears its
            // measured gate; an unreported or uncalibrated score never waives it.
            val waived = calibratedWriteGate != null && confidence != null && confidence >= calibratedWriteGate
            val outcome = productionDelegate.process(
                sessionId,
                text,
                language,
                TurnChannel.VOICE,
                confirmSpokenWrites = !waived,
            )
            return VoiceTurnOutcome(
                decidedBy = outcome.decidedBy,
                turnId = outcome.turnId,
                response = outcome.response,
                result = outcome.result,
                pendingConfirmation = outcome.pendingConfirmation,
                knowledge = outcome.knowledge,
            )
        }

        val normalized = normalizer.normalize(text).text
        val turn = conversationManager.startTurn(sessionId, normalized, language)
        return try {
            val pack = assembler.assemble(sessionId, turn.turnId, normalized)
            val intent = model.generate(pack)
            conversationManager.attachIntent(turn.turnId, intent.intentId)
            val response = responder.respondTo(intent, language)
            conversationManager.completeTurn(turn.turnId)
            VoiceTurnOutcome(turnId = turn.turnId, response = response)
        } catch (e: SlmProviderException) {
            // §30 "SLM failure → deterministic fallback where possible": the turn is completed
            // so the lifecycle never leaks an open turn, and the user gets the deterministic
            // not-understood reply (an engine failure is not an audio-capture problem — the
            // repeat-request family belongs to low ASR confidence, not to model failure).
            // §23 MODEL_FAILURE audit (ADR-021 D2): the provider's closed error type is the
            // event's errorType; the free-text internalDetail stays on the exception.
            audit?.record(
                SecurityEvent.of(
                    type = SecurityEventType.MODEL_FAILURE,
                    occurredAt = java.time.Instant.now(),
                    correlationId = turn.turnId,
                    errorType = e.error.type,
                )
            )
            conversationManager.completeTurn(turn.turnId)
            VoiceTurnOutcome(turnId = turn.turnId, response = responder.notUnderstood(language))
        }
    }

    companion object {
        /**
         * Part 14: VAD/ASR confidence thresholds are conservative-tuning parameters, OPEN —
         * REQUIRES BENCHMARK (Phase 0.6); this MVP placeholder is a constant seam, not a
         * frozen value.
         */
        const val DEFAULT_MIN_ASR_CONFIDENCE: Float = 0.5f
    }
}

/**
 * Result of one voice turn through [VoiceTurnProcessor]. [turnId] is null on the
 * repeat-request path (no turn was opened). The response is register-adaptive reply text
 * (ADR-020 D1/D2); `:voice` maps it onto the spec §11 `SpeechOutput` at the L2 boundary.
 *
 * Sprint 13 (ADR-026): [result] carries the delegate's typed [CommandResult] when the turn
 * ran through the executor chain (null on the legacy reply leg and on the repeat-request
 * path). [CommandResult.Verified] is the only outcome whose record licenses success wording
 * (ADR-022 D4) — an L1 surface may use it exactly like the text channel's outcome field.
 * The field is ADDITIVE with a default, so `:voice` and existing constructions are
 * source-compatible.
 */
data class VoiceTurnOutcome(
    val turnId: UUID?,
    val response: TurnResponse,
    val result: CommandResult? = null,
    /** Sprint 14 (ADR-027): non-null when the turn ended §13.2 confirmation-pending. */
    val pendingConfirmation: com.aurocopilot.agent.conversation.PendingConfirmation? = null,
    /**
     * ADR-075 limit closed: the knowledge answer a spoken turn produced (null when it produced
     * none), carried exactly as the text channel's outcome carries it, so a spoken answer is
     * cited on screen like a typed one. Additive with a default.
     */
    val knowledge: KnowledgeTurnAnswer? = null,
    /** ADR-127: who decided the delegated turn, as the text channel's outcome says. Null when none ran. */
    val decidedBy: TurnDecider? = null,
)
