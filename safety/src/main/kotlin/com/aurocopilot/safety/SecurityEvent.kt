package com.aurocopilot.safety

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant
import java.util.UUID

/**
 * Security-relevant event classes, Phase 0.5 §23 — the SEVEN auditable classes, CLOSED
 * (ADR-021 D4: no class beyond §23 is invented; §4/§26 invariant refusals that §23 does not
 * name audit under the denial family via [SecurityInvariant]). Each class maps to the
 * frozen text:
 *
 * ```text
 * policy denial            -> POLICY_DENIAL
 * permission denial        -> PERMISSION_DENIAL
 * replay rejection         -> REPLAY_REJECTED
 * malformed tool output    -> MALFORMED_TOOL_OUTPUT   (§26 row: "model output malformed -> reject")
 * verification mismatch    -> VERIFICATION_MISMATCH   (§26 row: "conflicting verification events ->
 *                                                        mark state uncertain" is reported through the
 *                                                        VerificationRecord states, not a new class)
 * model failure            -> MODEL_FAILURE
 * unexpected graph termination -> UNEXPECTED_GRAPH_TERMINATION
 * ```
 *
 * Emitter map (ADR-021 D2): REPLAY_REJECTED + POLICY_DENIAL(EXPIRED_COMMAND) from
 * `:tooling`'s CommandLifecycleTracker; MALFORMED_TOOL_OUTPUT from `:agent`'s
 * SlmOutputDecoder decode rejection; MODEL_FAILURE from VoiceTurnProcessor's
 * SlmProviderException catch; UNEXPECTED_GRAPH_TERMINATION from
 * MultiSourceAgentGraph.execute on FAILED/TIMEOUT terminals. PERMISSION_DENIAL and
 * VERIFICATION_MISMATCH have NO emitter yet — no production caller drives
 * PolicyEngine/VerificationEngine (they are test-exercised gates); their emitters attach
 * at the future executor. DESIGNED — NOT YET EMITTED, never fake-wired.
 */
enum class SecurityEventType {
    POLICY_DENIAL,
    PERMISSION_DENIAL,
    REPLAY_REJECTED,
    MALFORMED_TOOL_OUTPUT,
    VERIFICATION_MISMATCH,
    MODEL_FAILURE,
    UNEXPECTED_GRAPH_TERMINATION;
}

/**
 * Phase 0.5 §4 / §26 invariant-refusal rows that audit under the §23 denial classes but
 * carry no domain [ErrorType] at the gate where they occur (ADR-021 D4). Each entry is
 * transcribed verbatim from §4's invariant list or §26's failure table; the enum is
 * closed — no row beyond those frozen texts exists here. Rows that ARE fully expressed by
 * their [SecurityEventType] + [ErrorType] (unknown capability -> CAPABILITY_ERROR,
 * unknown permission -> PERMISSION_ERROR, invalid argument -> VALIDATION_ERROR, replay ->
 * its own event class) carry no invariant.
 *
 * Mapping:
 *  - [EXPIRED_COMMAND]       -> POLICY_DENIAL  (§4 "Expired command -> DENY")
 *  - [STALE_STATE]           -> POLICY_DENIAL  (§4/§26 "stale required state -> REFRESH/DENY")
 *  - [POLICY_ENGINE_UNAVAILABLE]     -> POLICY_DENIAL (§26 "policy engine unavailable -> fail closed")
 *  - [CAPABILITY_REGISTRY_UNAVAILABLE] -> POLICY_DENIAL (§26 "capability registry unavailable -> fail closed")
 */
enum class SecurityInvariant {
    EXPIRED_COMMAND,
    STALE_STATE,
    POLICY_ENGINE_UNAVAILABLE,
    CAPABILITY_REGISTRY_UNAVAILABLE;
}

/**
 * One auditable security event, Phase 0.5 §23. Crosses the emitter-module → `:safety`
 * boundary as a value, so ADR-015 applies: it carries [schemaVersion] and is validated at
 * construction.
 *
 * PRIVACY BY CONSTRUCTION (Phase 0.5 §22): the event has NO free-text field — only closed
 * enums, a closed domain [ErrorType], and correlation ids. Raw audio, full transcripts,
 * sensitive personal details, and location traces are structurally unrepresentable, so the
 * §22 never-log list cannot be violated by an emitter. Any future field addition must be a
 * closed type and must be audited against §22.
 *
 * @property eventId RFC 4122 id (spec §0: UUID for every *Id field).
 * @property correlationId the protected operation's id (commandId / turnId / sessionId) —
 *   the subject the event is about; null only when the emitting layer holds no id (see
 *   ADR-021 D2 notes).
 * @property errorType the closed domain error taxonomy (ErrorType), when the refusal maps
 *   onto one (e.g. MALFORMED_TOOL_OUTPUT -> VALIDATION_ERROR; MODEL_FAILURE -> the
 *   provider's own error type). null when the event class is its own taxonomy
 *   (REPLAY_REJECTED, UNEXPECTED_GRAPH_TERMINATION) or when no domain code applies.
 * @property invariant the §4/§26 invariant row, present iff [type] == POLICY_DENIAL and
 *   the denial is a lifecycle/fail-closed row (expired/stale/registry-unavailable).
 */
data class SecurityEvent(
    val schemaVersion: Int,
    val eventId: UUID,
    val type: SecurityEventType,
    val occurredAt: Instant,
    val correlationId: UUID?,
    val errorType: ErrorType?,
    val invariant: SecurityInvariant?,
) {
    init {
        requireSchemaVersion(schemaVersion)
        // The §4/§26 invariant rows audit under the POLICY_DENIAL class only (ADR-021 D4);
        // an invariant on any other class is a vocabulary violation, not a refinement.
        check(invariant == null || type == SecurityEventType.POLICY_DENIAL) {
            "SecurityEvent.invariant is only legal on POLICY_DENIAL, was: type=$type invariant=$invariant"
        }
    }

    companion object {
        /** Convenience factory for the Sprint 8 emitters (ADR-021 D2). */
        fun of(
            type: SecurityEventType,
            occurredAt: Instant,
            eventId: UUID = UUID.randomUUID(),
            correlationId: UUID? = null,
            errorType: ErrorType? = null,
            invariant: SecurityInvariant? = null,
        ): SecurityEvent =
            SecurityEvent(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                eventId = eventId,
                type = type,
                occurredAt = occurredAt,
                correlationId = correlationId,
                errorType = errorType,
                invariant = invariant,
            )
    }
}
