package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * L6 output, contract spec §7 (pins Phase 0.2 Part 4/6 and Phase 0.5 §5–7).
 *
 * Field-presence invariants from the spec are enforced at construction:
 *  - [denyReason] present iff [outcome] == DENY, and restricted to
 *    POLICY_ERROR | PERMISSION_ERROR | CAPABILITY_ERROR | VALIDATION_ERROR
 *  - [confirmationCorrelationId] present iff [outcome] == NEEDS_CONFIRMATION — the
 *    Phase 0.5 §7 binding token; a later unrelated request must never reuse this id
 *  - [authorizationRef] present iff [outcome] == ALLOW — becomes
 *    `VehicleCommand.authorizationRef` (an FK back to this decision)
 */
data class PolicyDecision(
    val schemaVersion: Int,
    val decisionId: UUID,
    val toolCallId: UUID,
    val outcome: PolicyOutcome,
    val denyReason: ErrorType?,
    val confirmationCorrelationId: UUID?,
    val authorizationRef: UUID?,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        when (outcome) {
            PolicyOutcome.ALLOW -> {
                check(denyReason == null) { "ALLOW must not carry denyReason" }
                check(confirmationCorrelationId == null) {
                    "ALLOW must not carry confirmationCorrelationId"
                }
                check(authorizationRef != null) { "ALLOW must carry authorizationRef" }
            }
            PolicyOutcome.DENY -> {
                check(denyReason != null) { "DENY must carry denyReason" }
                check(denyReason in DENY_REASONS) {
                    "denyReason must be one of $DENY_REASONS per contract spec §7, was: $denyReason"
                }
                check(confirmationCorrelationId == null) {
                    "DENY must not carry confirmationCorrelationId"
                }
                check(authorizationRef == null) { "DENY must not carry authorizationRef" }
            }
            PolicyOutcome.NEEDS_CONFIRMATION -> {
                check(denyReason == null) { "NEEDS_CONFIRMATION must not carry denyReason" }
                check(confirmationCorrelationId != null) {
                    "NEEDS_CONFIRMATION must carry confirmationCorrelationId (Phase 0.5 §7)"
                }
                check(authorizationRef == null) {
                    "NEEDS_CONFIRMATION must not carry authorizationRef"
                }
            }
        }
    }

    companion object {
        /** spec §7 restriction on [PolicyDecision.denyReason]. */
        val DENY_REASONS: Set<ErrorType> = setOf(
            ErrorType.POLICY_ERROR,
            ErrorType.PERMISSION_ERROR,
            ErrorType.CAPABILITY_ERROR,
            ErrorType.VALIDATION_ERROR,
        )
    }
}

/** spec §7: `outcome : "ALLOW" | "DENY" | "NEEDS_CONFIRMATION"` — closed set. */
enum class PolicyOutcome {
    ALLOW,
    DENY,
    NEEDS_CONFIRMATION;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): PolicyOutcome = parseClosedEnum(raw, "PolicyOutcome")
    }
}

/**
 * spec §7: `enum SafetyClassification { READ_ONLY, COMFORT, INFOTAINMENT, CONVENIENCE,
 * SAFETY_RESTRICTED, SAFETY_CRITICAL }` — closed set. Also the tool-catalog classification
 * carried on `Tool` / `ToolCall` / `VehicleCommand` (spec §2, §3, §6).
 */
enum class SafetyClassification {
    READ_ONLY,
    COMFORT,
    INFOTAINMENT,
    CONVENIENCE,
    SAFETY_RESTRICTED,
    SAFETY_CRITICAL;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): SafetyClassification =
            parseClosedEnum(raw, "SafetyClassification")
    }
}

/**
 * Confirmation-classification table, contract spec §7 (Phase 0.5 §6, pinned as the enum L6
 * switches on):
 *
 * ```
 * READ_ONLY, COMFORT, INFOTAINMENT, CONVENIENCE -> false (COMFORT/INFOTAINMENT/CONVENIENCE
 *                                                  are user-configurable to true)
 * SAFETY_RESTRICTED                             -> true, always
 * SAFETY_CRITICAL                               -> not applicable — no Tool Catalog entry can
 *                                                  carry this value (ADR-008); its presence
 *                                                  anywhere at runtime is itself a defect
 * ```
 *
 * SAFETY_CRITICAL is therefore REJECTED here rather than answered: presence at runtime is a
 * defect (fail-closed), never a value to coerce into a policy branch.
 */
fun confirmationRequired(classification: SafetyClassification): Boolean = when (classification) {
    SafetyClassification.READ_ONLY -> false
    SafetyClassification.COMFORT -> false
    SafetyClassification.INFOTAINMENT -> false
    SafetyClassification.CONVENIENCE -> false
    SafetyClassification.SAFETY_RESTRICTED -> true
    SafetyClassification.SAFETY_CRITICAL ->
        throw IllegalStateException(
            "SafetyClassification.SAFETY_CRITICAL present at runtime is itself a defect " +
                "(contract spec §7 / ADR-008: no tool may ever carry it)"
        )
}
