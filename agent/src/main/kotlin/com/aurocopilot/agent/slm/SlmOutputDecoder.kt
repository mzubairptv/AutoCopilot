package com.aurocopilot.agent.slm

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.EntityValue
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Decodes the SLM's raw text output into the [Intent] wire shape (spec §1) — the
 * "structured generation" extraction step (roadmap §22). The deterministic correctness
 * gate remains the L5 Intent Validator ([StructuredGenerationParser]); this decoder only
 * decides whether the model produced a WELL-FORMED PROPOSAL.
 *
 * Output contract (fail-closed, never repaired-by-guessing — Part 17: SLM output is
 * untrusted input):
 *  - a well-formed envelope decodes to an [Intent] in state PARSED (a proposal, still
 *    untrusted — its arguments stay unvalidated until [com.aurocopilot.tooling.IntentValidator]);
 *  - ANY malformed output — unparseable JSON, missing/blank `intent`, missing or
 *    out-of-range `confidence`, missing/unknown `language` (closed enum per spec §0),
 *    unknown `ambiguityState`/`responseMode` values, non-scalar argument values — decodes
 *    to a REJECTED intent (spec §1: requestedTool null with state REJECTED = "no tool
 *    matched"; a malformed output is by definition one whose tool name cannot be trusted,
 *    so no tool matched). The rejection reason is carried on [DecodedOutput.decodeFailureDetail]
 *    for the deterministic layer's audit; the port-level `generate()` returns only the
 *    Intent, so the reason survives only through [StructuredGenerationParser].
 *
 * Utterance attribution: [Intent.rawUtterance] and [Intent.turnId] come from the
 * [ContextPack] — the current turn's verbatim trimmed utterance is the LAST
 * ConversationTurnSummary of the pack's ConversationContext (the only in-spec channel;
 * spec §9 omits an explicit utterance field — flagged as a spec gap for a future ACR). A
 * pack with no conversation context cannot attribute model output, so decoding throws
 * [SlmProviderException] rather than fabricating an utterance.
 *
 * REJECTED-intent shape fillers (semantically inert — a terminal REJECTED intent can
 * never reach L5, spec §1 boundary rule): intent name [UNPARSED_SENTINEL] (deliberately
 * not a registered tool name), confidence 0.0 ("no confidence claimed"), Language.EN when
 * the output's own language field was the malformed part (same spirit as ADR-018 D7's
 * inert toleranceClass filler).
 *
 * Sprint 8 (roadmap §26, ADR-021 D2): every decode REJECTION (the §26 "model output
 * malformed -> reject" row) is audited as §23 MALFORMED_TOOL_OUTPUT with the turnId as
 * correlationId — the decode-failure detail this class already routed "for the
 * deterministic layer's audit" finally has its sink. The audit parameter is OPTIONAL
 * (null = no-op); decoding behavior is unchanged.
 */
class SlmOutputDecoder(
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
    private val audit: SecurityAuditLog? = null,
    /** ADR-164: the answer the bound model was trained to write. */
    private val shape: EnvelopeShape = EnvelopeShape.FULL,
) {

    /** The decode outcome: a PARSED proposal, a REJECTED intent, and the failure detail. */
    data class DecodedOutput(val intent: Intent, val decodeFailureDetail: String?)

    /**
     * The model output envelope — OUR contract with the model (not a spec-pinned wire
     * shape; documented in the Sprint 4 notes). Unknown top-level keys are tolerated
     * (model verbosity); every known field is validated below. `language` and
     * `confidence` are REQUIRED.
     */
    @Serializable
    private data class Envelope(
        val intent: String? = null,
        val target: String? = null,
        val requestedTool: String? = null,
        val confidence: Double? = null,
        val language: String? = null,
        val ambiguityState: String? = null,
        val responseMode: String? = null,
        val contextRequirements: List<String>? = null,
        val arguments: Map<String, JsonElement>? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun decode(rawModelText: String, prompt: ContextPack): DecodedOutput {
        val rawUtterance = rawUtteranceOf(prompt)
        return try {
            val envelope = json.decodeFromString<Envelope>(rawModelText)
            DecodedOutput(parsedIntent(envelope, rawUtterance, prompt), decodeFailureDetail = null)
        } catch (failure: Exception) {
            // Fail-closed: any decode refusal produces the REJECTED intent — never a
            // repaired or guessed proposal (Part 17 / spec §1). The refusal is audited as
            // §23 MALFORMED_TOOL_OUTPUT (ADR-021 D2); the free-text failure detail stays
            // on DecodedOutput for the deterministic layer and never enters the audit log
            // (Phase 0.5 §22 — the log carries no free-text carrier).
            audit?.record(
                SecurityEvent.of(
                    type = SecurityEventType.MALFORMED_TOOL_OUTPUT,
                    occurredAt = clock(),
                    eventId = idGenerator(),
                    correlationId = prompt.turnId,
                    errorType = ErrorType.VALIDATION_ERROR,
                )
            )
            DecodedOutput(
                rejectedIntent(rawUtterance, prompt),
                decodeFailureDetail =
                    "SLM output for turn ${prompt.turnId} is malformed and was rejected " +
                        "(no repair attempted): ${failure.message}",
            )
        }
    }

    private fun parsedIntent(envelope: Envelope, rawUtterance: String, prompt: ContextPack): Intent {
        val requestedTool = envelope.requestedTool?.trim()?.takeIf { it.isNotEmpty() }
        val compactState = if (shape != EnvelopeShape.COMPACT) null else AmbiguityState.fromWire(
            envelope.ambiguityState ?: throw IllegalArgumentException("envelope.ambiguityState is required in the compact envelope"),
        )
        val intentName = compactState?.let { EnvelopeShape.intentName(requestedTool, it) } ?: envelope.intent?.trim().orEmpty()
        if (intentName.isEmpty()) {
            throw IllegalArgumentException("envelope.intent is missing or blank")
        }
        val confidence = envelope.confidence
            ?: throw IllegalArgumentException("envelope.confidence is required")
        if (confidence !in 0.0..1.0) {
            throw IllegalArgumentException("envelope.confidence $confidence outside [0.0, 1.0]")
        }
        val languageRaw = envelope.language
            ?: throw IllegalArgumentException("envelope.language is required")
        val language = Language.fromWire(languageRaw) // unknown -> rejected (closed enum, spec §0)
        val ambiguity = envelope.ambiguityState?.let { AmbiguityState.fromWire(it) }
            ?: AmbiguityState.RESOLVED
        val responseMode = compactState?.let { EnvelopeShape.responseMode(requestedTool, it) }
            ?: envelope.responseMode?.let { ResponseMode.fromWire(it) }
            ?: ResponseMode.CONFIRM_RESULT
        val arguments: Map<String, Value> =
            envelope.arguments?.mapValues { (_, element) -> element.toValue() } ?: emptyMap()

        return Intent(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            intentId = idGenerator(),
            turnId = prompt.turnId,
            // ContextPack carries no userRequestId (spec §9) — the SLM proposal gets its
            // own id; the conversation manager's turn userRequestId remains the
            // conversation-level anchor (interpretation documented in the Sprint 4 notes).
            userRequestId = idGenerator(),
            intent = intentName,
            target = envelope.target?.trim().orEmpty(),
            entities = arguments.mapNotNull { (key, value) ->
                value.toEntityValue()?.let { key to it }
            }.toMap(),
            arguments = arguments,
            contextRequirements = envelope.contextRequirements.orEmpty(),
            requestedTool = requestedTool,
            confidence = confidence.toFloat(),
            ambiguityState = ambiguity,
            responseMode = responseMode,
            rawUtterance = rawUtterance,
            language = language,
            state = IntentState.PARSED,
            timestamp = clock(),
        )
    }

    private fun rejectedIntent(rawUtterance: String, prompt: ContextPack): Intent =
        Intent(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            intentId = idGenerator(),
            turnId = prompt.turnId,
            userRequestId = idGenerator(),
            intent = UNPARSED_SENTINEL,
            target = "",
            entities = emptyMap(),
            arguments = emptyMap(),
            contextRequirements = emptyList(),
            requestedTool = null,
            confidence = 0.0f,
            ambiguityState = AmbiguityState.RESOLVED,
            responseMode = ResponseMode.CONFIRM_RESULT,
            rawUtterance = rawUtterance,
            language = Language.EN, // inert filler on a terminal REJECTED intent (see KDoc)
            state = IntentState.UNPARSED,
            timestamp = clock(),
        ).transitionToRejected()

    /** UNPARSED -> PARSED -> REJECTED, through the pinned ADR-018 D6 graph edges only. */
    private fun Intent.transitionToRejected(): Intent =
        transitionTo(IntentState.PARSED).transitionTo(IntentState.REJECTED)

    private fun rawUtteranceOf(prompt: ContextPack): String {
        val summary = prompt.conversationContext?.turns?.lastOrNull()?.utteranceSummary
        if (summary.isNullOrBlank()) {
            SlmProviderException.raise(
                "ContextPack ${prompt.turnId} carries no current-turn utterance " +
                    "(last ConversationTurnSummary) — model output cannot be attributed; " +
                    "refusing to fabricate one",
                idGenerator,
                clock,
            )
        }
        return summary
    }

    /** JSON scalar -> [Value]; arrays/objects are malformed (no coercion). */
    private fun JsonElement.toValue(): Value = when (this) {
        is JsonNull -> Value.NullValue
        is JsonPrimitive ->
            when {
                booleanOrNull != null -> Value.BooleanValue(booleanOrNull!!)
                doubleOrNull != null -> Value.NumberValue(doubleOrNull!!)
                isString -> Value.StringValue(content)
                else -> throw IllegalArgumentException(
                    "argument value '$content' is not a JSON scalar (string|number|boolean|null)"
                )
            }
        else -> throw IllegalArgumentException("argument value is a JSON array/object, not a scalar")
    }

    private fun Value.toEntityValue(): EntityValue? = when (this) {
        is Value.StringValue -> EntityValue.StringValue(v)
        is Value.NumberValue -> EntityValue.NumberValue(v)
        is Value.BooleanValue -> EntityValue.BooleanValue(v)
        // spec §1: EntityValue has no null member (a null Value is a post-coercion
        // outcome, not a raw slot) — a null argument carries no entity entry.
        Value.NullValue -> null
    }

    companion object {
        /**
         * Intent name recorded on a REJECTED decode. Deliberately NOT a registered tool
         * name; the L5 validator would reject it too if it were ever reached (it cannot
         * be — REJECTED is terminal).
         */
        const val UNPARSED_SENTINEL: String = "unparsed"
    }
}
