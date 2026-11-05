package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.PolicyEngine
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.SafetyClassification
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
 *   -> baseline read of the property (ADR-133; none means no write)
 *   -> VehicleCommand (authorizationRef FK, timestamp, timeout)
 *   -> CommandLifecycleTracker register/advance (replay + expiry refused, §4)
 *   -> adapter.executeCommand
 *   -> bounded settling: fresh observe, repeated until applied or the tool's window ends (ADR-133)
 *   -> VerificationEngine against the requested target AND the baseline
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
 * Audit (ADR-022 D2, ADR-133): policy DENY -> §23 PERMISSION_DENIAL (PERMISSION_ERROR reason) or
 * POLICY_DENIAL; a post-execution verification outcome other than a licensing MATCHED ->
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

    /**
     * ACR-N1 (the accepted ninth tool): the analytics answer seam. The `query_vehicle_analytics`
     * read executes through the SAME policy → authorize gates as every other GET and then
     * resolves through the bound source (the composition root binds the `:agent-analytics`
     * implementation — the GroupReadExecutor port shape). Unbound = fail-closed: the read
     * refuses rather than improvising an adapter read for an analytics tool.
     */
    private val analytics: AnalyticsQuerySource? = null,
    /** ADR-133: how long a tool's read-back may keep polling. Provisional until measured. */
    private val settleProfile: (toolName: String) -> SettleProfile = VerificationSettleProfiles::forTool,
    /** ADR-133: the wait between reads, injected so tests do not spend real time. */
    private val sleeper: (millis: Long) -> Unit = { Thread.sleep(it) },
) {

    /**
     * Executes one validated [ToolCall] as [action] against its required capability. For a
     * write/action (SET/EXECUTE), [targetValue] is the value the command must be verified
     * against. Read requests (GET) return the observed value without execution. [requestLanguage]
     * is the request's register, carried only so the analytics read renders in the register the
     * driver asked in (ACR-N1) — no other branch consults it.
     */
    fun execute(
        toolCall: ToolCall,
        action: CommandAction,
        targetValue: Value?,
        requestLanguage: Language? = null,
        /**
         * ADR-112 (S1): the request was SPOKEN. A spoken write is evaluated by the same policy
         * engine with COMFORT / INFOTAINMENT / CONVENIENCE confirmation switched on — the Phase
         * 0.5 §6 "user-configurable to true" knob — because a misheard number ("20" for "22")
         * would otherwise execute unasked. No recognizer confidence is calibrated yet, so none
         * can waive it (ACR-S1). Reads are unaffected; text and button input are unchanged.
         */
        spoken: Boolean = false,
    ): CommandResult =
        // Single-flight (Sprint 11, ADR-023 D3; closes ADR-022's concurrency risk note):
        // one command's lifecycle transitions must never interleave with another's. The
        // MVP posture is one-voice-at-a-time (roadmap §29); the monitor serializes the
        // whole chain — including the adapter call — so two concurrent callers can never
        // race between register/advance and the terminal transition. Reentrant for the
        // same thread (§13.2's confirm path re-enters through executeConfirmed).
        synchronized(executionLock) {
            executeLocked(toolCall, action, targetValue, requestLanguage, spoken = spoken)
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

    // (Analytics reads are GET-class, so the §13.2 confirm arm never reaches them and no
    // requestLanguage is needed here — the confirm path predates ACR-N1 and stays byte-identical.)

    private fun executeLocked(
        toolCall: ToolCall,
        action: CommandAction,
        targetValue: Value?,
        requestLanguage: Language? = null,
        confirmationSatisfied: Boolean = false,
        spoken: Boolean = false,
    ): CommandResult {
        require(action != CommandAction.GET || targetValue == null) { "GET requests carry no verification target" }
        if (action == CommandAction.GET) {
            return read(toolCall, requestLanguage)
        }
        require(targetValue != null) { "SET/EXECUTE requests require a targetValue to verify against (Phase 0.5 §4)" }

        val decision = policyDecision(toolCall, action, confirmationSatisfied, spoken)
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
    private fun read(toolCall: ToolCall, requestLanguage: Language? = null): CommandResult {
        if (toolCall.toolName == MvpToolCatalog.QUERY_VEHICLE_ANALYTICS.name) {
            return analyticsRead(toolCall, requestLanguage)
        }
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

    /**
     * ACR-N1: the analytics read — authorized FIRST, then resolved.
     *
     * Authorization. The entry's capability is the catalog's whole-vehicle group specifier
     * `"*"` (the same one `get_vehicle_state` carries), and the registry holds no capability
     * literally named `"*"` — so the single-capability gate would deny every analytics read as
     * an unknown capability, by construction (the defect the first cut of this arm shipped
     * with). The existing authorization for `"*"` is the group-read one (ADR-023 D1): resolve
     * the specifier against the registry's readable, supported members and ask the UNCHANGED
     * [PolicyEngine] about each one. An analytics answer is a roll-up over those signals, so it
     * is authorized iff at least one of them is: no member at all denies as a capability error
     * (the engine's own answer for `"*"`), and every member denied returns the first denial,
     * audited exactly as a single read's denial is. No policy-engine change, no second rule.
     *
     * Resolution. The bound kind argument is one of the twelve closed ids (the L5 validator's
     * closed enum saw to that before the ToolCall existed) and the implementation re-derives
     * its member strictly — an unknown id refuses rather than guessing a sibling (spec §0). No
     * analytics source bound (a graph with no analytics runnable) refuses as a stated
     * observation failure — never an adapter read for an analytics tool, never a crash.
     */
    private fun analyticsRead(toolCall: ToolCall, requestLanguage: Language?): CommandResult {
        analyticsDenial(toolCall)?.let { return it }
        val source = analytics ?: return CommandResult.Refused(RefusalReason.OBSERVATION_FAILED, commandId = null)
        val kind = when (val value = requireNotNull(toolCall.boundArguments["kind"]) {
            "CommandExecutor: the analytics read carries no 'kind' — the L5 validator requires it"
        }) {
            is Value.StringValue -> value.v
            else -> throw IllegalArgumentException(
                "CommandExecutor: the analytics 'kind' argument was decoded as ${value::class.simpleName}, " +
                    "not the expected string enum (ACR-N1)"
            )
        }
        // ADR-092: the kind's OWN sensors, on top of the group precondition above. An id outside the
        // closed twelve has no sensor set and refuses here (the source would refuse it too).
        val sensors = AnalyticsSensorRequirements.forKind(kind)
            ?: return CommandResult.Refused(RefusalReason.OBSERVATION_FAILED, commandId = null)
        if (sensors is AnalyticsSensors.AllOf) kindDenial(toolCall, sensors.ids)?.let { return it }
        return try {
            CommandResult.ReadResult(
                toolCallId = toolCall.toolCallId,
                observed = Value.StringValue(source.answer(kind, requestLanguage, toolCall.toolCallId).text),
            )
        } catch (failure: RuntimeException) {
            CommandResult.Refused(RefusalReason.OBSERVATION_FAILED, commandId = null)
        }
    }

    /**
     * The `"*"` group authorization for [analyticsRead]; null = authorized. Each member is asked
     * with NO arguments, as a group read's member is: the `kind` argument is a query selector,
     * not a value written to any property, so type-checking it against a member's data type
     * (policy step 5) would deny for a reason that has nothing to do with the read.
     */
    private fun analyticsDenial(toolCall: ToolCall): CommandResult.Denied? {
        val members = if (toolCall.requiredCapability == GroupReadExecutor.ALL_CAPABILITIES) {
            capabilityRegistry.all.filter { it.readable && it.supported }
        } else {
            listOfNotNull(capabilityRegistry.find(toolCall.requiredCapability))
        }
        if (members.isEmpty()) {
            val decision = policyDecision(toolCall, CommandAction.GET)
            auditDenial(decision, toolCall)
            return CommandResult.Denied(decision, permissionDenialFor(decision, toolCall))
        }
        var firstDenial: Pair<PolicyDecision, ToolCall>? = null
        for (member in members) {
            val memberCall = toolCall.copy(requiredCapability = member.id, boundArguments = emptyMap())
            val decision = policyDecision(memberCall, CommandAction.GET)
            if (decision.outcome != PolicyOutcome.DENY) return null
            if (firstDenial == null) firstDenial = decision to memberCall
        }
        val (decision, memberCall) = checkNotNull(firstDenial)
        auditDenial(decision, memberCall)
        return CommandResult.Denied(decision, permissionDenialFor(decision, memberCall))
    }

    /**
     * ADR-092: every sensor in [ids] that this vehicle exposes must be allowed — the first denial is
     * returned and audited exactly as a single read's is. A sensor the vehicle does not expose is
     * skipped: the answer cannot contain its data, so there is nothing to authorize.
     */
    private fun kindDenial(toolCall: ToolCall, ids: Set<String>): CommandResult.Denied? {
        for (id in ids.sorted()) {
            val member = capabilityRegistry.find(id)?.takeIf { it.readable && it.supported } ?: continue
            val memberCall = toolCall.copy(requiredCapability = member.id, boundArguments = emptyMap())
            val decision = policyDecision(memberCall, CommandAction.GET)
            if (decision.outcome == PolicyOutcome.DENY) {
                auditDenial(decision, memberCall)
                return CommandResult.Denied(decision, permissionDenialFor(decision, memberCall))
            }
        }
        return null
    }

    /**
     * ADR-092: the [AnalyticsSensorGate] the composition root binds into the narrator, so the rule
     * leg and the tool path ask the SAME policy engine the same question — "may [sensorId] be read,
     * with no arguments, as a READ_ONLY GET?" A denial is audited under [correlationId] (the turn),
     * exactly as the executor audits its own. No lock: the evaluation is a pure policy read.
     */
    fun analyticsSensorAccess(sensorId: String, correlationId: UUID): SensorAccess {
        val member = capabilityRegistry.find(sensorId)?.takeIf { it.readable && it.supported }
            ?: return SensorAccess.NOT_PRESENT
        val decision = policy.evaluate(
            toolCallId = correlationId,
            capabilityId = member.id,
            action = CommandAction.GET,
            arguments = emptyMap(),
            safetyClassification = SafetyClassification.READ_ONLY,
            permissionState = permissionState,
            confirmationSatisfied = false,
        )
        if (decision.outcome != PolicyOutcome.DENY) return SensorAccess.PERMITTED
        audit?.record(
            SecurityEvent.of(
                type = if (decision.denyReason == ErrorType.PERMISSION_ERROR) {
                    SecurityEventType.PERMISSION_DENIAL
                } else {
                    SecurityEventType.POLICY_DENIAL
                },
                occurredAt = clock(),
                correlationId = correlationId,
                errorType = decision.denyReason,
            )
        )
        return SensorAccess.DENIED
    }

    private fun write(
        toolCall: ToolCall,
        action: CommandAction,
        decision: PolicyDecision,
        targetValue: Value,
    ): CommandResult {
        // ADR-133: the write sends boundArguments and verification reads targetValue, so they must be
        // one value, or a write of A could be verified against B.
        require(targetValue in toolCall.boundArguments.values) {
            "CommandExecutor: the verification target is not among the written arguments of '${toolCall.toolName}'"
        }
        // ADR-133: without this reading no later one can show that the write changed anything, so an
        // unreadable property is refused before anything is written.
        val before = try {
            adapter.getProperty(toolCall.requiredCapability)
        } catch (failure: Exception) {
            return CommandResult.Refused(RefusalReason.OBSERVATION_FAILED, commandId = null)
        }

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
        val toleranceClass = toleranceClassFor(toolCall.toolName)
        // ADR-133: a call that outlasted the command's deadline ends here, whatever it returned.
        if (lifecycle.isExpired(command.commandId)) {
            return finishUnverified(command, targetValue, VerificationState.TIMEOUT, toleranceClass, observed = null)
        }
        lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.REPORTED)
        lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.VERIFYING)

        // Observe + verify (§8: verification — not the ACK — licenses success).
        val settled = settle(command, toolCall.toolName, before, targetValue, toleranceClass)
        return if (settled.state == VerificationState.MATCHED) {
            finishVerified(command, targetValue, toleranceClass, settled)
        } else {
            finishUnverified(command, targetValue, settled.state, toleranceClass, settled.observed)
        }
    }

    /** What the settling window ended on. [observed] is null exactly when no usable reading exists. */
    private data class Settled(val state: VerificationState, val observed: Value?, val alreadyAtTarget: Boolean = false)

    /**
     * ADR-133, Phase 0.3 §15.1's wait / read / compare / repeat: reads the vehicle until the write is shown
     * to have taken effect or the tool's window ends. It stops early only on proof. A value still moving, or
     * a read that failed, gets the rest of the window, and the verdict is what the LAST read shows:
     * MISMATCH or CLOSE_MATCH from a reading, UNKNOWN when that read failed or the wait was interrupted,
     * TIMEOUT when the command's own deadline passed.
     */
    private fun settle(
        command: VehicleCommand,
        toolName: String,
        before: Value,
        target: Value,
        toleranceClass: ToleranceClass,
    ): Settled {
        val profile = settleProfile(toolName)
        var last: Value? = null
        repeat(profile.maxReads) { attempt ->
            if (attempt > 0) {
                try {
                    sleeper(profile.pollMillis)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt() // not ours to clear: whoever interrupted still needs to see it
                    return Settled(VerificationState.UNKNOWN, observed = null)
                }
            }
            if (lifecycle.isExpired(command.commandId)) return Settled(VerificationState.TIMEOUT, observed = null)
            last = try {
                adapter.getProperty(command.capability)
            } catch (failure: Exception) {
                null
            }
            val reading = last
            if (reading != null) {
                val verdict = verification.verifyApplied(target, before, reading, toleranceClass)
                if (verdict.state == VerificationState.MATCHED) {
                    return Settled(VerificationState.MATCHED, reading, verdict.alreadyAtTarget)
                }
            }
        }
        // §26 "execution ACK but no verification -> no success claim".
        val reading = last ?: return Settled(VerificationState.UNKNOWN, observed = null)
        return Settled(verification.verifyApplied(target, before, reading, toleranceClass).state, reading)
    }

    /** ADR-133: [CommandResult.Verified] exists only for a command whose lifecycle really reached VERIFIED. */
    private fun finishVerified(
        command: VehicleCommand,
        target: Value,
        toleranceClass: ToleranceClass,
        settled: Settled,
    ): CommandResult {
        try {
            lifecycle.transition(command.commandId, CommandLifecycleState.VERIFIED)
        } catch (expired: CommandExpiredException) {
            return finishUnverified(command, target, VerificationState.TIMEOUT, toleranceClass, observed = null)
        } catch (illegal: CommandLifecycleException) {
            return finishUnverified(command, target, VerificationState.UNKNOWN, toleranceClass, observed = null)
        }
        val record = recordOf(command, target, VerificationState.MATCHED, toleranceClass, settled.observed)
        return CommandResult.Verified(command = command, record = record, alreadyAtTarget = settled.alreadyAtTarget)
    }

    /**
     * Every post-write outcome that is not a licensing MATCHED. §23 VERIFICATION_MISMATCH is audited by the
     * executor, the caller that OWNS the outcome (ADR-021 D2 / ADR-022 D2), for all of them (ADR-133): an
     * ACKed write the car does not confirm is the same event whatever the reason.
     */
    private fun finishUnverified(
        command: VehicleCommand,
        target: Value,
        state: VerificationState,
        toleranceClass: ToleranceClass,
        observed: Value?,
    ): CommandResult {
        audit?.record(
            SecurityEvent.of(
                type = SecurityEventType.VERIFICATION_MISMATCH,
                occurredAt = clock(),
                correlationId = command.commandId,
                errorType = ErrorType.STATE_VERIFICATION_ERROR,
            )
        )
        lifecycle.transitionOrEscape(command.commandId, CommandLifecycleState.EXECUTION_FAILED)
        val record = recordOf(command, target, state, toleranceClass, observed)
        return CommandResult.ExecutedUnverified(command = command, record = record)
    }

    /**
     * Builds the terminal [VerificationRecord] strictly through the sanctioned paths
     * (ADR-018 D4): a real observation resolves via [VerificationRecord.withObservation]
     * (MATCHED / CLOSE_MATCH / MISMATCH must carry the observed value); the
     * observation-less UNKNOWN terminal walks PENDING -> UNKNOWN directly and TIMEOUT walks
     * through OBSERVING with no value. Bare `copy()` resolution is never used. The strategy
     * states what ran: the §15.1 polling fallback (see [SettleProfile]).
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

            VerificationState.TIMEOUT ->
                pending.transitionTo(VerificationState.OBSERVING, now)
                    .withObservation(null, state, now)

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
        spoken: Boolean = false,
    ): PolicyDecision =
        (if (spoken) spokenPolicy else policy).evaluate(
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

    /**
     * ADR-133: the frozen catalog's own answer (spec §3.1): fan speed and volume are EXACT_MATCH, only
     * temperature is NUMERIC_TOLERANCE. A name outside the catalog gets the strictest class.
     */
    private fun toleranceClassFor(toolName: String): ToleranceClass =
        MvpToolCatalog.ALL.firstOrNull { it.name == toolName }?.verification?.toleranceClass
            ?: ToleranceClass.EXACT_MATCH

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

    /**
     * ADR-112: the SAME engine rules with every user-configurable class confirmable — the
     * configuration a driver could choose, applied to spoken writes. READ_ONLY never confirms and
     * SAFETY_RESTRICTED always does (structural, unchanged); SAFETY_CRITICAL has no tool (ADR-008).
     */
    private val spokenPolicy: PolicyEngine by lazy {
        PolicyEngine(
            capabilityRegistry,
            PolicyConfiguration(policyConfiguration.confirmationRequiredOverrides + SPOKEN_CONFIRMED),
            idGenerator = idGenerator,
            clock = clock,
        )
    }

    companion object {
        /** MVP command deadline (ms); a constant seam, tuned in the app/AAOS phase. */
        const val DEFAULT_TIMEOUT_MILLIS: Int = 10_000

        /** ADR-112: the classes a spoken write confirms (Phase 0.5 §6's user-configurable set). */
        val SPOKEN_CONFIRMED: Set<SafetyClassification> = setOf(
            SafetyClassification.COMFORT,
            SafetyClassification.INFOTAINMENT,
            SafetyClassification.CONVENIENCE,
        )
    }
}

/**
 * Why a command ended the way it did (ADR-022). Only [CommandResult.Verified] licenses
 * success wording — see [com.aurocopilot.domain.licensesSuccessClaim] on its record
 * (Phase 0.5 §14).
 */
sealed interface CommandResult {
    /**
     * Executed and a fresh observation MATCHED the target — the ONLY success-claimable result.
     * [alreadyAtTarget] (ADR-133): the vehicle was exactly there before the write, so the requested state
     * holds but nothing shows this write changed it, and a reply must not say it did.
     */
    data class Verified(
        val command: VehicleCommand,
        val record: VerificationRecord,
        val alreadyAtTarget: Boolean = false,
    ) : CommandResult

    /** Executed (ACK received) but verification is not MATCHED, CLOSE_MATCH included — NO success claim (ADR-133). */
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
