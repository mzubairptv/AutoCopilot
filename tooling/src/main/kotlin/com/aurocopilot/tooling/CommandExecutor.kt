package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.PolicyEngine
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.ToleranceConfiguration
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VerificationEngine
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.domain.classifyPermissionDenial
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import java.time.Instant
import java.util.UUID

/**
 * The deterministic command executor (Sprint 10, roadmap §14 Phase 10 "System Integration";
 * ADR-022 D1): the PRODUCTION caller that drives the freeze-§8 chain end to end —
 *
 * ```text
 * validated ToolCall
 *   -> Policy (capability / permission / authorization, Phase 0.5 §5)
 *   -> VehicleCommand (authorizationRef FK, timestamp, timeout)
 *   -> CommandLifecycleTracker register/advance (replay + expiry refused, §4)
 *   -> adapter.executeCommand
 *   -> fresh observe
 *   -> VerificationEngine against the requested target
 *   -> VerificationRecord  ->  CommandResult
 * ```
 *
 * "No shortcut may be introduced during implementation" (freeze §8): there is no path from a
 * ToolCall to an execution claim that bypasses policy, lifecycle, or verification — the
 * methods below are the only way out, and every way out is a typed [CommandResult]. Read-only
 * (GET) requests take the read branch (no execution, no write lifecycle).
 *
 * The concrete [VehicleAdapter] and [PermissionState] are CALLER-BOUND ports (mock in tests;
 * the future `:app` binds AAOS/OEM) — this module never gains a `:vehicle-integration`
 * dependency (Part 27, ADR-022 D1).
 *
 * Audit (ADR-022 D2): policy DENY -> §23 PERMISSION_DENIAL (PERMISSION_ERROR reason) or
 * POLICY_DENIAL; a post-execution verification outcome other than MATCHED/CLOSE_MATCH ->
 * VERIFICATION_MISMATCH. Replay/expiry refusals are audited by [CommandLifecycleTracker]
 * itself (Sprint 8) — never double-emitted here. This closes ADR-021 D2's DESIGNED rows.
 *
 * Success wording (ADR-022 D3): only [CommandResult.Verified] carries a record that
 * [com.aurocopilot.domain.licensesSuccessClaim] accepts — downstream responders may speak
 * command-*outcome* success ONLY from that result; every other outcome is a fallback/denial.
 *
 * @param timeoutMillis default command deadline (ms) — Phase 0.2 Part 3/21: a command must
 *   carry a deadline; the value is an MVP constant seam, tuned in the app/AAOS phase.
 */
class CommandExecutor(
    private val adapter: VehicleAdapter,
    private val capabilityRegistry: CapabilityRegistry,
    private val permissionState: PermissionState,
    private val verification: VerificationEngine = VerificationEngine(ToleranceConfiguration.PROVISIONAL),
    private val lifecycle: CommandLifecycleTracker = CommandLifecycleTracker(),
    private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
    private val audit: SecurityAuditLog? = null,
    /**
     * Sprint 14 (ADR-027): the policy configuration seam, ADDITIVE with the spec-default
     * value. The default keeps every existing behavior identical (no classification
     * requires confirmation). Binding `confirmationRequiredOverrides` (e.g. COMFORT —
     * "user-configurable to true", Phase 0.5 §6) is how a NEEDS_CONFIRMATION decision
     * ever arises on the main path; previously the lazy engine used the bare default,
     * so §13.2 could not trigger at the composed rung.
     */
    private val policyConfiguration: PolicyConfiguration = PolicyConfiguration(),
) {

    /**
     * Executes one validated [ToolCall] as [action] against its required capability. For a
     * write/action (SET/EXECUTE), [targetValue] is the value the command must be verified
     * against. Read requests (GET) return the observed value without execution.
     */
    fun execute(toolCall: ToolCall, action: CommandAction, targetValue: Value?): CommandResult =
        // Single-flight (Sprint 11, ADR-023 D3; closes ADR-022's concurrency risk note):
        // one command's lifecycle transitions must never interleave with another's. The
        // MVP posture is one-voice-at-a-time (roadmap §29); the monitor serializes the
        // whole chain — including the adapter call — so two concurrent callers can never
        // race between register/advance and the terminal transition. Reentrant for the
        // same thread (§13.2's confirm path re-enters through executeConfirmed).
        synchronized(executionLock) {
            executeLocked(toolCall, action, targetValue)
        }

    /**
     * The §13.2 confirm arm's executor entry (Sprint 11, ADR-023 D2). NOT public API —
     * `internal` to `:tooling`, and reachable only with a [consumed] pending-confirmation
     * result, which can only be produced by [ConfirmationCorrelationRegistry.consume] —
     * the single-use, discard-on-mismatch §13.2 match. That consumed object IS the proof
     * the user confirmed THIS call; there is no other way in.
     *
     * The re-driven evaluation passes `confirmationSatisfied = true` — satisfying exactly
     * that one policy gate (the confirmation must not ask again; spec §13.2 says
     * EXECUTE(A), not re-confirm forever). EVERY other gate re-runs in full: capability,
     * permission, argument validation, the command lifecycle, and verification — the
     * user's "yes" never caches an ALLOW, and the success claim is still verification-gated.
     */
    internal fun executeAfterConfirmation(
        consumed: ConfirmationCorrelationRegistry.PendingConfirmationResult,
        action: CommandAction,
        targetValue: Value?,
    ): CommandResult {
        if (action == CommandAction.GET) {
            require(targetValue == null) { "GET requests carry no verification target" }
        } else {
            require(targetValue != null) {
                "SET/EXECUTE requests require a targetValue to verify against (Phase 0.5 §4)"
            }
        }
        return synchronized(executionLock) {
            executeLocked(
                toolCall = consumed.toolCall,
                action = action,
                targetValue = targetValue,
                confirmationSatisfied = true,
            )
        }
    }

    private fun executeLocked(
        toolCall: ToolCall,
        action: CommandAction,
        targetValue: Value?,
        confirmationSatisfied: Boolean = false,
    ): CommandResult {
        require(action != CommandAction.GET || targetValue == null) { "GET requests carry no verification target" }
        if (action == CommandAction.GET) {
            return read(toolCall)
        }
        require(targetValue != null) { "SET/EXECUTE requests require a targetValue to verify against (Phase 0.5 §4)" }

        val decision = policyDecision(toolCall, action, confirmationSatisfied)
        return when (decision.outcome) {
            PolicyOutcome.DENY -> {
                auditDenial(decision, toolCall)
                CommandResult.Denied(decision, permissionDenialFor(decision, toolCall))
            }
            PolicyOutcome.NEEDS_CONFIRMATION -> CommandResult.ConfirmationRequired(decision)
            PolicyOutcome.ALLOW -> write(toolCall, action, decision, targetValue)
        }
    }

    /** Read branch: policy-gated GET, no execution, no write lifecycle (Part 3 read path). */
    private fun read(toolCall: ToolCall): CommandResult {
        val decision = policyDecision(toolCall, CommandAction.GET)
        if (decision.outcome == PolicyOutcome.DENY) {
            auditDenial(decision, toolCall)
            return CommandResult.Denied(decision, permissionDenialFor(decision, toolCall))
        }
        return try {
            CommandResult.ReadResult(
                toolCallId = toolCall.toolCallId,
                observed = adapter.getProperty(toolCall.requiredCapability),
            )
        } catch (failure: Exception) {
            CommandResult.Refused(RefusalReason.OBSERVATION_FAILED, commandId = null)
        }
    }

    private fun write(
        toolCall: ToolCall,
        action: CommandAction,
        decision: PolicyDecision,
        targetValue: Value,
    ): CommandResult {
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = idGenerator(),
            correlationId = idGenerator(),
            capability = toolCall.requiredCapability,
            action = action,
            arguments = toolCall.boundArguments,
            safetyClassification = toolCall.safetyClassification,
            authorizationRef = requireNotNull(decision.authorizationRef) {
                "CommandExecutor: ALLOW without authorizationRef is structurally impossible (Phase 0.5 §5)"
            },
            timestamp = clock(),
            timeout = timeoutMillis,
        )

        // Lifecycle pre-execution gates (freeze §8 — no shortcut): CREATED -> VALIDATED ->
        // POLICY_CHECKED -> AUTHORIZED -> EXECUTING. Replay/expiry refusals surface as the
        // tracker's typed exceptions — replay is audited there (Sprint 8); an expired
        // command is moved to the terminal DENIED via denyForExpiry (which audits the §4
        // EXPIRED_COMMAND row) before refusing.
        try {
            lifecycle.register(command)
            lifecycle.transition(command.commandId, CommandLifecycleState.VALIDATED)
            lifecycle.transition(command.commandId, CommandLifecycleState.POLICY_CHECKED)
            lifecycle.transition(command.commandId, CommandLifecycleState.AUTHORIZED)
            lifecycle.transition(command.commandId, CommandLifecycleState.EXECUTING)
        } catch (e: CommandReplayException) {
            return CommandResult.Refused(RefusalReason.REPLAYED, command.commandId)
        } catch (e: CommandExpiredException) {
            lifecycle.denyForExpiry(command.commandId) // audited: POLICY_DENIAL EXPIRED_COMMAND
            return CommandResult.Refused(RefusalReason.EXPIRED, command.commandId)
        } catch (e: CommandLifecycleException) {
            return CommandResult.Refused(RefusalReason.INVALID_LIFECYCLE, command.commandId)
        }

        val execution = try {
            adapter.executeCommand(command)
        } catch (failure: Exception) {
            lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.EXECUTION_FAILED)
            return CommandResult.Refused(RefusalReason.EXECUTION_FAILED, command.commandId)
        }
        if (execution.outcome != CommandOutcome.REPORTED_SUCCESS) {
            lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.EXECUTION_FAILED)
            return CommandResult.Refused(RefusalReason.EXECUTION_FAILED, command.commandId)
        }
        lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.REPORTED)
        lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.VERIFYING)

        // Observe + verify (§8: verification — not the ACK — licenses success).
        val observed = try {
            adapter.getProperty(toolCall.requiredCapability)
        } catch (failure: Exception) {
            // §26 "execution ACK but no verification -> no success claim": observation
            // unavailable lands in UNKNOWN — never a success.
            return finishUnverified(command, targetValue, VerificationState.UNKNOWN, observed = null)
        }
        val toleranceClass = toleranceClassFor(toolCall.requiredCapability)
        val state = verification.verify(targetValue, observed, toleranceClass)
        return when (state) {
            VerificationState.MATCHED, VerificationState.CLOSE_MATCH ->
                finishVerified(command, targetValue, state, toleranceClass, observed)

            else -> {
                // §23 VERIFICATION_MISMATCH: a real observation resolved to MISMATCH (the
                // only other verify() outcome) — audited by the executor, the caller that
                // OWNS the outcome (ADR-021 D2 / ADR-022 D2).
                audit?.record(
                    SecurityEvent.of(
                        type = SecurityEventType.VERIFICATION_MISMATCH,
                        occurredAt = clock(),
                        correlationId = command.commandId,
                        errorType = ErrorType.STATE_VERIFICATION_ERROR,
                    )
                )
                finishUnverified(command, targetValue, state, observed)
            }
        }
    }

    private fun finishVerified(
        command: VehicleCommand,
        target: Value,
        state: VerificationState,
        toleranceClass: ToleranceClass,
        observed: Value,
    ): CommandResult {
        lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.VERIFIED)
        val record = recordOf(command, target, state, toleranceClass, observed)
        return CommandResult.Verified(command = command, record = record)
    }

    private fun finishUnverified(
        command: VehicleCommand,
        target: Value,
        state: VerificationState,
        observed: Value?,
    ): CommandResult {
        lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.EXECUTION_FAILED)
        val record = recordOf(command, target, state, toleranceClassFor(command.capability), observed)
        return CommandResult.ExecutedUnverified(command = command, record = record)
    }

    /**
     * Builds the terminal [VerificationRecord] strictly through the sanctioned paths
     * (ADR-018 D4): a real observation resolves via [VerificationRecord.withObservation]
     * (MATCHED / CLOSE_MATCH / MISMATCH must carry the observed value); the
     * observation-less UNKNOWN terminal walks PENDING -> UNKNOWN directly. Bare `copy()`
     * resolution is never used.
     */
    private fun recordOf(
        command: VehicleCommand,
        target: Value,
        state: VerificationState,
        toleranceClass: ToleranceClass,
        observed: Value?,
    ): VerificationRecord {
        val now = clock()
        val pending = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.BOUNDED_POLLING,
            targetValue = target,
            toleranceClass = toleranceClass,
            startedAt = command.timestamp,
        )
        return when (state) {
            VerificationState.MATCHED, VerificationState.CLOSE_MATCH, VerificationState.MISMATCH ->
                pending.transitionTo(VerificationState.OBSERVING, now)
                    .withObservation(observed, state, now)

            VerificationState.UNKNOWN, VerificationState.STALE ->
                pending.transitionTo(state, now)

            else ->
                throw IllegalStateException(
                    "CommandExecutor: verification record cannot resolve to non-terminal $state"
                )
        }
    }

    private fun policyDecision(
        toolCall: ToolCall,
        action: CommandAction,
        confirmationSatisfied: Boolean = false,
    ): PolicyDecision =
        policy.evaluate(
            toolCallId = toolCall.toolCallId,
            capabilityId = toolCall.requiredCapability,
            action = action,
            arguments = toolCall.boundArguments,
            safetyClassification = toolCall.safetyClassification,
            permissionState = permissionState,
            confirmationSatisfied = confirmationSatisfied,
        )

    /**
     * The typed why of a permission denial, recomputed at the OUTCOME seam (ADR-067) so it can
     * travel to the surface: which of [DenyReason]'s three members this denial is, or `null`
     * when the refusal was not a permission one.
     *
     * ## Why this is re-derived instead of carried on the decision
     *
     * [PolicyDecision] is a WIRE type and its `denyReason` is spec §7's frozen four
     * (`POLICY_ERROR | PERMISSION_ERROR | CAPABILITY_ERROR | VALIDATION_ERROR`); ADR-066 settled
     * that the finer taxonomy does NOT cross the wire, so there is no field on the decision to
     * read it from. [classifyPermissionDenial] is a pure function of the capability and the
     * permission state — both of which this executor already owns — so applying it here yields
     * exactly the member the engine classified at its step 4, with no hidden channel between
     * them.
     *
     * That last sentence is a claim about two call sites of one function, and it is held by two
     * tests rather than by this comment: `DenyReasonTest` pins the classifier itself over the
     * whole protection-level × permission-state matrix, and `CommandExecutorTest` pins the member
     * reaching this seam against an explicit expectation per scenario. (ADR-066's F1 is the reason
     * this KDoc does not say "by construction": the two are independent call sites, and they agree
     * because tests say so.)
     *
     * A `null` decision reason means the denial never was a grantability question (unknown /
     * unsupported capability, wrong action for the access mode, malformed arguments), and the
     * taxonomy deliberately has nothing to say about those.
     */
    private fun permissionDenialFor(decision: PolicyDecision, toolCall: ToolCall): DenyReason? {
        if (decision.denyReason != ErrorType.PERMISSION_ERROR) return null
        val capability = capabilityRegistry.find(toolCall.requiredCapability) ?: return null
        return classifyPermissionDenial(capability, permissionState)
    }

    private fun auditDenial(decision: PolicyDecision, toolCall: ToolCall) {
        val type = if (decision.denyReason == ErrorType.PERMISSION_ERROR) {
            SecurityEventType.PERMISSION_DENIAL
        } else {
            SecurityEventType.POLICY_DENIAL
        }
        audit?.record(
            SecurityEvent.of(
                type = type,
                occurredAt = clock(),
                correlationId = toolCall.toolCallId,
                errorType = decision.denyReason,
            )
        )
    }

    private fun toleranceClassFor(capabilityId: String): ToleranceClass {
        val dataType = capabilityRegistry.all.firstOrNull { it.id == capabilityId }?.dataType
        return if (dataType == CapabilityDataType.FLOAT || dataType == CapabilityDataType.INT) {
            ToleranceClass.NUMERIC_TOLERANCE
        } else {
            ToleranceClass.EXACT_MATCH
        }
    }

    private fun CommandLifecycleTracker.transitionOrEscape(commandId: UUID, target: CommandLifecycleState) {
        try {
            transition(commandId, target)
        } catch (ignored: CommandLifecycleException) {
            // The record's terminal state is authoritative for the result; a lifecycle
            // escape on the post-execution path must never turn a verdict into an exception.
        }
    }

    /** Single-flight monitor for [execute] (Sprint 11, ADR-023 D3). */
    private val executionLock = Any()

    private val policy: PolicyEngine by lazy {
        PolicyEngine(capabilityRegistry, policyConfiguration, idGenerator = idGenerator, clock = clock)
    }

    companion object {
        /** MVP command deadline (ms); a constant seam, tuned in the app/AAOS phase. */
        const val DEFAULT_TIMEOUT_MILLIS: Int = 10_000
    }
}

/**
 * Why a command ended the way it did (ADR-022). Only [CommandResult.Verified] licenses
 * success wording — see [com.aurocopilot.domain.licensesSuccessClaim] on its record
 * (Phase 0.5 §14).
 */
sealed interface CommandResult {
    /** Executed and the fresh observation MATCHED/CLOSE_MATCH the target — the ONLY success-claimable result. */
    data class Verified(val command: VehicleCommand, val record: VerificationRecord) : CommandResult

    /** Executed (ACK received) but verification is not MATCHED/CLOSE_MATCH — NO success claim (Phase 0.5 §4). */
    data class ExecutedUnverified(val command: VehicleCommand, val record: VerificationRecord) : CommandResult

    /** Read-only request resolved to the current value; nothing was executed. */
    data class ReadResult(val toolCallId: UUID, val observed: Value) : CommandResult

    /**
     * Policy refused the call (capability/permission/validation — see the decision's denyReason).
     *
     * [permissionDenial] is the ADR-066 taxonomy member a PERMISSION denial carries to the
     * surface, and `null` for every other refusal — the classification answers "why is this
     * capability not grantable", so a capability or validation denial has no member to name
     * (ADR-067). It is a required parameter rather than a defaulted one, so a future deny site
     * must state what it knows instead of silently inheriting a `null` that reads like "no
     * reason".
     *
     * It is deliberately NOT called `denyReason`: that name belongs to the WIRE field one property
     * up ([PolicyDecision.denyReason], spec §7's frozen `ErrorType`), and a field called
     * `denyReason` holding a [DenyReason] would make `denied.denyReason` and
     * `denied.decision.denyReason` look like the same fact in two spellings when they are the two
     * vocabularies this whole rung exists to keep apart.
     */
    data class Denied(val decision: PolicyDecision, val permissionDenial: DenyReason?) : CommandResult

    /** Policy requires user confirmation (Phase 0.5 §7); the UI confirms via the decision's correlation id. */
    data class ConfirmationRequired(val decision: PolicyDecision) : CommandResult

    /** The chain refused before or during execution (replay/expiry/execution/observation failure). */
    data class Refused(val reason: RefusalReason, val commandId: UUID?) : CommandResult
}

/** Closed refusal taxonomy for [CommandResult.Refused] (ADR-022; Phase 0.5 §4/§26 rows). */
enum class RefusalReason {
    REPLAYED,
    EXPIRED,
    INVALID_LIFECYCLE,
    EXECUTION_FAILED,
    OBSERVATION_FAILED,

    /** Sprint 11 (ADR-023 D2, spec §13.2): no pending confirmation matched the correlation id — DISCARD, nothing executed. */
    CONFIRMATION_NOT_PENDING,
}
