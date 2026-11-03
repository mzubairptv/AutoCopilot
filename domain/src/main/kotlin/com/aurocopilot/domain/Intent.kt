package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * Pre-coercion slot value, contract spec §1:
 * `EntityValue = String | Number | Boolean` — "whatever ASR/normalization produced", before
 * coercion toward the requested tool's schema. Deliberately narrower than [Value]: there is
 * no null entity (a null `Value` is a post-coercion outcome, not a raw slot).
 */
sealed interface EntityValue {
    data class StringValue(val v: String) : EntityValue
    data class NumberValue(val v: Double) : EntityValue
    data class BooleanValue(val v: Boolean) : EntityValue
}

/** Coercion from a raw slot value toward the post-coercion [Value] space (spec §1). */
fun EntityValue.toValue(): Value = when (this) {
    is EntityValue.StringValue -> Value.StringValue(v)
    is EntityValue.NumberValue -> Value.NumberValue(v)
    is EntityValue.BooleanValue -> Value.BooleanValue(v)
}

/**
 * spec §1 (`Language`, also used by §11's Transcription/SpeechOutput): Part 15's language
 * enum — closed set.
 */
enum class Language {
    EN,
    UR_SCRIPT,
    ROMAN_UR,
    MIXED;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): Language = parseClosedEnum(raw, "Language")
    }
}

/** spec §1: `enum AmbiguityState { UNRESOLVED, RESOLVED, NEEDS_CLARIFICATION }` — closed set. */
enum class AmbiguityState {
    UNRESOLVED,
    RESOLVED,
    NEEDS_CLARIFICATION;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): AmbiguityState = parseClosedEnum(raw, "AmbiguityState")
    }
}

/** spec §1: `enum ResponseMode { CONFIRM_RESULT, SILENT, ASK_CLARIFICATION }` — closed set. */
enum class ResponseMode {
    CONFIRM_RESULT,
    SILENT,
    ASK_CLARIFICATION;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): ResponseMode = parseClosedEnum(raw, "ResponseMode")
    }
}

/**
 * spec §1: `enum IntentState { UNPARSED, PARSED, AMBIGUOUS, RESOLVED, VALID, INVALID,
 * REJECTED }` — "Phase 0.3 §7.2, pinned in order". The listed order is the lifecycle order;
 * the exact transition graph is not drawn anywhere in the spec, so [Intent.transitionTo]
 * enforces forward-only movement through that pinned order (an interpretation — flagged in
 * the Sprint 2 notes): parsing precedes ambiguity/resolution, and VALID / INVALID / REJECTED
 * are terminal. Boundary rule (spec §1): an Intent in any state other than VALID may not be
 * handed to L5 Tool/Action.
 */
enum class IntentState {
    UNPARSED,
    PARSED,
    AMBIGUOUS,
    RESOLVED,
    VALID,
    INVALID,
    REJECTED;

    val isTerminal: Boolean
        get() = this in TERMINAL_STATES

    companion object {
        val TERMINAL_STATES: Set<IntentState> = setOf(VALID, INVALID, REJECTED)

        /** Forward-only transitions through the pinned order (see class KDoc). */
        val LEGAL_TRANSITIONS: Map<IntentState, Set<IntentState>> = mapOf(
            UNPARSED to setOf(PARSED),
            PARSED to setOf(AMBIGUOUS, RESOLVED, VALID, INVALID, REJECTED),
            AMBIGUOUS to setOf(RESOLVED),
            RESOLVED to setOf(VALID, INVALID, REJECTED),
            VALID to emptySet(),
            INVALID to emptySet(),
            REJECTED to emptySet(),
        )

        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): IntentState = parseClosedEnum(raw, "IntentState")
    }
}

/**
 * Intent, contract spec §1 (pins Phase 0.3 §7's conceptual JSON sketch; field names are that
 * sketch's field names, typed — nothing renamed).
 *
 * @property schemaVersion wire-contract version (ADR-015)
 * @property intentId RFC 4122 id
 * @property turnId FK to ConversationTurn (Part 12)
 * @property userRequestId FK to UserRequest (Phase 0.2 Part 3)
 * @property intent e.g. "set_hvac_temperature" — must match a Tool's declared intent name
 * @property target capability-category hint, e.g. "HVAC" — used by the coarse sketch, not
 *   authoritative
 * @property entities raw slot extraction, pre-binding (ADR-016 tagged-union shape)
 * @property arguments slot values coerced toward the requested tool's schema — STILL
 *   UNTRUSTED; the L5 schema validation step is what turns these into a [ToolCall]
 * @property contextRequirements capability/context keys the SLM says it used — advisory;
 *   L6 does not trust this list for authorization
 * @property requestedTool null if no tool matched — see IntentState.REJECTED
 * @property confidence model self-reported, [0.0, 1.0] — advisory only, never a policy input. On an intent
 *   a deterministic rule built (ADR-127) it is a named constant, not a probability. ADR-129: L3 may read a
 *   CALIBRATED form of it, only to stop a call; L5 and L6 still never read it.
 * @property rawUtterance for audit/debug, and since ADR-093 also a fail-closed veto input to the
 *   write-grounding gate. Despite the name it holds the NORMALIZED text on both input paths (ADR-125).
 * @property state advanced only through [transitionTo]
 */
data class Intent(
    val schemaVersion: Int,
    val intentId: UUID,
    val turnId: UUID,
    val userRequestId: UUID,
    val intent: String,
    val target: String,
    val entities: Map<String, EntityValue>,
    val arguments: Map<String, Value>,
    val contextRequirements: List<String>,
    val requestedTool: String?,
    val confidence: Float,
    val ambiguityState: AmbiguityState,
    val responseMode: ResponseMode,
    val rawUtterance: String,
    val language: Language,
    val state: IntentState,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(intent.isNotBlank()) { "Intent.intent must not be blank" }
        require(rawUtterance.isNotBlank()) { "Intent.rawUtterance must not be blank" }
        require(confidence in 0.0f..1.0f) {
            "Intent.confidence must be in [0.0, 1.0] (contract spec §1), was: $confidence"
        }
    }

    /**
     * Forward-only state transition through the pinned IntentState order (see [IntentState]).
     * Any transition outside the graph is REJECTED (thrown) — never coerced onto a default
     * state (spec §0 closed-set discipline applied to the lifecycle).
     */
    fun transitionTo(newState: IntentState): Intent {
        val legalTargets = IntentState.LEGAL_TRANSITIONS[state]
            ?: throw IllegalStateException(
                "No outgoing transitions from terminal intent state $state (spec §1 pinned order)"
            )
        check(newState in legalTargets) {
            "Illegal intent transition $state -> $newState (spec §1 pinned order); " +
                "legal targets: $legalTargets"
        }
        return copy(state = newState)
    }
}

/**
 * Zone scoping for the catalog's optional `zone` parameter (contract spec §3.1:
 * `zone: enum(VehicleZone, optional)`).
 *
 * Member values pinned by ADR-018 D1: the closed set { DRIVER, FRONT_PASSENGER, ALL },
 * closed-enum parsed (unknown values rejected, never coerced — spec §0). Adding a zone
 * (e.g. rear zones once AAOS areaIds are mapped in Sprint 3) is a contract-spec revision
 * with its own ACR, never a silent enum extension.
 */
enum class VehicleZone(val wire: String) {
    DRIVER("DRIVER"),
    FRONT_PASSENGER("FRONT_PASSENGER"),
    ALL("ALL");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): VehicleZone =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown VehicleZone '$raw' — closed set, refusing to coerce"
                )
    }
}
