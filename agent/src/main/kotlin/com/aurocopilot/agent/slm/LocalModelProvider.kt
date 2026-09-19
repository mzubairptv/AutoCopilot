package com.aurocopilot.agent.slm

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.ToolSchema
import kotlinx.coroutines.flow.Flow

/**
 * The SLM provider port — contract spec §12 "Provider Contracts", pinned verbatim from
 * Phase 0.2 Part 24 (ADR-006 provider abstraction). NOTE: the user-facing shorthand
 * "SlmProvider port" refers to THIS interface; the spec's pinned name is
 * [LocalModelProvider] and the pinned signatures below are exact.
 *
 * Boundary discipline (ADR-003 / ADR-006 / freeze principle 1):
 *  - the SLM does LANGUAGE UNDERSTANDING ONLY: it may produce a structured [Intent]
 *    candidate, never authorization, never policy, never vehicle access. Everything
 *    downstream of the provider stays deterministic (L5 Intent Validator, L6 policy);
 *  - fully local (ADR-005 / Phase 0 §20): implementations target ON-DEVICE inference only
 *    — no cloud calls anywhere in any implementation of this port;
 *  - model output is untrusted input, always (Phase 0.2 Part 9).
 *
 * PLACEMENT NOTE: the port lives in :agent (L3 model runtime, Part 27) — the only module
 * that consumes it in Sprint 4. `:domain` changes are limited to ADR-019 D1 this sprint.
 */
interface LocalModelProvider {

    /**
     * Runs the model against [prompt] and returns the extracted [Intent] candidate in
     * state PARSED (a well-formed proposal — still untrusted) or REJECTED (malformed model
     * output — fail-closed, never repaired-by-guessing; spec §1: requestedTool null with
     * state REJECTED). Implementations may throw [SlmProviderException] for provider-level
     * failures (model absent, inference engine error).
     */
    fun generate(prompt: ContextPack): Intent

    /**
     * The grammar/JSON-schema-constrained variant (Phase 0 §12 step 2): [schema] is the
     * ToolSchema the constrained decoding should shape output toward. The OUTPUT CONTRACT
     * is identical to [generate] — constrained decoding is a latency/accuracy optimization
     * of the same untrusted-text path, NEVER a correctness mechanism: the L5 schema
     * validation gate (IntentValidator) remains the only thing that turns an Intent into
     * a ToolCall.
     */
    fun generateStructured(prompt: ContextPack, schema: ToolSchema): Intent

    /** Token stream of the model's raw output for [prompt]. */
    fun streamGenerate(prompt: ContextPack): Flow<PartialToken>
}

/**
 * One streaming token. The spec §12 port names `PartialToken` without pinning its fields;
 * this minimal local shape (raw token text + stream index + finality flag) is the
 * model-runtime's own contract — flagged in the Sprint 4 notes as an unpinned shape that
 * needs a spec field definition if it ever crosses a module boundary.
 */
data class PartialToken(
    val token: String,
    val index: Int,
    val isFinal: Boolean,
    /**
     * Rung 26 (ADR-042 D3): the decoded [Intent] carried ONLY on the final token. Additive
     * with a default so existing constructions are source-compatible, `:agent`-internal
     * (the shape was already flagged as unpinned-within-module), and fail-closed in the
     * same direction as the rest of the pipeline: a stream that never terminates never
     * produces a decoded envelope, so partial text can never masquerade as a decision.
     */
    val decoded: Intent? = null,
)

/**
 * Structured provider-level failure (Part 21 pattern: a typed error carrier, never a bare
 * exception string). [error] carries the canonical [com.aurocopilot.domain.ErrorType]
 * AI_ERROR at [com.aurocopilot.domain.ErrorLayer.L3]; `internalDetail` is logged only,
 * never shown to the user.
 */
class SlmProviderException(val error: com.aurocopilot.domain.VehicleError) :
    Exception("${error.type} @${error.layer}: ${error.internalDetail}") {

    companion object {
        /** Structured AI_ERROR factory (fail-closed provider failures, e.g. model absent). */
        fun aiError(
            detail: String,
            idGenerator: () -> java.util.UUID,
            clock: () -> java.time.Instant,
        ): com.aurocopilot.domain.VehicleError =
            com.aurocopilot.domain.VehicleError(
                schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
                errorId = idGenerator(),
                type = com.aurocopilot.domain.ErrorType.AI_ERROR,
                internalDetail = detail,
                userTemplateKey = "error.ai_error",
                correlationId = null,
                layer = com.aurocopilot.domain.ErrorLayer.L3,
                timestamp = clock(),
            )

        /** Fail-closed raise: `throw SlmProviderException.raise(...)` at provider failure points. */
        fun raise(
            detail: String,
            idGenerator: () -> java.util.UUID,
            clock: () -> java.time.Instant,
        ): Nothing = throw SlmProviderException(aiError(detail, idGenerator, clock))
    }
}
