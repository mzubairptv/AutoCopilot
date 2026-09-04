package com.aurocopilot.domain

import kotlin.math.abs

/**
 * The numeric constants feeding NUMERIC_TOLERANCE verification (spec §8:
 * `property.tolerance` / `property.closeMatchBand`).
 *
 * These values are **OPEN — EXPERIMENT REQUIRED** (Phase 0.3 §15.3; contract spec §16).
 * They are deliberately injected configuration, NOT frozen constants: the `verify()`
 * signature is frozen, the constants feeding it are not. [ToleranceConfiguration.PROVISIONAL]
 * exists only so the Sprint 1 deterministic core and the mock vehicle have something typed
 * to run against; it must be replaced by measured values once the Phase 0.3 §15.3
 * experiments run, and it must never be quoted as an authoritative tolerance.
 */
data class ToleranceConfiguration(
    /** MATCHED band: |observed - target| <= tolerance. */
    val tolerance: Double,
    /** CLOSE_MATCH band: tolerance < |observed - target| <= closeMatchBand (spec §8). */
    val closeMatchBand: Double,
) {
    init {
        require(tolerance >= 0.0) { "tolerance must be >= 0, was: $tolerance" }
        require(closeMatchBand >= tolerance) {
            "closeMatchBand ($closeMatchBand) must be >= tolerance ($tolerance)"
        }
    }

    companion object {
        /**
         * PROVISIONAL placeholder values — OPEN — EXPERIMENT REQUIRED (Phase 0.3 §15.3).
         * Named so call sites visibly carry the provisional nature; do not treat as frozen.
         */
        val PROVISIONAL: ToleranceConfiguration = ToleranceConfiguration(
            tolerance = 0.5,
            closeMatchBand = 2.0,
        )
    }
}

/**
 * Pure verification engine, contract spec §8 (pins Phase 0.3 §15). Deterministic gate: this
 * — not the Execute step's ACK — is the only thing that may license success wording
 * (Phase 0 Refinement §9). Sprint 1 scope is the pure engine; the event-driven/bounded-
 * polling observation orchestration around it belongs to the command executor (Sprint 2).
 *
 * The frozen `verify(target, observed, toleranceClass)` signature takes the numeric
 * tolerance configuration at construction, because the constants are OPEN — EXPERIMENT
 * REQUIRED (Phase 0.3 §15.3) and must come from configuration, never be hardcoded.
 */
class VerificationEngine(
    private val toleranceConfiguration: ToleranceConfiguration,
) {

    /**
     * spec §8, frozen signature:
     *
     * ```
     * EXACT_MATCH        -> observed == target ? MATCHED : MISMATCH
     * ENUM_MATCH         -> observed == target ? MATCHED : MISMATCH
     * NUMERIC_TOLERANCE  -> abs(observed - target) <= property.tolerance       ? MATCHED
     *                       abs(observed - target) <= property.closeMatchBand ? CLOSE_MATCH
     *                       : MISMATCH
     * ```
     *
     * A non-numeric observation under NUMERIC_TOLERANCE can never match the target, so it
     * deterministically resolves to MISMATCH (fail-closed; no coercion to another state).
     */
    fun verify(target: Value, observed: Value, toleranceClass: ToleranceClass): VerificationState =
        when (toleranceClass) {
            ToleranceClass.EXACT_MATCH, ToleranceClass.ENUM_MATCH ->
                if (observed == target) VerificationState.MATCHED else VerificationState.MISMATCH

            ToleranceClass.NUMERIC_TOLERANCE -> {
                val targetNumber = target as? Value.NumberValue
                val observedNumber = observed as? Value.NumberValue
                if (targetNumber == null || observedNumber == null) {
                    VerificationState.MISMATCH
                } else {
                    val delta = abs(observedNumber.v - targetNumber.v)
                    when {
                        delta <= toleranceConfiguration.tolerance -> VerificationState.MATCHED
                        delta <= toleranceConfiguration.closeMatchBand -> VerificationState.CLOSE_MATCH
                        else -> VerificationState.MISMATCH
                    }
                }
            }
        }
}

/**
 * No-success-claim gate, contract spec §8 (Phase 0.5 §4, Phase 0 Refinement §9):
 * the Response Generator may not emit success language for any property whose
 * VerificationRecord is PENDING, OBSERVING, TIMEOUT, STALE, or UNKNOWN. Only MATCHED and
 * CLOSE_MATCH license a success statement — and CLOSE_MATCH must be worded as a caveat
 * per Phase 0.3 §15.5's worked example, not as unqualified success.
 */
fun licensesSuccessClaim(state: VerificationState): Boolean =
    state == VerificationState.MATCHED || state == VerificationState.CLOSE_MATCH

/** Convenience overload of [licensesSuccessClaim] for a whole record. */
fun licensesSuccessClaim(record: VerificationRecord): Boolean = licensesSuccessClaim(record.state)
