package com.aurocopilot.agent.slm

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.IntentValidator
import com.aurocopilot.tooling.ToolRegistry
import java.time.Instant
import java.util.UUID

/**
 * Structured generation (roadmap §22): the L3-side chain "SLM text -> validated
 * Intent/ToolCall via the existing Sprint 2 validators". Composes
 * [SlmOutputDecoder] (text -> PARSED intent / REJECTED intent) with the L5
 * [IntentValidator] (schema validation; the ONLY thing that produces a ToolCall, spec §2).
 *
 * Failure topology (fail-closed, per the ADR-018 D6 intent graph):
 *  - malformed model output (decode refusal) -> [IntentValidationResult.Rejected] with
 *    [ErrorType.AI_ERROR] and the decode detail; the Intent is REJECTED (terminal);
 *  - a well-formed proposal naming an unregistered tool -> Rejected / VALIDATION_ERROR,
 *    Intent REJECTED (spec §1);
 *  - a well-formed proposal with out-of-range / mistyped / unknown-key arguments ->
 *    Rejected / VALIDATION_ERROR, Intent INVALID (spec §1, Part 8 "schema validation |
 *    bad type | reject");
 *  - NEEDS_CLARIFICATION proposals are routed back through the conversation manager as
 *    AMBIGUOUS — never handed to L5 (spec §1 boundary rule).
 *
 * No prompt trick is a correctness mechanism: schema validation is the gate.
 *
 * @param toolRegistry the single source of truth for tool shapes (L5)
 * @param idGenerator injectable UUID source (deterministic tests)
 * @param clock injectable time source (deterministic tests)
 */
class StructuredGenerationParser(
    toolRegistry: ToolRegistry,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    private val decoder = SlmOutputDecoder(idGenerator, clock)
    private val validator = IntentValidator(toolRegistry, idGenerator, clock)

    /** Full chain: decode + validate. Returns the validated (or rejected) result. */
    fun parseAndValidate(rawModelText: String, prompt: ContextPack): IntentValidationResult {
        val decoded = decoder.decode(rawModelText, prompt)
        decoded.decodeFailureDetail?.let { detail ->
            return IntentValidationResult.Rejected(
                intent = decoded.intent,
                reason = ErrorType.AI_ERROR,
                internalDetail = detail,
            )
        }
        return validator.validate(decoded.intent)
    }

    /** Decode only (the port-shaped half of the chain) — provider behavior reference. */
    fun decodeIntent(rawModelText: String, prompt: ContextPack): Intent =
        decoder.decode(rawModelText, prompt).intent

    /**
     * Validate only (the L5 half of the chain) — usable on any PARSED intent. [steppedValue]: ACR-R1, the relative
     * leg's step from the vehicle's reading ([com.aurocopilot.tooling.IntentValidator.validate]); null everywhere else.
     */
    fun validate(intent: Intent, steppedValue: Double? = null): IntentValidationResult =
        validator.validate(intent, steppedValue)
}
