package com.aurocopilot.domain

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): VerificationEngine (spec §8, Phase 0.3 §15).
 *
 * This engine — not the adapter's ACK — is the only thing that may license success wording
 * (Phase 0 Refinement §9). The tolerance constants are OPEN — EXPERIMENT REQUIRED (Phase 0.3
 * §15.3), so the engine takes them as injected configuration; the tests use both the
 * PROVISIONAL placeholder and edge configurations to pin the band semantics, never to bless
 * the placeholder values themselves.
 */
class VerificationEngineTest {

    private val provisional = VerificationEngine(ToleranceConfiguration.PROVISIONAL) // 0.5 / 2.0

    // ---- EXACT_MATCH / ENUM_MATCH ----

    @Test
    fun exactMatchEqualsTargetIsMatched() {
        assertEquals(
            VerificationState.MATCHED,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(22.0), ToleranceClass.EXACT_MATCH),
        )
        assertEquals(
            VerificationState.MATCHED,
            provisional.verify(Value.StringValue("AUTO"), Value.StringValue("AUTO"), ToleranceClass.ENUM_MATCH),
        )
        assertEquals(
            VerificationState.MATCHED,
            provisional.verify(Value.BooleanValue(true), Value.BooleanValue(true), ToleranceClass.EXACT_MATCH),
        )
    }

    @Test
    fun exactMatchDifferentIsMismatch() {
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.StringValue("AUTO"), Value.StringValue("MANUAL"), ToleranceClass.ENUM_MATCH),
        )
    }

    @Test
    fun numericallyEqualButDistinctVariantIsMismatchUnderExactMatch() {
        // "22" the string and 22.0 the number are different values — no cross-type coercion.
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.StringValue("22"), Value.NumberValue(22.0), ToleranceClass.EXACT_MATCH),
        )
    }

    @Test
    fun enumMatchIsExactSpelling() {
        assertEquals(
            VerificationState.MATCHED,
            provisional.verify(Value.StringValue("AUTO"), Value.StringValue("AUTO"), ToleranceClass.ENUM_MATCH),
        )
        // Case difference is a mismatch — normalizing would manufacture agreement.
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.StringValue("AUTO"), Value.StringValue("auto"), ToleranceClass.ENUM_MATCH),
        )
    }

    // ---- NUMERIC_TOLERANCE bands (PROVISIONAL: tolerance=0.5, closeMatchBand=2.0) ----

    @Test
    fun withinToleranceBandIsMatched() {
        assertEquals(
            VerificationState.MATCHED,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(22.4), ToleranceClass.NUMERIC_TOLERANCE),
        )
        // Boundary: delta == tolerance is still MATCHED (<=, spec §8).
        assertEquals(
            VerificationState.MATCHED,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(22.5), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun beyondToleranceButWithinCloseBandIsCloseMatch() {
        assertEquals(
            VerificationState.CLOSE_MATCH,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(22.6), ToleranceClass.NUMERIC_TOLERANCE),
        )
        // Boundary: delta == closeMatchBand is still CLOSE_MATCH (<=, spec §8).
        assertEquals(
            VerificationState.CLOSE_MATCH,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(24.0), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun beyondCloseBandIsMismatch() {
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(24.1), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun toleranceIsDirectionless() {
        assertEquals(
            VerificationState.MATCHED,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(21.6), ToleranceClass.NUMERIC_TOLERANCE),
        )
        assertEquals(
            VerificationState.CLOSE_MATCH,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(20.5), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun zeroWidthConfigurationHasNoCloseMatchBand() {
        val engine = VerificationEngine(ToleranceConfiguration(tolerance = 0.0, closeMatchBand = 0.0))
        assertEquals(
            VerificationState.MATCHED,
            engine.verify(Value.NumberValue(22.0), Value.NumberValue(22.0), ToleranceClass.NUMERIC_TOLERANCE),
        )
        assertEquals(
            VerificationState.MISMATCH,
            engine.verify(Value.NumberValue(22.0), Value.NumberValue(22.0001), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun nonNumericObservationUnderNumericToleranceIsMismatchNotAnError() {
        // A non-numeric observation can never match a numeric target: deterministic
        // MISMATCH (fail-closed), never an exception and never a coerced state.
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.NumberValue(22.0), Value.StringValue("22"), ToleranceClass.NUMERIC_TOLERANCE),
        )
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.NumberValue(22.0), Value.BooleanValue(true), ToleranceClass.NUMERIC_TOLERANCE),
        )
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.NumberValue(22.0), Value.NullValue, ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun nonNumericTargetUnderNumericToleranceIsMismatch() {
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.StringValue("22"), Value.NumberValue(22.0), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    // ---- ToleranceConfiguration guards ----

    @Test
    fun negativeToleranceIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            ToleranceConfiguration(tolerance = -0.1, closeMatchBand = 2.0)
        }
    }

    @Test
    fun closeMatchBandBelowToleranceIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            ToleranceConfiguration(tolerance = 0.5, closeMatchBand = 0.4)
        }
    }

    @Test
    fun closeMatchBandEqualToToleranceIsLegal() {
        ToleranceConfiguration(tolerance = 0.5, closeMatchBand = 0.5)
    }

    // ---- the no-success-claim gate (spec §8, Phase 0 Refinement §9) ----

    @Test
    fun onlyMatchedLicensesSuccess() {
        assertTrue(licensesSuccessClaim(VerificationState.MATCHED))
        // ADR-133, amending spec §8: "close" is not done (Phase 0.3 §15.5).
        assertFalse(licensesSuccessClaim(VerificationState.CLOSE_MATCH))
    }

    // ---- verifyApplied: does this reading prove the write? (ADR-133) ----

    private val tolerant = VerificationEngine(ToleranceConfiguration(tolerance = 0.5, closeMatchBand = 2.0))

    private fun applied(target: Double, before: Double, observed: Double, tolerance: ToleranceClass = ToleranceClass.NUMERIC_TOLERANCE) =
        tolerant.verifyApplied(Value.NumberValue(target), Value.NumberValue(before), Value.NumberValue(observed), tolerance)

    @Test
    fun aMovedValueAtTheTargetIsApplied() {
        assertEquals(AppliedVerdict(VerificationState.MATCHED), applied(target = 24.0, before = 22.0, observed = 24.0))
        assertEquals(AppliedVerdict(VerificationState.MATCHED), applied(target = 24.0, before = 22.0, observed = 24.4))
    }

    @Test
    fun aValueAlreadyExactlyAtTheTargetIsMarkedAsNotMoved() {
        assertEquals(AppliedVerdict(VerificationState.MATCHED, alreadyAtTarget = true), applied(target = 22.0, before = 22.0, observed = 22.0))
        // A vehicle float read back as a double is not bit-equal to the decimal asked for.
        val float = 22.4f.toDouble()
        assertEquals(AppliedVerdict(VerificationState.MATCHED, alreadyAtTarget = true), applied(target = 22.4, before = float, observed = float))
    }

    @Test
    fun anUnmovedValueWithinToleranceProvesNothing() {
        assertEquals(AppliedVerdict(VerificationState.MISMATCH), applied(target = 22.4, before = 22.0, observed = 22.0))
    }

    @Test
    fun aValueThatOnlyChangedIsNotEvidenceOfTheWrite() {
        // A lost write while something else nudged the value, inside the tolerance but away from the target.
        assertEquals(AppliedVerdict(VerificationState.MISMATCH), applied(target = 24.0, before = 23.8, observed = 23.6))
        // Float noise is not movement either.
        assertEquals(AppliedVerdict(VerificationState.MISMATCH), applied(target = 24.0, before = 23.8, observed = 23.80001))
        // A real move inside the tolerance is, including a vehicle rounding to its own step.
        assertEquals(AppliedVerdict(VerificationState.MATCHED), applied(target = 22.4, before = 22.0, observed = 22.5))
    }

    @Test
    fun aValueThatStartedAtTheTargetAndDriftedWithinToleranceIsNeitherAWriteNorNoChange() {
        // "No change needed" would deny a change that did happen, while the write that was asked for was lost.
        assertEquals(AppliedVerdict(VerificationState.MISMATCH), applied(target = 24.0, before = 24.0, observed = 24.4))
        assertEquals(AppliedVerdict(VerificationState.MISMATCH), applied(target = 24.0, before = 24.0, observed = 23.6))
    }

    @Test
    fun aNumberWithNoNumericBaselineShowsNoMovement() {
        assertEquals(
            AppliedVerdict(VerificationState.MISMATCH),
            tolerant.verifyApplied(Value.NumberValue(24.0), Value.NullValue, Value.NumberValue(24.0), ToleranceClass.EXACT_MATCH),
        )
    }

    @Test
    fun anUnmovedValueInTheCloseBandStaysCloseAndLicensesNothing() {
        val verdict = applied(target = 24.0, before = 22.0, observed = 22.0)
        assertEquals(VerificationState.CLOSE_MATCH, verdict.state)
        assertFalse(licensesSuccessClaim(verdict.state))
    }

    @Test
    fun exactMatchHasNoNearAnswerWhateverTheValueDid() {
        assertEquals(AppliedVerdict(VerificationState.MISMATCH), applied(target = 3.0, before = 0.0, observed = 1.0, ToleranceClass.EXACT_MATCH))
        assertEquals(AppliedVerdict(VerificationState.MATCHED), applied(target = 3.0, before = 0.0, observed = 3.0, ToleranceClass.EXACT_MATCH))
    }

    @Test
    fun aBooleanAlreadyAtItsTargetIsMarkedAsNotMoved() {
        val on = Value.BooleanValue(true)
        assertEquals(
            AppliedVerdict(VerificationState.MATCHED, alreadyAtTarget = true),
            tolerant.verifyApplied(on, on, on, ToleranceClass.EXACT_MATCH),
        )
        assertEquals(
            AppliedVerdict(VerificationState.MATCHED),
            tolerant.verifyApplied(on, Value.BooleanValue(false), on, ToleranceClass.EXACT_MATCH),
        )
    }

    @Test
    fun everyUnresolvedOrFailedStateDeniesSuccessWording() {
        for (state in setOf(
            VerificationState.PENDING,
            VerificationState.OBSERVING,
            VerificationState.MISMATCH,
            VerificationState.TIMEOUT,
            VerificationState.STALE,
            VerificationState.UNKNOWN,
        )) {
            assertFalse(licensesSuccessClaim(state), "$state must not license success wording")
        }
    }

    @Test
    fun recordLevelOverloadDelegatesToTheState() {
        val commandId = UUID.nameUUIDFromBytes("command".toByteArray())
        val matched = VerificationRecord.pending(
            commandId = commandId,
            propertyId = "HVAC_TEMPERATURE_CONTROL",
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = Value.NumberValue(22.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = java.time.Instant.parse("2026-01-01T00:00:00Z"),
        ).transitionTo(VerificationState.OBSERVING, java.time.Instant.parse("2026-01-01T00:00:01Z"))
            .transitionTo(VerificationState.MATCHED, java.time.Instant.parse("2026-01-01T00:00:02Z"))

        assertTrue(licensesSuccessClaim(matched))
        assertFalse(licensesSuccessClaim(VerificationState.PENDING))
    }
}
