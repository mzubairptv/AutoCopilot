package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit Tests layer (Phase 0.2 Part 26): VerificationRecord (spec §8, §13.3 state machine).
 *
 * The transition graph is fail-closed in exactly one direction: transitions NOT drawn in
 * §13.3 are REJECTED (thrown), never coerced onto a default state. UNKNOWN is absorbing and
 * `resolvedAt` is present iff the record is in a terminal state.
 */
class VerificationRecordTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private val t1 = Instant.parse("2026-01-01T00:00:01Z")
    private val t2 = Instant.parse("2026-01-01T00:00:02Z")

    private fun pendingRecord() = VerificationRecord.pending(
        commandId = UUID.nameUUIDFromBytes("command".toByteArray()),
        propertyId = "HVAC_TEMPERATURE_CONTROL",
        strategy = VerificationStrategy.BOUNDED_POLLING,
        targetValue = Value.NumberValue(22.0),
        toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
        startedAt = t0,
    )

    private fun recordIn(
        state: VerificationState,
        resolvedAt: Instant? = if (state in VerificationRecord.TERMINAL_STATES) t0 else null,
    ) = VerificationRecord(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = UUID.nameUUIDFromBytes("command".toByteArray()),
        propertyId = "HVAC_TEMPERATURE_CONTROL",
        strategy = VerificationStrategy.EVENT_DRIVEN,
        state = state,
        targetValue = Value.NumberValue(22.0),
        observedValue = if (state in VerificationRecord.TERMINAL_STATES) Value.NumberValue(22.0) else null,
        toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
        startedAt = t0,
        resolvedAt = resolvedAt,
    )

    // ---- construction invariants ----

    @Test
    fun pendingStartsUnresolvedAndUnobserved() {
        val record = pendingRecord()
        assertEquals(VerificationState.PENDING, record.state)
        assertNull(record.observedValue)
        assertNull(record.resolvedAt)
        assertEquals(CURRENT_SCHEMA_VERSION, record.schemaVersion)
    }

    @Test
    fun resolvedAtMustBePresentExactlyWhenTerminal() {
        for (terminal in VerificationRecord.TERMINAL_STATES) {
            assertFailsWith<IllegalStateException>("terminal $terminal without resolvedAt") {
                recordIn(terminal, resolvedAt = null)
            }
        }
        assertFailsWith<IllegalStateException>("non-terminal PENDING with resolvedAt") {
            recordIn(VerificationState.PENDING, resolvedAt = t0)
        }
        assertFailsWith<IllegalStateException>("non-terminal OBSERVING with resolvedAt") {
            recordIn(VerificationState.OBSERVING, resolvedAt = t0)
        }
    }

    @Test
    fun terminalStateSetIsPinned() {
        assertEquals(
            setOf(
                VerificationState.MATCHED,
                VerificationState.CLOSE_MATCH,
                VerificationState.MISMATCH,
                VerificationState.TIMEOUT,
                VerificationState.STALE,
                VerificationState.UNKNOWN,
            ),
            VerificationRecord.TERMINAL_STATES,
        )
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> { pendingRecord().copy(schemaVersion = 0) }
    }

    @Test
    fun blankPropertyIdIsRejected() {
        assertFailsWith<IllegalArgumentException> { pendingRecord().copy(propertyId = "") }
    }

    // ---- legal transitions (spec §13.3) ----

    @Test
    fun pendingCanBeginObserving() {
        val observing = pendingRecord().transitionTo(VerificationState.OBSERVING, t1)
        assertEquals(VerificationState.OBSERVING, observing.state)
        assertNull(observing.resolvedAt)
    }

    @Test
    fun pendingCanGoStaleBeforeObservation() {
        val stale = pendingRecord().transitionTo(VerificationState.STALE, t1)
        assertEquals(VerificationState.STALE, stale.state)
        assertEquals(t1, stale.resolvedAt)
    }

    @Test
    fun observingResolvesIntoEachFinalState() {
        for (target in setOf(
            VerificationState.MATCHED,
            VerificationState.CLOSE_MATCH,
            VerificationState.MISMATCH,
            VerificationState.TIMEOUT,
        )) {
            val observing = pendingRecord().transitionTo(VerificationState.OBSERVING, t1)
            val resolved = observing.transitionTo(target, t2)
            assertEquals(target, resolved.state)
            assertEquals(t2, resolved.resolvedAt)
        }
    }

    @Test
    fun observingCannotGoBackwardsOrSkipToStale() {
        val observing = pendingRecord().transitionTo(VerificationState.OBSERVING, t1)
        assertFailsWith<IllegalStateException> { observing.transitionTo(VerificationState.PENDING, t2) }
        assertFailsWith<IllegalStateException> { observing.transitionTo(VerificationState.OBSERVING, t2) }
        // STALE is only reachable from PENDING (the property went stale BEFORE observation).
        assertFailsWith<IllegalStateException> { observing.transitionTo(VerificationState.STALE, t2) }
    }

    @Test
    fun pendingCannotSkipStraightToAResolution() {
        for (target in setOf(
            VerificationState.MATCHED,
            VerificationState.CLOSE_MATCH,
            VerificationState.MISMATCH,
            VerificationState.TIMEOUT,
            VerificationState.PENDING,
        )) {
            assertFailsWith<IllegalStateException>("PENDING -> $target must be rejected") {
                pendingRecord().transitionTo(target, t1)
            }
        }
    }

    @Test
    fun everyStateCanFallToUnknown() {
        // spec §13.3: any -> UNKNOWN (the adapter cannot determine state at all).
        for (state in VerificationState.entries - VerificationState.UNKNOWN) {
            val record = recordIn(state)
            val unknown = record.transitionTo(VerificationState.UNKNOWN, t1)
            assertEquals(VerificationState.UNKNOWN, unknown.state)
            assertNotNull(unknown.resolvedAt)
        }
    }

    @Test
    fun unknownIsAbsorbing() {
        val unknown = recordIn(VerificationState.UNKNOWN)
        for (target in VerificationState.entries) {
            assertFailsWith<IllegalStateException>("UNKNOWN -> $target must be rejected") {
                unknown.transitionTo(target, t1)
            }
        }
    }

    @Test
    fun terminalStatesHaveNoExitExceptUnknown() {
        for (terminal in VerificationRecord.TERMINAL_STATES) {
            for (target in VerificationState.entries - VerificationState.UNKNOWN) {
                if (target == terminal) continue
                assertFailsWith<IllegalStateException>("$terminal -> $target must be rejected") {
                    recordIn(terminal).transitionTo(target, t1)
                }
            }
        }
    }

    @Test
    fun resolutionTimestampIsTheTransitionTimeNotTheStartTime() {
        val resolved = pendingRecord()
            .transitionTo(VerificationState.OBSERVING, t1)
            .transitionTo(VerificationState.MATCHED, t2)
        assertEquals(t2, resolved.resolvedAt)
        assertEquals(t0, resolved.startedAt)
    }

    // ---- sanctioned observation seam (ADR-018 D4) ----

    @Test
    fun withObservationResolvesAnObservingRecordAndAttachesTheValue() {
        val observing = pendingRecord().transitionTo(VerificationState.OBSERVING, t1)
        val resolved = observing.withObservation(Value.NumberValue(22.5), VerificationState.MATCHED, t2)
        assertEquals(VerificationState.MATCHED, resolved.state)
        assertEquals(Value.NumberValue(22.5), resolved.observedValue)
        assertEquals(t2, resolved.resolvedAt)
    }

    @Test
    fun withObservationCoversEveryObservationDeterminedOutcome() {
        for (outcome in setOf(
            VerificationState.MATCHED,
            VerificationState.CLOSE_MATCH,
            VerificationState.MISMATCH,
        )) {
            val observing = pendingRecord().transitionTo(VerificationState.OBSERVING, t1)
            val resolved = observing.withObservation(Value.NumberValue(22.0), outcome, t2)
            assertEquals(outcome, resolved.state)
            assertEquals(Value.NumberValue(22.0), resolved.observedValue)
            assertEquals(t2, resolved.resolvedAt)
        }
    }

    @Test
    fun withObservationSupportsTheNoObservationTerminals() {
        // STALE from PENDING (stale before observation) and TIMEOUT from OBSERVING carry no
        // observed value by definition — the seam accepts them with observedValue = null.
        val stale = pendingRecord().withObservation(null, VerificationState.STALE, t1)
        assertEquals(VerificationState.STALE, stale.state)
        assertNull(stale.observedValue)
        assertEquals(t1, stale.resolvedAt)

        val timeout = pendingRecord()
            .transitionTo(VerificationState.OBSERVING, t1)
            .withObservation(null, VerificationState.TIMEOUT, t2)
        assertEquals(VerificationState.TIMEOUT, timeout.state)
        assertNull(timeout.observedValue)
        assertEquals(t2, timeout.resolvedAt)
    }

    @Test
    fun withObservationCannotBeUsedToSkipStates() {
        // PENDING -> MATCHED skips OBSERVING: rejected by the §13.3 graph even via the seam.
        assertFailsWith<IllegalStateException> {
            pendingRecord().withObservation(Value.NumberValue(22.0), VerificationState.MATCHED, t1)
        }
        // OBSERVING -> STALE is not drawn in §13.3 (STALE only from PENDING).
        val observing = pendingRecord().transitionTo(VerificationState.OBSERVING, t1)
        assertFailsWith<IllegalStateException> {
            observing.withObservation(null, VerificationState.STALE, t2)
        }
        // The seam only RESOLVES: it cannot be used as a fancy walk to a non-terminal state.
        assertFailsWith<IllegalStateException> {
            pendingRecord().withObservation(null, VerificationState.OBSERVING, t1)
        }
    }

    @Test
    fun withObservationRequiresAnObservedValueExactlyWhereTheStateRequiresOne() {
        val observing = pendingRecord().transitionTo(VerificationState.OBSERVING, t1)
        assertFailsWith<IllegalStateException> {
            observing.withObservation(null, VerificationState.MATCHED, t2)
        }
        assertFailsWith<IllegalStateException> {
            observing.withObservation(null, VerificationState.CLOSE_MATCH, t2)
        }
        assertFailsWith<IllegalStateException> {
            observing.withObservation(null, VerificationState.MISMATCH, t2)
        }
        // ...and the inverse: no fabricating an observation for no-observation outcomes.
        assertFailsWith<IllegalStateException> {
            observing.withObservation(Value.NumberValue(22.0), VerificationState.TIMEOUT, t2)
        }
        assertFailsWith<IllegalStateException> {
            pendingRecord().withObservation(Value.NumberValue(22.0), VerificationState.UNKNOWN, t1)
        }
    }

    @Test
    fun aTerminalRecordCannotBeReObserved() {
        for (terminal in VerificationRecord.TERMINAL_STATES) {
            val resolved = recordIn(terminal)
            assertFailsWith<IllegalStateException>("terminal $terminal must reject re-observation") {
                resolved.withObservation(Value.NumberValue(22.0), VerificationState.MATCHED, t1)
            }
        }
    }

    @Test
    fun aTerminalObservationDeterminedRecordAlwaysCarriesItsObservedValue() {
        val observed = Value.NumberValue(22.5)
        for (outcome in setOf(
            VerificationState.MATCHED,
            VerificationState.CLOSE_MATCH,
            VerificationState.MISMATCH,
        )) {
            val resolved = pendingRecord()
                .transitionTo(VerificationState.OBSERVING, t1)
                .withObservation(observed, outcome, t2)
            assertEquals(observed, resolved.observedValue)
            assertNotNull(resolved.resolvedAt)
        }
    }
}
