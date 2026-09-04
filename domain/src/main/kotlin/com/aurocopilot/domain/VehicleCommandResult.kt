package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * ACK/NACK-level result of an adapter execution, contract spec §6 (Phase 0.2 Part 3/21).
 *
 * Deliberately NOT a success signal: per Phase 0 §9 the Response Generator is never allowed
 * to report success based on this object alone — only the Verify step's observed outcome
 * (spec §8) may be reported as success.
 *
 * @property errorRef FK to a [VehicleError], present iff [outcome] != REPORTED_SUCCESS
 *   (enforced at construction)
 */
data class VehicleCommandResult(
    val schemaVersion: Int,
    val commandId: UUID,
    val correlationId: UUID,
    val outcome: CommandOutcome,
    val reportedValue: Value?,
    val errorRef: UUID?,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        val mustHaveError = outcome != CommandOutcome.REPORTED_SUCCESS
        check(mustHaveError == (errorRef != null)) {
            "VehicleCommandResult.errorRef must be present iff outcome != REPORTED_SUCCESS " +
                "(outcome=$outcome, errorRef=$errorRef)"
        }
    }
}

/** spec §6: `outcome : "REPORTED_SUCCESS" | "REPORTED_FAILURE" | "TIMEOUT"` — closed set. */
enum class CommandOutcome {
    REPORTED_SUCCESS,
    REPORTED_FAILURE,
    TIMEOUT;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): CommandOutcome = parseClosedEnum(raw, "CommandOutcome")
    }
}
