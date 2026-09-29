package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * User-configurable knobs of the deterministic [PolicyEngine] (contract spec §7 /
 * Phase 0.5 §6): COMFORT / INFOTAINMENT / CONVENIENCE default to "no confirmation" but are
 * "user-configurable to true". READ_ONLY is never confirmable and SAFETY_RESTRICTED is
 * always confirmable — those two are structural (see [confirmationRequired]) and cannot be
 * overridden here.
 */
data class PolicyConfiguration(
    val confirmationRequiredOverrides: Set<SafetyClassification> = emptySet(),
) {
    init {
        val illegal = confirmationRequiredOverrides.intersect(
            setOf(SafetyClassification.READ_ONLY, SafetyClassification.SAFETY_RESTRICTED)
        )
        require(illegal.isEmpty()) {
            "Confirmation requirement for $illegal is structural (spec §7 / Phase 0.5 §6) " +
                "and must not be overridden"
        }
        require(SafetyClassification.SAFETY_CRITICAL !in confirmationRequiredOverrides) {
            "SAFETY_CRITICAL is not a valid policy input (ADR-008: no tool may ever carry it)"
        }
    }
}

/**
 * Deterministic, deny-by-default policy engine (L6), Phase 0 Refinement §28:
 * "Deny-by-default safety/permission gating — intent + capability -> allow/deny + reason".
 *
 * L6 does NOT trust upstream validation (Phase 0.2 Part 9): it re-derives everything from
 * the capability registry and the runtime permission state, never from any "already
 * validated" flag. Order of checks, each backed by a Phase 0.5 §4 invariant:
 *
 *  1. SAFETY_CRITICAL classification  -> rejected outright (defect; ADR-008 — no tool carries it)
 *  2. unknown / unsupported capability -> DENY (CAPABILITY_ERROR)
 *  3. action not permitted by capability -> DENY (CAPABILITY_ERROR)   [GET needs readable; SET/EXECUTE need writable]
 *  4. unknown / not granted permission  -> DENY (PERMISSION_ERROR)    [via fail-closed [classifyPermissionDenial],
 *     which IS the [computeGrantability] rule with the denial's reason preserved instead of
 *     discarded — the taxonomy of ADR-066; spec §7's wire reason stays PERMISSION_ERROR]
 *  5. argument type-conformance failure -> DENY (VALIDATION_ERROR)
 *  6. confirmation required             -> NEEDS_CONFIRMATION (fresh, never-reused correlation id)
 *  7. otherwise                         -> ALLOW (authorizationRef = decisionId, the FK the command carries)
 *
 * Command expiry and replay detection are command-lifecycle checks (roadmap §20, Sprint 2)
 * and intentionally not part of this Sprint 1 engine.
 */
class PolicyEngine(
    private val capabilityRegistry: CapabilityRegistry,
    private val configuration: PolicyConfiguration = PolicyConfiguration(),
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    fun evaluate(
        toolCallId: UUID,
        capabilityId: String,
        action: CommandAction,
        arguments: Map<String, Value>,
        safetyClassification: SafetyClassification,
        permissionState: PermissionState,
        confirmationSatisfied: Boolean = false,
    ): PolicyDecision {
        // 1. SAFETY_CRITICAL anywhere at runtime is itself a defect (spec §7 / ADR-008).
        if (safetyClassification == SafetyClassification.SAFETY_CRITICAL) {
            throw IllegalStateException(
                "PolicyEngine.evaluate: SafetyClassification.SAFETY_CRITICAL present at " +
                    "runtime is itself a defect (contract spec §7 / ADR-008)"
            )
        }

        // 2. Unknown capability -> DENY (fail-closed: the registry is the only truth source).
        val capability = capabilityRegistry.find(capabilityId)
            ?: return deny(toolCallId, ErrorType.CAPABILITY_ERROR, "Unknown capability '$capabilityId'")
        if (!capability.supported) {
            return deny(
                toolCallId,
                ErrorType.CAPABILITY_ERROR,
                "Capability '$capabilityId' exists in schema but is not supported on this vehicle",
            )
        }

        // 3. Action must be permitted by the capability's declared access mode.
        val actionAllowed = when (action) {
            CommandAction.GET -> capability.readable
            CommandAction.SET, CommandAction.EXECUTE -> capability.writable
        }
        if (!actionAllowed) {
            return deny(
                toolCallId,
                ErrorType.CAPABILITY_ERROR,
                "Capability '$capabilityId' does not permit action $action " +
                    "(readable=${capability.readable}, writable=${capability.writable})",
            )
        }

        // 4. Unknown permission -> DENY; not granted -> DENY (fail-closed via unknown -> false).
        //
        // The DECISION is unchanged — `classifyPermissionDenial` returns non-null on exactly the
        // states `computeGrantability` returns false for, and a matrix test pins that agreement
        // (ADR-066).
        // What changes is that the denial stops discarding WHY: "the driver refused the grant",
        // "this build is not privileged for it" and "the state is unknown" had been collapsing
        // into one sentence, and they have three different fixes (only the first is the driver's).
        // The reason rides this internal message; the wire reason stays the frozen
        // `ErrorType.PERMISSION_ERROR`, so spec §7 is untouched.
        //
        // The message is a DIAGNOSTIC, not driver-facing text: Phase 0.5 §21/§22 require structured
        // reason in, resource-rendered text out, so no member here carries English prose.
        val denial = classifyPermissionDenial(capability, permissionState)
        if (denial != null) {
            return deny(
                toolCallId,
                denial.errorType,
                "Capability '$capabilityId' is not grantable to this app at protection level " +
                    "${capability.protectionLevel} — $denial",
            )
        }

        // 5. Invalid argument -> DENY: every supplied value must type-conform to the
        //    capability's dataType. Range/requiredness checks belong to the ToolSchema
        //    validation step (spec §3 / Part 8, Sprint 2).
        val invalid = arguments.filter { (key, value) -> !value.conformsTo(capability.dataType) }
        if (invalid.isNotEmpty()) {
            return deny(
                toolCallId,
                ErrorType.VALIDATION_ERROR,
                "Arguments ${invalid.keys} do not type-conform to dataType " +
                    "${capability.dataType.wire} of capability '$capabilityId'",
            )
        }

        // 6. Confirmation policy (spec §7 / Phase 0.5 §6): deterministic, tied to the exact
        //    pending request via a fresh correlation id that must never be reused.
        //
        //    confirmationSatisfied (Sprint 11, ADR-023 D2) closes the §13.2 pairing: after
        //    USER_CONFIRMS(correlationId) matches the pending entry, the re-driven
        //    evaluation must not ask again (the spec machine says EXECUTE(A), not
        //    re-confirm forever). The flag represents exactly that consumed confirmation —
        //    nothing else. It defaults to false and is set in production ONLY by the
        //    :tooling path that first consumed a matching pending entry, so the gate can
        //    never be skipped without a real §13.2 match.
        val needsConfirmation = confirmationRequired(safetyClassification) ||
            safetyClassification in configuration.confirmationRequiredOverrides
        if (needsConfirmation && !confirmationSatisfied) {
            return PolicyDecision(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                decisionId = idGenerator(),
                toolCallId = toolCallId,
                outcome = PolicyOutcome.NEEDS_CONFIRMATION,
                denyReason = null,
                confirmationCorrelationId = idGenerator(),
                authorizationRef = null,
                timestamp = clock(),
            )
        }

        // 7. ALLOW. authorizationRef is the FK to THIS decision (spec §6/§7) and is what a
        //    subsequent VehicleCommand.authorizationRef must carry.
        val decisionId = idGenerator()
        return PolicyDecision(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            decisionId = decisionId,
            toolCallId = toolCallId,
            outcome = PolicyOutcome.ALLOW,
            denyReason = null,
            confirmationCorrelationId = null,
            authorizationRef = decisionId,
            timestamp = clock(),
        )
    }

    private fun deny(toolCallId: UUID, reason: ErrorType, internalDetail: String): PolicyDecision =
        PolicyDecision(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            decisionId = idGenerator(),
            toolCallId = toolCallId,
            outcome = PolicyOutcome.DENY,
            denyReason = reason,
            confirmationCorrelationId = null,
            authorizationRef = null,
            timestamp = clock(),
        ).also {
            // internalDetail is logged only, never shown to the user (Part 21); it is kept
            // out of the wire object and surfaced through the structured-logging seam.
            logInternalDetail(it, reason, internalDetail)
        }

    /**
     * Structured-logging seam (Phase 0 Refinement §19 observability; Part 21 propagation).
     * Kept minimal in Sprint 1: default is a no-op sink; production wiring is a later-sprint
     * concern. Not user-facing.
     */
    internal var internalDetailSink: ((PolicyDecision, ErrorType, String) -> Unit)? = null

    private fun logInternalDetail(decision: PolicyDecision, reason: ErrorType, detail: String) {
        internalDetailSink?.invoke(decision, reason, detail)
    }
}
