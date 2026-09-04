package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * Verification contract states, spec §8: closed set
 * `PENDING, OBSERVING, MATCHED, CLOSE_MATCH, TIMEOUT, MISMATCH, STALE, UNKNOWN`.
 *
 * Success-wording rule (spec §8, Phase 0.5 §4): only [MATCHED] and [CLOSE_MATCH] license a
 * success statement — see [licensesSuccessClaim]. CLOSE_MATCH exists as a distinct state so
 * "on, but couldn't confirm the exact value" (Phase 0.3 §15.5) has a typed home; it must be
 * worded as a caveat, never as unqualified success.
 */
enum class VerificationState {
    PENDING,
    OBSERVING,
    MATCHED,
    CLOSE_MATCH,
    TIMEOUT,
    MISMATCH,
    STALE,
    UNKNOWN;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): VerificationState = parseClosedEnum(raw, "VerificationState")
    }
}

/** spec §8: `strategy : "EVENT_DRIVEN" | "BOUNDED_POLLING"` — closed set. */
enum class VerificationStrategy {
    EVENT_DRIVEN,
    BOUNDED_POLLING;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): VerificationStrategy = parseClosedEnum(raw, "VerificationStrategy")
    }
}

/**
 * spec §8: `toleranceClass : "EXACT_MATCH" | "NUMERIC_TOLERANCE" | "ENUM_MATCH"` — closed
 * set (Phase 0.3 §15.3's classes, pinned as an enum). The numeric constants feeding
 * NUMERIC_TOLERANCE are OPEN — EXPERIMENT REQUIRED; see [ToleranceConfiguration].
 */
enum class ToleranceClass {
    EXACT_MATCH,
    NUMERIC_TOLERANCE,
    ENUM_MATCH;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): ToleranceClass = parseClosedEnum(raw, "ToleranceClass")
    }
}

/**
 * Per-command verification record, contract spec §8. The record is created in [state] PENDING
 * and advanced only through [transitionTo], which enforces the pinned §13.3 transition graph.
 *
 * @property strategy how observation happens (event subscription vs. bounded polling)
 * @property targetValue the requested value
 * @property observedValue the value observed from the vehicle, once observed
 * @property resolvedAt set exactly when the record reaches a terminal state
 */
data class VerificationRecord(
    val schemaVersion: Int,
    val commandId: UUID,
    val propertyId: String,
    val strategy: VerificationStrategy,
    val state: VerificationState,
    val targetValue: Value,
    val observedValue: Value?,
    val toleranceClass: ToleranceClass,
    val startedAt: Instant,
    val resolvedAt: Instant?,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(propertyId.isNotBlank()) { "VerificationRecord.propertyId must not be blank" }
        val isTerminal = state in TERMINAL_STATES
        check(isTerminal == (resolvedAt != null)) {
            "VerificationRecord.resolvedAt must be present iff state is terminal " +
                "(state=$state, resolvedAt=$resolvedAt)"
        }
    }

    /**
     * Returns a copy advanced to [newState], enforcing spec §13.3's pinned transition graph:
     *
     * ```
     * PENDING -> OBSERVING -> { MATCHED | CLOSE_MATCH | MISMATCH | TIMEOUT }
     * PENDING -> STALE      (the underlying property went stale before observation started)
     * any     -> UNKNOWN    (the adapter cannot determine state at all)
     * ```
     *
     * Any transition not drawn there is illegal and is REJECTED (thrown) — never coerced
     * onto a default state (spec §0 closed-set discipline applied to the state machine).
     * [VerificationState.UNKNOWN] is absorbing: no transition leaves it.
     */
    fun transitionTo(newState: VerificationState, now: Instant): VerificationRecord {
        val legalTargets = LEGAL_TRANSITIONS[state]
            ?: throw IllegalStateException(
                "No outgoing transitions from terminal verification state $state (spec §13.3)"
            )
        check(newState in legalTargets) {
            "Illegal verification transition $state -> $newState (spec §13.3); " +
                "legal targets: $legalTargets"
        }
        return copy(state = newState, resolvedAt = if (newState in TERMINAL_STATES) now else null)
    }

    /**
     * Sanctioned observation-attachment operation (ADR-018 D4): attaches [observedValue] and
     * resolves the record to the terminal [outcome] in one guarded step, setting `resolvedAt`.
     *
     * Fail-closed by construction:
     * - a record already in a terminal state CANNOT be re-observed (rejected, even the
     *   graph-legal `terminal -> UNKNOWN` walk — re-observation of a resolved record is
     *   never sanctioned);
     * - [outcome] must be a terminal state (this operation resolves; use [transitionTo] for
     *   the non-terminal `PENDING -> OBSERVING` walk);
     * - the underlying §13.3 transition guard still applies unchanged, so states cannot be
     *   skipped (e.g. `PENDING -> MATCHED` or `OBSERVING -> STALE` are rejected);
     * - an observed value is attached exactly where the state requires one: the
     *   observation-determined outcomes MATCHED / CLOSE_MATCH / MISMATCH require a non-null
     *   [observedValue], while TIMEOUT / STALE / UNKNOWN by definition have no observation —
     *   attaching one to them is rejected (no fabricated observations).
     *
     * Resolving a record through bare `copy()` is NOT sanctioned code (ADR-018 D4); this
     * operation is the only sanctioned attachment path. Additive — the wire shape (spec §8)
     * is unchanged.
     */
    fun withObservation(observedValue: Value?, outcome: VerificationState, now: Instant): VerificationRecord {
        check(state !in TERMINAL_STATES) {
            "Terminal verification record (state=$state, resolvedAt=$resolvedAt) cannot be " +
                "re-observed (ADR-018 D4)"
        }
        check(outcome in TERMINAL_STATES) {
            "withObservation resolves to a terminal state; $outcome is not terminal — " +
                "use transitionTo for the non-terminal walk (ADR-018 D4)"
        }
        if (outcome in OBSERVATION_RESOLVED_STATES) {
            check(observedValue != null) {
                "Resolving to $outcome requires an observed value (ADR-018 D4, spec §8)"
            }
        } else {
            check(observedValue == null) {
                "$outcome means no usable observation occurred; attaching observedValue " +
                    "$observedValue would fabricate an observation (ADR-018 D4)"
            }
        }
        return transitionTo(outcome, now).copy(observedValue = observedValue)
    }

    companion object {
        /** States that end the verification lifecycle (resolvedAt must be set). */
        val TERMINAL_STATES: Set<VerificationState> = setOf(
            VerificationState.MATCHED,
            VerificationState.CLOSE_MATCH,
            VerificationState.MISMATCH,
            VerificationState.TIMEOUT,
            VerificationState.STALE,
            VerificationState.UNKNOWN,
        )

        /**
         * Terminal states whose value is DETERMINED BY the observation and which therefore
         * must carry an [VerificationRecord.observedValue] (ADR-018 D4, spec §8). The
         * remaining terminal states (TIMEOUT / STALE / UNKNOWN) record the absence of a
         * usable observation and must carry none.
         */
        private val OBSERVATION_RESOLVED_STATES: Set<VerificationState> = setOf(
            VerificationState.MATCHED,
            VerificationState.CLOSE_MATCH,
            VerificationState.MISMATCH,
        )

        /** spec §13.3 transition graph, exactly as pinned. */
        val LEGAL_TRANSITIONS: Map<VerificationState, Set<VerificationState>> = mapOf(
            VerificationState.PENDING to setOf(
                VerificationState.OBSERVING,
                VerificationState.STALE,
                VerificationState.UNKNOWN,
            ),
            VerificationState.OBSERVING to setOf(
                VerificationState.MATCHED,
                VerificationState.CLOSE_MATCH,
                VerificationState.MISMATCH,
                VerificationState.TIMEOUT,
                VerificationState.UNKNOWN,
            ),
            VerificationState.MATCHED to setOf(VerificationState.UNKNOWN),
            VerificationState.CLOSE_MATCH to setOf(VerificationState.UNKNOWN),
            VerificationState.MISMATCH to setOf(VerificationState.UNKNOWN),
            VerificationState.TIMEOUT to setOf(VerificationState.UNKNOWN),
            VerificationState.STALE to setOf(VerificationState.UNKNOWN),
        )

        /** Opens a record in the initial PENDING state (unresolved: resolvedAt = null). */
        fun pending(
            commandId: UUID,
            propertyId: String,
            strategy: VerificationStrategy,
            targetValue: Value,
            toleranceClass: ToleranceClass,
            startedAt: Instant,
        ): VerificationRecord = VerificationRecord(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = commandId,
            propertyId = propertyId,
            strategy = strategy,
            state = VerificationState.PENDING,
            targetValue = targetValue,
            observedValue = null,
            toleranceClass = toleranceClass,
            startedAt = startedAt,
            resolvedAt = null,
        )
    }
}
