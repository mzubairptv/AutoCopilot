package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * The L5-owned, argument-bound invocation, contract spec §2 (Phase 0.3 §7.1) — distinct from
 * [Intent]: this is what crosses into L6.
 *
 * Construction rule (spec §2, load-bearing): a `ToolCall` is only ever constructed AFTER L5's
 * schema validation succeeds — "schema validation | bad type | reject" happens BEFORE this
 * object exists, so there is no such thing as an invalid `ToolCall`, only a rejected
 * `Intent`. Nothing here structurally proves the validation happened; that obligation sits
 * with the caller (the L5 Intent Validator), and this type must never be constructed from
 * unvalidated argument maps.
 *
 * @property toolCallId RFC 4122 id (spec §0: UUID for every *Id field)
 * @property intentId FK — traceability back to the [Intent] that produced it
 * @property toolName must exist in the Tool Catalog (Part 4)
 * @property boundArguments fully schema-validated against the tool's [ToolSchema] (ADR-016:
 *   generic map, no per-tool generated classes)
 * @property requiredCapability single capability id this call maps to, from the catalog
 *   entry's CapabilityRequirement
 * @property safetyClassification copied from the Tool Catalog entry at call time, never
 *   re-derived later
 */
data class ToolCall(
    val schemaVersion: Int,
    val toolCallId: UUID,
    val intentId: UUID,
    val toolName: String,
    val boundArguments: Map<String, Value>,
    val requiredCapability: String,
    val safetyClassification: SafetyClassification,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(toolName.isNotBlank()) { "ToolCall.toolName must not be blank" }
        require(requiredCapability.isNotBlank()) { "ToolCall.requiredCapability must not be blank" }
    }
}
