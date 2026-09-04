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
    fun onlyMatchedAndCloseMatchLicenseSuccess() {
        assertTrue(licensesSuccessClaim(VerificationState.MATCHED))
        // CLOSE_MATCH licenses a success CLAIM, but wording must carry the caveat
        // (Phase 0.3 §15.5) — the gate is necessary, not sufficient, for unqualified success.
        assertTrue(licensesSuccessClaim(VerificationState.CLOSE_MATCH))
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
