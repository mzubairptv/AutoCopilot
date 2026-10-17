package com.aurocopilot.tooling

import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.PolicyEngine
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.ToleranceConfiguration
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.VerificationEngine
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.tooling.mock.MockSlmOutput
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Integration Tests layer (Phase 0.2 Part 26; roadmap §20 "integration tests"): proves the
 * deterministic pipeline end-to-end, with NO model, NO voice, NO RAG, NO LangGraph, NO
 * android.car (roadmap §6's "Prove" list, satisfied with the Sprint 1 mock vehicle):
 *
 * ```
 * Intent -> ToolCall -> validation -> policy -> capability -> command -> execution -> verification
 * ```
 *
 * Pipeline semantics pinned here: a DENY policy outcome means NO VehicleCommand is ever
 * constructed (Phase 0.5 §5 "no ref, no execution" — VehicleCommand.authorizationRef is
 * structurally required, so a denied request cannot become a command); the lifecycle's
 * DENIED state covers commands that fail a gate AFTER authorization (e.g. a staleness
 * re-check), never un-authorized requests. Each stage's failure path terminates visibly
 * (no silent drops, Part 21). Per Phase 0 Refinement §9 the adapter's REPORTED_SUCCESS is
 * only an ACK — the success claim is licensed by the verification engine's MATCHED state
 * (spec §8), never by the ACK alone.
 */
class ToolProtocolIntegrationTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("integration-id-${idCounter++}".toByteArray())

    private val adapter = MockVehicleAdapter(clock = clock, idGenerator = { nextId() })
    private val capabilities = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
    private val tools = ToolRegistry()
    private val validator = IntentValidator(
        toolRegistry = tools,
        idGenerator = { nextId() },
        clock = clock,
    )
    private val slm = MockSlmOutput(idGenerator = { nextId() }, clock = clock)
    private val policy = PolicyEngine(
        capabilityRegistry = capabilities,
        idGenerator = { nextId() },
        clock = clock,
    )
    private val verification = VerificationEngine(ToleranceConfiguration.PROVISIONAL)
    private val lifecycle = CommandLifecycleTracker(clock = clock)

    /** Everything granted: the Phase 0 Refinement §9 "mock: yes" grantability posture. */
    private val permissions = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    /** Nothing granted: the fail-closed posture must deny. */
    private val noPermissions = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    /**
     * The L5->L7 binding step (Part 8's Argument Binder): the tool's schema-REQUIRED
     * parameters become the VehicleCommand's argument map (the mock vehicle writes one
     * property value per command; optional parameters like `zone` are execution hints).
     */
    private fun commandArguments(toolCall: ToolCall): Map<String, Value> {
        val tool = tools.lookup(toolCall.toolName)!!
        return toolCall.boundArguments.filterKeys { tool.schema.parameters.getValue(it).required }
    }

    /** L6 policy, then the L7 command — only an ALLOW may mint a command at all. */
    private fun evaluateAndBuildCommand(
        toolCall: ToolCall,
        permissionState: PermissionState = permissions,
    ): VehicleCommand {
        // L6 policy: deny-by-default re-derivation, never trusting the L5 validation.
        val decision = policy.evaluate(
            toolCallId = toolCall.toolCallId,
            capabilityId = toolCall.requiredCapability,
            action = CommandAction.SET,
            arguments = commandArguments(toolCall),
            safetyClassification = toolCall.safetyClassification,
            permissionState = permissionState,
        )
        assertEquals(PolicyOutcome.ALLOW, decision.outcome)
        return VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = nextId(),
            correlationId = nextId(),
            capability = toolCall.requiredCapability,
            action = CommandAction.SET,
            arguments = commandArguments(toolCall),
            safetyClassification = toolCall.safetyClassification,
            // No ref, no execution (Phase 0.5 §5): the command carries THIS decision's FK.
            authorizationRef = decision.authorizationRef!!,
            timestamp = now,
            timeout = 10_000,
        )
    }

    /** Drives the mock SLM -> L5 validation step for a scripted set-temperature request. */
    private fun validatedSetTemperatureCall(target: Double): ToolCall {
        val intent = slm.intent(
            toolName = "set_hvac_temperature",
            arguments = mapOf("temperature" to Value.NumberValue(target)),
            target = "HVAC",
            rawUtterance = "set the temperature to ${target.toInt()}",
        )
        assertEquals(IntentState.PARSED, intent.state)
        val accepted = validator.validate(intent) as IntentValidationResult.Accepted
        assertEquals(IntentState.VALID, accepted.intent.state)
        return accepted.toolCall
    }

    // ---- the full deterministic success chain ----

    @Test
    fun `utterance to verified vehicle change with no model in the loop`() {
        // 1. Mock SLM output (deterministic fixture, no model) -> 2. L5 validation -> ToolCall.
        val toolCall = validatedSetTemperatureCall(target = 24.0) // seed is 22.0: a real change

        // 3. Capability must be known (deterministic discovery, freeze principle 2).
        assertTrue(capabilities.isKnown(toolCall.requiredCapability))

        // 4. Policy ALLOW; the command carries the authorization FK and walks the lifecycle.
        val command = evaluateAndBuildCommand(toolCall)
        lifecycle.register(command)
        repeat(4) { lifecycle.advance(command.commandId) } // -> EXECUTING

        // 5. Execution against the mock vehicle (ACK, not success).
        val result = adapter.executeCommand(command)
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)

        // 6. Lifecycle: REPORTED -> VERIFYING, then deterministic verification.
        lifecycle.advance(command.commandId) // REPORTED
        lifecycle.advance(command.commandId) // VERIFYING

        var record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = now,
        )
        record = record.transitionTo(VerificationState.OBSERVING, now)
        val observed = adapter.getProperty(command.capability)
        record = record.transitionTo(
            verification.verify(record.targetValue, observed, record.toleranceClass),
            now,
        )
        assertEquals(VerificationState.MATCHED, record.state)
        assertTrue(licensesSuccessClaim(record))

        // 7. Only now is the lifecycle allowed to reach VERIFIED.
        lifecycle.advance(command.commandId)
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(command.commandId))

        // 8. The vehicle actually changed (observed through the adapter, not assumed).
        val state = adapter.getVehicleState().getValue(command.capability)
        assertEquals(Value.NumberValue(24.0), state.desired)
        assertEquals(Value.NumberValue(24.0), state.current)
        assertEquals(StateStatus.FRESH, state.status)
        // An adapter never self-verifies: `verified` is populated upstream only (Sprint 1 contract).
        assertNull(state.verified)
    }

    // ---- failure paths, each terminating visibly (no silent drops, Part 21) ----

    @Test
    fun `unknown tool terminates the turn at validation - nothing reaches policy or vehicle`() {
        val intent = slm.intent("set_interior_light") // not in the catalog (spec §3.1)
        val rejected = validator.validate(intent) as IntentValidationResult.Rejected
        assertEquals(IntentState.REJECTED, rejected.intent.state)
        // The chain stopped at L5 by construction: no command exists, nothing was registered.
        assertEquals(9, tools.all.size) // 8 frozen + the accepted ninth (ACR-N1)
    }

    @Test
    fun `the string "null" from the model is an unknown tool - the grammar is not the gate`() {
        // Sprint 18 (ADR-033): the decode shape now makes the four-character string "null"
        // undecodable for requestedTool. But that ADR's live probes show this converter SILENTLY
        // DROPS constraints it does not recognize, so the decode shape is a decode-shape
        // optimization and never the correctness gate (ADR-028 D2). If the string arrives anyway
        // — a dropped constraint, a different engine, a different prompt path — it must fail
        // closed here, exactly like any other name the catalog does not have.
        val intent = slm.intent("null")
        val rejected = validator.validate(intent) as IntentValidationResult.Rejected
        assertEquals(IntentState.REJECTED, rejected.intent.state)
        // Nothing reached policy or the vehicle: no command was minted for the refusal.
        assertEquals(9, tools.all.size) // 8 frozen + the accepted ninth (ACR-N1)
    }

    @Test
    fun `schema violation terminates at validation as INVALID`() {
        val intent = slm.intent(
            toolName = "set_hvac_temperature",
            arguments = mapOf("temperature" to Value.NumberValue(35.0)), // above the 16-30 bound
            target = "HVAC",
        )
        val rejected = validator.validate(intent) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, rejected.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, rejected.reason)
    }

    @Test
    fun `policy denial means no command is ever minted and the vehicle is untouched`() {
        val intent = slm.intent(
            toolName = "set_audio_volume",
            arguments = mapOf("level" to Value.NumberValue(50.0)),
            target = "AUDIO",
        )
        val accepted = validator.validate(intent) as IntentValidationResult.Accepted

        // The mock's catalog capabilities are NORMAL-protected (grantable by shape), so the
        // permission gate only bites at DANGEROUS protection level (spec §4 grantability
        // rule): promote audio volume to DANGEROUS for this scenario.
        val dangerousAudio = adapter.getCapabilities()
            .first { it.id == "AUDIO_VOLUME_CONTROL" }
            .copy(protectionLevel = com.aurocopilot.domain.ProtectionLevel.DANGEROUS)
        val localPolicy = PolicyEngine(
            capabilityRegistry = CapabilityRegistry().apply { refresh(listOf(dangerousAudio)) },
            idGenerator = { nextId() },
            clock = clock,
        )

        val decision = localPolicy.evaluate(
            toolCallId = accepted.toolCall.toolCallId,
            capabilityId = accepted.toolCall.requiredCapability,
            action = CommandAction.SET,
            arguments = commandArguments(accepted.toolCall),
            safetyClassification = accepted.toolCall.safetyClassification,
            permissionState = noPermissions,
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.PERMISSION_ERROR, decision.denyReason)
        assertNull(decision.authorizationRef)
        // DENY mints no command (no ref, no execution) — nothing to register, nothing to run.
        assertEquals(Value.NumberValue(20.0), adapter.getProperty("AUDIO_VOLUME_CONTROL"))
    }

    @Test
    fun `a gate failure after authorization fails the command closed to DENIED`() {
        // Authorized command enters the lifecycle...
        val command = evaluateAndBuildCommand(validatedSetTemperatureCall(target = 24.0))
        lifecycle.register(command)
        assertEquals(CommandLifecycleState.VALIDATED, lifecycle.advance(command.commandId))
        // ...then a pre-execution gate (e.g. required state went stale) fails it closed.
        assertEquals(
            CommandLifecycleState.DENIED,
            lifecycle.transition(command.commandId, CommandLifecycleState.DENIED),
        )
        assertTrue(lifecycle.isTerminal(command.commandId))
        assertEquals(Value.NumberValue(22.0), adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun `replaying the same command is refused by the lifecycle`() {
        val command = evaluateAndBuildCommand(validatedSetTemperatureCall(target = 24.0))
        lifecycle.register(command)
        assertFailsWith<CommandReplayException> { lifecycle.register(command) }
        assertEquals(CommandLifecycleState.CREATED, lifecycle.state(command.commandId))
    }

    @Test
    fun `expired command cannot be executed - deny closed instead`() {
        val command = evaluateAndBuildCommand(validatedSetTemperatureCall(target = 24.0))
            .copy(timeout = 1_000)
        lifecycle.register(command)
        lifecycle.advance(command.commandId) // VALIDATED
        now = t0.plusSeconds(2) // past the 1s deadline
        assertFailsWith<CommandExpiredException> { lifecycle.advance(command.commandId) }
        assertEquals(CommandLifecycleState.DENIED, lifecycle.denyForExpiry(command.commandId))
        // The vehicle state remains the pre-command seed.
        assertEquals(Value.NumberValue(22.0), adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun `mismatched observation resolves to MISMATCH and never licenses a success claim`() {
        val command = evaluateAndBuildCommand(validatedSetTemperatureCall(target = 24.0))
        lifecycle.register(command)
        repeat(4) { lifecycle.advance(command.commandId) } // -> EXECUTING
        adapter.executeCommand(command)
        // Adversarial observation standing in for a lagging vehicle (the deterministic mock
        // always applies writes immediately; a real lagging/rejected write is Fake-VHAL,
        // Sprint 3): the verification engine sees 27.0 against a 24.0 target — beyond even
        // the provisional CLOSE_MATCH band, so the only honest outcome is MISMATCH.
        val target = Value.NumberValue(24.0)
        val observed = Value.NumberValue(27.0)
        val outcome = verification.verify(target, observed, ToleranceClass.NUMERIC_TOLERANCE)
        assertEquals(VerificationState.MISMATCH, outcome)
        assertTrue(!licensesSuccessClaim(outcome))
        // Execution-stage failure terminates as EXECUTION_FAILED, never as DENIED.
        assertEquals(
            CommandLifecycleState.EXECUTION_FAILED,
            lifecycle.transition(command.commandId, CommandLifecycleState.EXECUTION_FAILED),
        )
    }

    @Test
    fun `a verification failure at VERIFYING lands the command in EXECUTION_FAILED with the MISMATCH record attached (ADR-018 D3)`() {
        val command = evaluateAndBuildCommand(validatedSetTemperatureCall(target = 24.0))
        lifecycle.register(command)
        repeat(4) { lifecycle.advance(command.commandId) } // -> EXECUTING
        adapter.executeCommand(command)
        lifecycle.advance(command.commandId) // REPORTED
        lifecycle.advance(command.commandId) // VERIFYING

        // Adversarial observation standing in for a lagging vehicle: 27.0 against a 24.0
        // target is beyond even the provisional CLOSE_MATCH band, so the engine's only
        // honest outcome is MISMATCH (the deterministic mock applied the write already; the
        // failed read is what a real lagging/rejected write produces — Fake VHAL, Sprint 3).
        val target = Value.NumberValue(24.0)
        val observed = Value.NumberValue(27.0)
        val outcome = verification.verify(target, observed, ToleranceClass.NUMERIC_TOLERANCE)
        assertEquals(VerificationState.MISMATCH, outcome)

        // The failure record is resolved through the sanctioned seam (ADR-018 D4): the
        // MISMATCH record carries what was observed, and licenses no success claim.
        val record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = target,
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = now,
        ).transitionTo(VerificationState.OBSERVING, now)
            .withObservation(observed, outcome, now)
        assertEquals(VerificationState.MISMATCH, record.state)
        assertEquals(observed, record.observedValue)
        assertTrue(!licensesSuccessClaim(record))

        // ADR-018 D3: the escape fires from VERIFYING directly — no detour through
        // EXECUTING — and the command terminates closed.
        assertEquals(
            CommandLifecycleState.EXECUTION_FAILED,
            lifecycle.transition(command.commandId, CommandLifecycleState.EXECUTION_FAILED),
        )
        assertTrue(lifecycle.isTerminal(command.commandId))
    }

    @Test
    fun `partial success resolves to CLOSE_MATCH - a claim may be made but the discrepancy is surfaced, never silent (Phase 0-3 15-5)`() {
        val command = evaluateAndBuildCommand(validatedSetTemperatureCall(target = 24.0))
        lifecycle.register(command)
        repeat(4) { lifecycle.advance(command.commandId) } // -> EXECUTING
        adapter.executeCommand(command)
        lifecycle.advance(command.commandId) // REPORTED
        lifecycle.advance(command.commandId) // VERIFYING

        // Adversarial observation: requested 24, the vehicle reports 23 — outside the
        // provisional tolerance (0.5) but inside the provisional CLOSE_MATCH band (2.0),
        // i.e. exactly Phase 0.3 §15.5's "couldn't confirm the exact value" case.
        val target = Value.NumberValue(24.0)
        val observed = Value.NumberValue(23.0)
        var record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = target,
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = now,
        ).transitionTo(VerificationState.OBSERVING, now)
        record = record.withObservation(
            observed,
            verification.verify(target, observed, ToleranceClass.NUMERIC_TOLERANCE),
            now,
        )
        // The observation is attached through the sanctioned seam (ADR-018 D4): one guarded
        // step resolves the record AND carries what was observed alongside what was
        // requested, so the Response Generator can surface the discrepancy rather than say
        // an unqualified "done".

        assertEquals(VerificationState.CLOSE_MATCH, record.state)
        // A claim may be made — but the wording gate alone is NOT the response: the record
        // must carry BOTH the requested target and the observed value so the Response
        // Generator can surface the discrepancy rather than say an unqualified "done".
        assertTrue(licensesSuccessClaim(record))
        assertEquals(target, record.targetValue)
        assertEquals(observed, record.observedValue)
        assertTrue(record.targetValue != record.observedValue)
        assertEquals(now, record.resolvedAt) // terminal => resolved at set (no dangling state)
        // The command did execute; only the license gate lets the lifecycle reach VERIFIED.
        lifecycle.advance(command.commandId)
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(command.commandId))
    }

    @Test
    fun `no tool call can exist for a safety-critical operation (ADR-008, end to end)`() {
        // The catalog cannot express it...
        assertNull(tools.lookup("engage_autonomous_driving"))
        assertNull(tools.lookup("apply_brakes"))
        // ...and the registry cannot be extended to express it.
        val forbidden = tools.lookup("set_hvac_temperature")!!.copy(
            name = "apply_brakes",
            capability = "BRAKING",
            safetyClassification = SafetyClassification.SAFETY_CRITICAL,
        )
        assertFailsWith<IllegalStateException> { tools.register(forbidden) }
        // ...and L6 rejects the classification outright even if a call were forged upstream.
        assertFailsWith<IllegalStateException> {
            policy.evaluate(
                toolCallId = nextId(),
                capabilityId = "HVAC_TEMPERATURE_CONTROL",
                action = CommandAction.SET,
                arguments = mapOf("temperature" to Value.NumberValue(22.0)),
                safetyClassification = SafetyClassification.SAFETY_CRITICAL,
                permissionState = permissions,
            )
        }
    }
}
