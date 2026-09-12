package com.aurocopilot.domain

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Floating-point edge cases for [VerificationEngine] (spec §8).
 *
 * The PROVISIONAL tolerance constants are OPEN — EXPERIMENT REQUIRED; these tests pin the
 * engine's behavior at numeric extremes, not the constants themselves.
 */
class VerificationEngineBoundaryTest {

    private val provisional = VerificationEngine(ToleranceConfiguration.PROVISIONAL) // 0.5 / 2.0

    @Test
    fun nanObservationUnderNumericToleranceIsMismatch() {
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(Value.NumberValue(22.0), Value.NumberValue(Double.NaN), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun infinityValuesAreMismatchBecauseDeltaIsNaN() {
        // abs(Double.POSITIVE_INFINITY - Double.POSITIVE_INFINITY) == NaN, which is never <= tolerance.
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(
                Value.NumberValue(Double.POSITIVE_INFINITY),
                Value.NumberValue(Double.POSITIVE_INFINITY),
                ToleranceClass.NUMERIC_TOLERANCE,
            ),
        )
        assertEquals(
            VerificationState.MISMATCH,
            provisional.verify(
                Value.NumberValue(Double.NEGATIVE_INFINITY),
                Value.NumberValue(Double.NEGATIVE_INFINITY),
                ToleranceClass.NUMERIC_TOLERANCE,
            ),
        )
    }

    @Test
    fun veryLargeNumbersAtToleranceBoundary() {
        val engine = VerificationEngine(ToleranceConfiguration(tolerance = 0.5, closeMatchBand = 2.0))
        assertEquals(
            VerificationState.MATCHED,
            engine.verify(Value.NumberValue(1e15), Value.NumberValue(1e15 + 0.4), ToleranceClass.NUMERIC_TOLERANCE),
        )
        assertEquals(
            VerificationState.CLOSE_MATCH,
            engine.verify(Value.NumberValue(1e15), Value.NumberValue(1e15 + 1.5), ToleranceClass.NUMERIC_TOLERANCE),
        )
        assertEquals(
            VerificationState.MISMATCH,
            engine.verify(Value.NumberValue(1e15), Value.NumberValue(1e15 + 2.1), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun negativeNumberDeltaAtExactTolerance() {
        val engine = VerificationEngine(ToleranceConfiguration(tolerance = 0.5, closeMatchBand = 2.0))
        // delta == tolerance -> MATCHED
        assertEquals(
            VerificationState.MATCHED,
            engine.verify(Value.NumberValue(-22.0), Value.NumberValue(-22.5), ToleranceClass.NUMERIC_TOLERANCE),
        )
        // delta == closeMatchBand -> CLOSE_MATCH
        assertEquals(
            VerificationState.CLOSE_MATCH,
            engine.verify(Value.NumberValue(-22.0), Value.NumberValue(-24.0), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun degenerateBandToleranceEqualsCloseMatchBandLeavesNoCloseMatchBand() {
        val engine = VerificationEngine(ToleranceConfiguration(tolerance = 1.0, closeMatchBand = 1.0))
        // Within tolerance -> MATCHED
        assertEquals(
            VerificationState.MATCHED,
            engine.verify(Value.NumberValue(22.0), Value.NumberValue(22.5), ToleranceClass.NUMERIC_TOLERANCE),
        )
        // Exactly at tolerance == closeMatchBand -> MATCHED (tolerance checked first)
        assertEquals(
            VerificationState.MATCHED,
            engine.verify(Value.NumberValue(22.0), Value.NumberValue(23.0), ToleranceClass.NUMERIC_TOLERANCE),
        )
        // Beyond the shared band -> MISMATCH (no CLOSE_MATCH exists)
        assertEquals(
            VerificationState.MISMATCH,
            engine.verify(Value.NumberValue(22.0), Value.NumberValue(23.1), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }

    @Test
    fun extremelySmallToleranceRequiresExactEquality() {
        val engine = VerificationEngine(ToleranceConfiguration(tolerance = 1e-10, closeMatchBand = 1e-10))
        assertEquals(
            VerificationState.MATCHED,
            engine.verify(Value.NumberValue(22.0), Value.NumberValue(22.0), ToleranceClass.NUMERIC_TOLERANCE),
        )
        assertEquals(
            VerificationState.MISMATCH,
            engine.verify(Value.NumberValue(22.0), Value.NumberValue(22.000000001), ToleranceClass.NUMERIC_TOLERANCE),
        )
    }
}
