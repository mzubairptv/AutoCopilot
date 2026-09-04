package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * A requested write/action, contract spec §6 (pins Phase 0.5 §5 and Phase 0.2 Part 3/21).
 *
 * @property commandId RFC 4122 id (spec §0: UUID for every *Id field)
 * @property correlationId links to `VehicleEvent` confirmations (Part 4/20)
 * @property capability the [VehicleCapability.id] this command targets
 * @property action closed set "GET" | "SET" | "EXECUTE"
 * @property arguments generic argument map (ADR-016) — shape-checked against the Tool
 *   Catalog (spec §3, Sprint 2), never duplicated as typed classes
 * @property authorizationRef FK to the [PolicyDecision] that allowed this — no ref, no
 *   execution (Phase 0.5 §5). Pinned non-nullable: a command without an authorization
 *   reference cannot exist, structurally.
 * @property timeout milliseconds
 */
data class VehicleCommand(
    val schemaVersion: Int,
    val commandId: UUID,
    val correlationId: UUID,
    val capability: String,
    val action: CommandAction,
    val arguments: Map<String, Value>,
    val safetyClassification: SafetyClassification,
    val authorizationRef: UUID,
    val timestamp: Instant,
    val timeout: Int,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(capability.isNotBlank()) { "VehicleCommand.capability must not be blank" }
        require(timeout > 0) { "VehicleCommand.timeout must be positive (ms), was: $timeout" }
    }
}

/** spec §6: `action : "GET" | "SET" | "EXECUTE"` — closed set. */
enum class CommandAction {
    GET,
    SET,
    EXECUTE;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): CommandAction = parseClosedEnum(raw, "CommandAction")
    }
}
