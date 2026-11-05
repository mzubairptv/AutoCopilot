package com.aurocopilot.domain

import java.time.Instant

/**
 * Vehicle State model, contract spec §5 (pins Phase 0.2 Part 19 exactly) — a per-property
 * record that keeps desired / current / reported / verified as separate views so a
 * discrepancy is representable, never silently overwritten (Phase 0.2 Part 19, Scenario H).
 * UI and the Response Generator prefer [verified] when present; only a [VerificationState]
 * of MATCHED licenses success wording (spec §8 as amended by ADR-133).
 *
 * @property desired the last commanded target value, if any
 * @property current the adapter-known current value (always present)
 * @property reported the last value the vehicle reported, if any
 * @property verified the value confirmed by the verification engine, if any
 * @property consistent whether the reported and verified views agree
 * @property freshness UTC instant (ms precision) of the last observation
 * @property status closed set "FRESH" | "STALE" | "UNKNOWN"
 */
data class VehicleState(
    val schemaVersion: Int,
    val propertyId: String,
    val desired: Value?,
    val current: Value,
    val reported: Value?,
    val verified: Value?,
    val consistent: Boolean,
    val freshness: Instant,
    val status: StateStatus,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(propertyId.isNotBlank()) { "VehicleState.propertyId must not be blank" }
    }
}

/** spec §5: `status : "FRESH" | "STALE" | "UNKNOWN"` — closed set. */
enum class StateStatus { FRESH, STALE, UNKNOWN }

/**
 * spec §5: `VehicleStateSnapshot = Map<String, VehicleState>` keyed by propertyId —
 * the return type of `VehicleAdapter.getVehicleState()` (spec §12).
 */
typealias VehicleStateSnapshot = Map<String, VehicleState>
