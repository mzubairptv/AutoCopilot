package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit Tests layer (Phase 0.2 Part 26): VehicleCommandResult (spec §6).
 *
 * Invariant under test: `errorRef` is present iff `outcome != REPORTED_SUCCESS`. The result
 * is deliberately NOT a success signal (Phase 0 §9) — it is ACK/NACK only; nothing in this
 * type may be read as "done".
 */
class VehicleCommandResultTest {

    private fun result(
        outcome: CommandOutcome,
        errorRef: UUID?,
        reportedValue: Value? = null,
    ) = VehicleCommandResult(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = UUID.nameUUIDFromBytes("command".toByteArray()),
        correlationId = UUID.nameUUIDFromBytes("correlation".toByteArray()),
        outcome = outcome,
        reportedValue = reportedValue,
        errorRef = errorRef,
        timestamp = Instant.parse("2026-01-01T00:00:00Z"),
    )

    private val errorId = UUID.nameUUIDFromBytes("error".toByteArray())

    // ---- the errorRef invariant, both directions ----

    @Test
    fun successWithoutErrorRefIsLegal() {
        val success = result(CommandOutcome.REPORTED_SUCCESS, errorRef = null)
        assertNull(success.errorRef)
    }

    @Test
    fun successCarryingAnErrorRefIsRejected() {
        assertFailsWith<IllegalStateException> {
            result(CommandOutcome.REPORTED_SUCCESS, errorRef = errorId)
        }
    }

    @Test
    fun failureWithoutAnErrorRefIsRejected() {
        // A NACK with no structured error reference would be a bare failure — untraceable.
        assertFailsWith<IllegalStateException> {
            result(CommandOutcome.REPORTED_FAILURE, errorRef = null)
        }
    }

    @Test
    fun failureWithErrorRefIsLegal() {
        val failure = result(CommandOutcome.REPORTED_FAILURE, errorRef = errorId)
        assertEquals(errorId, failure.errorRef)
        assertNull(failure.reportedValue)
    }

    @Test
    fun timeoutOutcomeRequiresAnErrorRef() {
        // spec §6: errorRef present iff outcome != REPORTED_SUCCESS — TIMEOUT is not success.
        val timeout = result(CommandOutcome.TIMEOUT, errorRef = errorId)
        assertEquals(CommandOutcome.TIMEOUT, timeout.outcome)
        assertNotNull(timeout.errorRef)
        assertFailsWith<IllegalStateException> {
            result(CommandOutcome.TIMEOUT, errorRef = null)
        }
    }

    @Test
    fun successMayCarryAReportedValue() {
        val success = result(
            CommandOutcome.REPORTED_SUCCESS,
            errorRef = null,
            reportedValue = Value.NumberValue(22.0),
        )
        assertEquals(Value.NumberValue(22.0), success.reportedValue)
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            result(CommandOutcome.REPORTED_SUCCESS, errorRef = null)
                .copy(schemaVersion = 0)
        }
    }

    @Test
    fun commandOutcomeClosedSetIsPinned() {
        assertEquals(
            setOf("REPORTED_SUCCESS", "REPORTED_FAILURE", "TIMEOUT"),
            CommandOutcome.entries.map { it.name }.toSet(),
        )
    }
}
