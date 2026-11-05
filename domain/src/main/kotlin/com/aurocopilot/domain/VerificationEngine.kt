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

    /**
     * ADR-133: what one read-back shows about a write, given the value read BEFORE the write.
     * [verify] says whether the vehicle is at the target; this also asks whether that proves anything.
     *
     *  - Not at the target: [verify]'s own answer (CLOSE_MATCH or MISMATCH), neither one a success.
     *  - Exactly the target before the write and still exactly the target: the requested state holds,
     *    but nothing shows this write changed it, so the verdict says so ([AppliedVerdict.alreadyAtTarget]).
     *  - At the target and it moved TOWARD the target: the write took effect.
     *  - At the target only by tolerance, and no closer than it was: MISMATCH. 21.9 with 22 requested
     *    reads as within tolerance whether or not the write ever happened, and so does 23.6 with 24
     *    requested when it started at 23.8 or at 24: a value that merely changed is not evidence.
     */
    fun verifyApplied(
        target: Value,
        before: Value,
        observed: Value,
        toleranceClass: ToleranceClass,
    ): AppliedVerdict {
        val state = verify(target, observed, toleranceClass)
        return when {
            state != VerificationState.MATCHED -> AppliedVerdict(state)
            isExactly(before, target) && isExactly(observed, target) ->
                AppliedVerdict(VerificationState.MATCHED, alreadyAtTarget = true)
            movedToward(target, before, observed) -> AppliedVerdict(VerificationState.MATCHED)
            else -> AppliedVerdict(VerificationState.MISMATCH)
        }
    }

    /** A vehicle float read back as a double is not bit-equal to the decimal asked for: 22.4f != 22.4. */
    private fun isExactly(a: Value, b: Value): Boolean =
        if (a is Value.NumberValue && b is Value.NumberValue) abs(a.v - b.v) <= EXACT_EPSILON else a == b

    /**
     * Closer to the target than the baseline by more than float noise. A number with no numeric baseline
     * has no measured closeness, so it shows nothing. A non-number just has to differ.
     */
    private fun movedToward(target: Value, before: Value, observed: Value): Boolean =
        if (target is Value.NumberValue && observed is Value.NumberValue) {
            before is Value.NumberValue && abs(observed.v - target.v) + EXACT_EPSILON < abs(before.v - target.v)
        } else {
            observed != before
        }

    private companion object {
        /** Float noise, not a vehicle fact. OPEN — EXPERIMENT REQUIRED, like the tolerances above. */
        const val EXACT_EPSILON = 0.001
    }
}

/** ADR-133: the outcome of [VerificationEngine.verifyApplied]. Only MATCHED licenses a claim. */
data class AppliedVerdict(
    val state: VerificationState,
    /** The vehicle was already at the target, so MATCHED here does not mean this write changed anything. */
    val alreadyAtTarget: Boolean = false,
)

/**
 * No-success-claim gate, contract spec §8 as amended by ADR-133 (Phase 0.5 §4, Phase 0 Refinement
 * §9): only MATCHED licenses a success statement. Every other state, CLOSE_MATCH included, does not:
 * "close" is what Phase 0.3 §15.5 says must not be reported as "Done".
 */
fun licensesSuccessClaim(state: VerificationState): Boolean = state == VerificationState.MATCHED

/** Convenience overload of [licensesSuccessClaim] for a whole record. */
fun licensesSuccessClaim(record: VerificationRecord): Boolean = licensesSuccessClaim(record.state)
