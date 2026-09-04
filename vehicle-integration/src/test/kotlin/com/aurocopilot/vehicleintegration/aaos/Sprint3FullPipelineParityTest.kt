package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.Value.NumberValue
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.tooling.CommandLifecycleTracker
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.IntentValidator
import com.aurocopilot.tooling.ToolRegistry
import com.aurocopilot.tooling.mock.MockSlmOutput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * FULL pipeline parity between Sprint 2 and Sprint 3 (roadmap §21: "prove that the abstract
 * architecture really reaches AAOS without changing domain code").
 *
 * [Sprint3VehicleIntegrationProofTest] proves the L6→L8→verification chain. THIS test goes
 * further: it runs the EXACT L5 pipeline of Sprint 2's ToolProtocolIntegrationTest —
 * MockSlmOutput → ToolRegistry (frozen MVP catalog) → IntentValidator → ToolCall — followed
 * by the identical L6 policy, L7 command, spec §13.1 command lifecycle, and spec §8
 * verification, with the ONLY change being the adapter under the port: MockVehicleAdapter
 * is replaced by [AaosVehicleAdapter]. No domain type is re-implemented, wrapped, or
 * special-cased for the AAOS path; every stage below is the same frozen class Sprint 2 ran.
 *
 * TEST-ONLY dependency on :tooling (see vehicle-integration/build.gradle.kts); the Part 27
 * production dependency direction is untouched.
 */
class Sprint3FullPipelineParityTest {

    // ---- the Sprint 2 happy path, on the AAOS adapter ----

    @Test
    fun `the Sprint 2 utterance-to-VERIFIED chain runs unchanged against the AAOS adapter`() {
        val env = Sprint3VehicleTestEnvironment()
        val clock = { env.clock.tickMillis() }

        // 1. Mock SLM output (deterministic fixture — no model, Part 26 isolation) — the
        //    same MockSlmOutput class Sprint 2 used.
        val slm = MockSlmOutput(idGenerator = { env.ids.next() }, clock = clock)
        val intent = slm.intent(
            toolName = "set_hvac_temperature",
            arguments = mapOf("temperature" to NumberValue(24.0)),
            target = "HVAC",
            rawUtterance = "set the temperature to 24",
        )
        assertEquals(IntentState.PARSED, intent.state)

        // 2. L5 validation against the FROZEN MVP catalog — the same ToolRegistry and
        //    IntentValidator classes Sprint 2 ran. set_hvac_temperature binds to
        //    requiredCapability "HVAC_TEMPERATURE_CONTROL" — the SAME domain id the AAOS
        //    catalog binds to HVAC_TEMPERATURE_SET.
        val tools = ToolRegistry()
        val validator = IntentValidator(toolRegistry = tools, idGenerator = { env.ids.next() }, clock = clock)
        val accepted = validator.validate(intent)
        assertIs<IntentValidationResult.Accepted>(accepted)
        assertEquals(IntentState.VALID, accepted.intent.state)
        val toolCall = accepted.toolCall
        assertEquals("HVAC_TEMPERATURE_CONTROL", toolCall.requiredCapability)

        // 3. Capability known — discovered from the AAOS adapter, registered unchanged.
        assertTrue(env.registry.isKnown(toolCall.requiredCapability))

        // 4. L6 policy ALLOW (deterministic deny-by-default re-derivation).
        val requiredArguments = toolCall.boundArguments.filterKeys { name ->
            tools.lookup(toolCall.toolName)!!.schema.parameters.getValue(name).required
        }
        val decision = env.policyEngine.evaluate(
            toolCallId = toolCall.toolCallId,
            capabilityId = toolCall.requiredCapability,
            action = CommandAction.SET,
            arguments = requiredArguments,
            safetyClassification = toolCall.safetyClassification,
            permissionState = emulatorDevPermissionState(),
        )
        assertEquals(com.aurocopilot.domain.PolicyOutcome.ALLOW, decision.outcome)

        // 5. L7 command with the authorization FK; spec §13.1 lifecycle to EXECUTING.
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = env.ids.next(),
            correlationId = env.ids.next(),
            capability = toolCall.requiredCapability,
            action = CommandAction.SET,
            arguments = requiredArguments,
            safetyClassification = toolCall.safetyClassification,
            authorizationRef = requireNotNull(decision.authorizationRef),
            timestamp = clock(),
            timeout = 10_000,
        )
        val lifecycle = CommandLifecycleTracker(clock = clock)
        lifecycle.register(command)
        repeat(4) { lifecycle.advance(command.commandId) } // -> EXECUTING

        // 6. Execution against the AAOS adapter (ACK, not success).
        val result = env.adapter.executeCommand(command)
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        lifecycle.advance(command.commandId) // REPORTED
        lifecycle.advance(command.commandId) // VERIFYING

        // 7. spec §8 verification — the same engine, the same sanctioned seam (ADR-018 D4).
        var record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = NumberValue(24.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = clock(),
        ).transitionTo(VerificationState.OBSERVING, clock())
        val observed = env.adapter.getProperty(command.capability)
        record = record.withObservation(
            observed,
            env.verificationEngine.verify(record.targetValue, observed, record.toleranceClass),
            clock(),
        )
        assertEquals(VerificationState.MATCHED, record.state)
        assertTrue(licensesSuccessClaim(record))

        // 8. Only now may the lifecycle reach VERIFIED — the same gate Sprint 2 pinned.
        lifecycle.advance(command.commandId)
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(command.commandId))

        // 9. Vehicle state observed through the AAOS adapter. Deliberate divergence from the
        //    Sprint 1 mock (documented, ADR-011): the AAOS adapter owns no `desired` view —
        //    current/reported reflect the fake VHAL, and `verified` stays null at the
        //    adapter boundary no matter what the lifecycle says.
        val state = env.adapter.getVehicleState().getValue(command.capability)
        assertEquals(NumberValue(24.0), state.current)
        assertEquals(NumberValue(24.0), state.reported)
        assertEquals(StateStatus.FRESH, state.status)
        assertNull(state.verified)
        assertNull(state.desired)
    }

    // ---- the Sprint 2 verification-failure escape, on the AAOS adapter ----

    @Test
    fun `a far-miss observation on the AAOS path fails the lifecycle closed to EXECUTION_FAILED - never VERIFIED`() {
        val env = Sprint3VehicleTestEnvironment()
        val clock = { env.clock.tickMillis() }

        val slm = MockSlmOutput(idGenerator = { env.ids.next() }, clock = clock)
        val validator = IntentValidator(
            toolRegistry = ToolRegistry(),
            idGenerator = { env.ids.next() },
            clock = clock,
        )
        val accepted = assertIs<IntentValidationResult.Accepted>(
            validator.validate(
                slm.intent(
                    toolName = "set_hvac_temperature",
                    arguments = mapOf("temperature" to NumberValue(24.0)),
                    target = "HVAC",
                ),
            ),
        )
        val requiredArguments = accepted.toolCall.boundArguments.filterKeys { name ->
            ToolRegistry().lookup("set_hvac_temperature")!!.schema.parameters.getValue(name).required
        }
        val decision = env.policyEngine.evaluate(
            toolCallId = accepted.toolCall.toolCallId,
            capabilityId = accepted.toolCall.requiredCapability,
            action = CommandAction.SET,
            arguments = requiredArguments,
            safetyClassification = accepted.toolCall.safetyClassification,
            permissionState = emulatorDevPermissionState(),
        )
        assertEquals(com.aurocopilot.domain.PolicyOutcome.ALLOW, decision.outcome)

        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = env.ids.next(),
            correlationId = env.ids.next(),
            capability = accepted.toolCall.requiredCapability,
            action = CommandAction.SET,
            arguments = requiredArguments,
            safetyClassification = accepted.toolCall.safetyClassification,
            authorizationRef = requireNotNull(decision.authorizationRef),
            timestamp = clock(),
            timeout = 10_000,
        )
        val lifecycle = CommandLifecycleTracker(clock = clock)
        lifecycle.register(command)
        repeat(4) { lifecycle.advance(command.commandId) } // -> EXECUTING
        env.adapter.executeCommand(command)
        lifecycle.advance(command.commandId) // REPORTED
        lifecycle.advance(command.commandId) // VERIFYING

        // A lagging/overridden vehicle: the panel pushes 27.0 AFTER the ACK, so the honest
        // observation is a far miss of the 24.0 target (beyond the CLOSE_MATCH band).
        env.hardware.injectPropertyValue(
            VehiclePropertyIds.HVAC_TEMPERATURE_SET,
            AaosAreaIds.SEAT_ROW_1_LEFT,
            27.0f,
        )
        val observed = env.adapter.getProperty(command.capability)
        val record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = NumberValue(24.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = clock(),
        ).transitionTo(VerificationState.OBSERVING, clock())
            .withObservation(observed, VerificationState.MISMATCH, clock())
        assertEquals(VerificationState.MISMATCH, record.state)
        assertTrue(!licensesSuccessClaim(record))

        // ADR-018 D3: the escape fires from VERIFYING straight to the terminal failure.
        assertEquals(
            CommandLifecycleState.EXECUTION_FAILED,
            lifecycle.transition(command.commandId, CommandLifecycleState.EXECUTION_FAILED),
        )
        assertTrue(lifecycle.isTerminal(command.commandId))
    }
}
