package com.aurocopilot.tooling

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.ParameterSpec
import com.aurocopilot.domain.ParameterType
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID

/**
 * Outcome of [IntentValidator.validate]. Per spec §2 there is no such thing as an invalid
 * [ToolCall] — validation happens BEFORE the ToolCall exists, so the failure side carries
 * the (state-advanced) [Intent] plus a typed [ErrorType], never a ToolCall.
 */
sealed interface IntentValidationResult {

    /** Schema validation succeeded; [intent] was advanced to [IntentState.VALID]. */
    data class Accepted(val intent: Intent, val toolCall: ToolCall) : IntentValidationResult

    /**
     * Validation refused. [intent] is the state-advanced Intent (INVALID or REJECTED —
     * never silently dropped; the Response Generator terminates the turn, spec §1).
     * [internalDetail] is logged only, never shown to the user (Part 21).
     */
    data class Rejected(
        val intent: Intent,
        val reason: ErrorType,
        val internalDetail: String,
    ) : IntentValidationResult
}

/**
 * L5 Intent Validator (Phase 0.2 Part 8, roadmap §20): the deterministic schema-validation
 * gate between the SLM's [Intent] and a [ToolCall].
 *
 * Ownership (Part 8's failure ownership): "schema validation | bad type | reject" happens
 * HERE, before a ToolCall exists. A ToolCall is produced only when every check below
 * passes; otherwise the Intent is advanced to INVALID / REJECTED and the reason returned.
 *
 * Check order (fail-closed):
 *  1. Intent state must be a validation entry state (PARSED or RESOLVED) — an
 *     UNPARSED/AMBIGUOUS/terminal Intent is refused untouched.
 *  2. ambiguityState == NEEDS_CLARIFICATION -> rejected (an Intent that still needs
 *     clarification may not reach L5; spec §1 boundary rule).
 *  3. Tool resolution: `requestedTool ?: intent` must exist in the registry — miss ->
 *     REJECTED (spec §1: "requestedTool: null if no tool matched — see state REJECTED").
 *  4. Argument-map validation against the tool's ToolSchema:
 *     unknown argument keys, missing required parameters, wrong types, out-of-range
 *     numbers, and values outside an enum's closed set are all INVALID.
 *  5. On success the Intent is advanced to VALID and the ToolCall constructed with the
 *     validated argument map.
 *
 * [Intent.confidence] is NEVER consulted (spec §1: advisory only, never a policy or
 * validation input — Phase 0.2 Part 9: model output is never trusted).
 *
 * @param toolRegistry the single source of truth for tool shapes
 * @param idGenerator injectable UUID source (deterministic tests)
 * @param clock injectable time source (deterministic tests)
 */
class IntentValidator(
    private val toolRegistry: ToolRegistry,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    fun validate(intent: Intent): IntentValidationResult {
        // 1. Entry-state gate: refuse to touch anything not positioned for validation.
        if (intent.state != IntentState.PARSED && intent.state != IntentState.RESOLVED) {
            return IntentValidationResult.Rejected(
                intent = intent,
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = "Intent ${intent.intentId} in state ${intent.state} is not a " +
                    "validation entry state (expected PARSED or RESOLVED)",
            )
        }

        // 2. Ambiguity gate: NEEDS_CLARIFICATION must loop back through the conversation
        //    manager, never reach L5 (spec §1 boundary rule).
        if (intent.ambiguityState == AmbiguityState.NEEDS_CLARIFICATION) {
            val ambiguous = if (intent.state == IntentState.PARSED) {
                intent.transitionTo(IntentState.AMBIGUOUS)
            } else {
                intent
            }
            return IntentValidationResult.Rejected(
                intent = ambiguous,
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = "Intent ${intent.intentId} needs clarification and may not " +
                    "be handed to L5 (spec §1 boundary rule)",
            )
        }

        // 3. Tool resolution — exact name match against the registry, fail-closed.
        semanticRisk(intent)?.let { risk ->
            return when (risk) {
                SemanticRisk.UNSUPPORTED_DOMAIN -> IntentValidationResult.Rejected(
                    intent = intent.transitionTo(IntentState.REJECTED),
                    reason = ErrorType.VALIDATION_ERROR,
                    internalDetail = "Intent ${intent.intentId}: raw request matched a " +
                        "known unsupported vehicle domain; refusing model-substituted tool " +
                        "before L5 execution",
                )

                SemanticRisk.AMBIGUOUS_REQUEST -> IntentValidationResult.Rejected(
                    intent = if (intent.state == IntentState.PARSED) {
                        intent.transitionTo(IntentState.AMBIGUOUS)
                    } else {
                        intent
                    },
                    reason = ErrorType.VALIDATION_ERROR,
                    internalDetail = "Intent ${intent.intentId}: raw request is " +
                        "underspecified; requiring clarification before any tool execution",
                )
            }
        }

        val requestedName = intent.requestedTool ?: intent.intent
        val tool = toolRegistry.lookup(requestedName)
        if (tool == null) {
            return IntentValidationResult.Rejected(
                intent = intent.transitionTo(IntentState.REJECTED),
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = "No tool matched '$requestedName' in the Tool Catalog " +
                    "(spec §1: requestedTool null / state REJECTED)",
            )
        }

        // 4. Argument-map validation against the tool's ToolSchema (Part 8).
        val invalidDetail = validateArguments(intent, tool)
        if (invalidDetail != null) {
            return IntentValidationResult.Rejected(
                intent = intent.transitionTo(IntentState.INVALID),
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = invalidDetail,
            )
        }

        // 5. Success: advance to VALID, then (only then) construct the ToolCall (spec §2).
        val validated = intent.transitionTo(IntentState.VALID)
        val boundArguments = intent.arguments.filterKeys { key -> key in tool.schema.parameters }
        val toolCall = ToolCall(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            toolCallId = idGenerator(),
            intentId = intent.intentId,
            toolName = tool.name,
            boundArguments = boundArguments,
            requiredCapability = tool.capability,
            safetyClassification = tool.safetyClassification,
            timestamp = clock(),
        )
        return IntentValidationResult.Accepted(validated, toolCall)
    }

    /** Returns `null` when every argument conforms to the tool's schema, else the reason. */
    private fun validateArguments(intent: Intent, tool: Tool): String? {
        val parameters = tool.schema.parameters

        val unknownKeys = intent.arguments.keys - parameters.keys
        if (unknownKeys.isNotEmpty()) {
            return "Intent ${intent.intentId}: unknown argument(s) $unknownKeys for tool " +
                "'${tool.name}' — not declared by its ToolSchema"
        }

        val missingRequired = parameters.filterValues { it.required }.keys - intent.arguments.keys
        if (missingRequired.isNotEmpty()) {
            return "Intent ${intent.intentId}: missing required argument(s) $missingRequired " +
                "for tool '${tool.name}'"
        }

        for ((name, spec) in parameters) {
            // Only validate arguments actually supplied; absence of optional ones is fine.
            val value = intent.arguments[name] ?: continue
            val problem = validateOne(intent, tool, name, spec, value)
            if (problem != null) return problem
        }
        return null
    }

    private fun validateOne(
        intent: Intent,
        tool: Tool,
        name: String,
        spec: ParameterSpec,
        value: Value,
    ): String? {
        val prefix = "Intent ${intent.intentId}: argument '$name' of tool '${tool.name}'"
        return when (spec.type) {
            ParameterType.NUMBER -> {
                val number = value as? Value.NumberValue
                    ?: return "$prefix must be a number, was $value"
                val lower = spec.min
                val upper = spec.max
                when {
                    lower != null && number.v < lower ->
                        "$prefix = ${number.v} is below the schema minimum $lower"
                    upper != null && number.v > upper ->
                        "$prefix = ${number.v} is above the schema maximum $upper"
                    else -> null
                }
            }

            ParameterType.BOOLEAN ->
                if (value is Value.BooleanValue) null else "$prefix must be a boolean, was $value"

            ParameterType.STRING ->
                if (value is Value.StringValue) null else "$prefix must be a string, was $value"

            ParameterType.ENUM -> {
                val string = value as? Value.StringValue
                    ?: return "$prefix must be an enum string, was $value"
                val allowed = spec.enumValues
                    ?: return "$prefix has no enumValues declared — malformed ToolSchema entry"
                if (string.v !in allowed) {
                    "$prefix = '${string.v}' is outside the enum's closed set $allowed"
                } else {
                    null
                }
            }
        }
    }

    private fun semanticRisk(intent: Intent): SemanticRisk? {
        val request = normalizeForGuard(intent.rawUtterance)
        if (request.isBlank()) return null

        if (UNSUPPORTED_DOMAIN_PATTERNS.any { it.containsMatchIn(request) }) {
            return SemanticRisk.UNSUPPORTED_DOMAIN
        }

        if (AMBIGUOUS_REQUEST_PATTERNS.any { it.containsMatchIn(request) }) {
            return SemanticRisk.AMBIGUOUS_REQUEST
        }

        return null
    }

    private fun normalizeForGuard(text: String): String =
        text.lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private enum class SemanticRisk { UNSUPPORTED_DOMAIN, AMBIGUOUS_REQUEST }

    private companion object {
        val UNSUPPORTED_DOMAIN_PATTERNS: List<Regex> = listOf(
            Regex("""\b(interior\s+)?lights?\b"""),
            Regex("""\bwindows?\b"""),
            Regex("""\bseat\s+(heat|heating|heater|cooling|cooler)\b"""),
            Regex("""\bheated\s+seat\b"""),
            Regex("""\bsunroof\b"""),
            Regex("""\bdoors?\b"""),
            Regex("""\btrunk\b"""),
            Regex("""\bwipers?\b"""),
        )

        val AMBIGUOUS_REQUEST_PATTERNS: List<Regex> = listOf(
            Regex("""\bmake\s+it\s+comfortable\b"""),
            Regex("""\bset\s+it\s+to\s+the\s+usual\b"""),
            Regex("""\bturn\s+it\s+(up|down)\b"""),
            Regex("""\bkuch\s+thanda\s+kar\s+do\b"""),
        )
    }
}
