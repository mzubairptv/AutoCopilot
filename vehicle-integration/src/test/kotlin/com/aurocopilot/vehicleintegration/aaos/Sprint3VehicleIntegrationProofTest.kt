package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PolicyEngine
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.licensesSuccessClaim
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * THE SPRINT 3 ARCHITECTURAL PROOF (roadmap §21: "prove that the abstract architecture
 * really reaches AAOS without changing domain code").
 *
 * Plain JVM, deterministic, no emulator: the Fake VHAL drives the REAL AAOSVehicleAdapter
 * through the full Intent-to-verified-command path:
 *
 * ```
 *   Intent (fixed fixture — the SLM would have produced it, Part 26 isolation)
 *     -> PolicyEngine.evaluate            (L6, :domain — deterministic, deny-by-default)
 *     -> VehicleCommand(authorizationRef) (L7 — no ref, no execution, spec §6)
 *     -> AaosVehicleAdapter.executeCommand(L8 — the android.car code path)
 *     -> FakeCarPropertyManager           (CarService role: permissions, typed access)
 *     -> FakeVehicleHardware              (VHAL role: in-memory store, faults)
 *     -> VerificationEngine.verify        (spec §8 — the ONLY success-licensing step)
 *     -> VerificationRecord.withObservation (ADR-018 D4 sanctioned attachment)
 * ```
 *
 * What this proves: the frozen wire types and the fail-closed invariants hold unchanged
 * when the mock vehicle is replaced by an AAOS-shaped adapter — no domain code was touched
 * to go from Sprint 1's MockVehicleAdapter to Sprint 3's AAOSVehicleAdapter. What it does
 * NOT prove (emulator-image verification list in the Sprint 3 report): real CarService
 * permission enforcement, real VehiclePropertyIds/areaId values, real event timing, and
 * priv-app allowlist mechanics — those need a live AAOS emulator image.
 */
class Sprint3VehicleIntegrationProofTest {

    // ---- the happy path: Intent -> ALLOW -> command -> fake VHAL -> MATCHED ----

    @Test
    fun `an HVAC temperature intent flows through policy, the AAOS adapter, the fake VHAL, and verifies as MATCHED`() {
        val env = Sprint3VehicleTestEnvironment()
        val intent = hvacTemperatureIntent(target = 24.0)
        val permissions = emulatorDevPermissionState()

        // L6: the policy engine decides from the capability registry + permission state.
        val decision = env.policyEngine.evaluate(
            toolCallId = intent.intentId,
            capabilityId = "HVAC_TEMPERATURE_CONTROL",
            action = CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            permissionState = permissions,
        )
        assertEquals(PolicyOutcome.ALLOW, decision.outcome, "emulator-dev allowlist grants HVAC control")
        val authorization = requireNotNull(decision.authorizationRef) {
            "an ALLOW decision must carry an authorizationRef (spec §6)"
        }

        // L7 -> L8: no ref, no execution — the command structurally carries the FK.
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = env.ids.next(),
            correlationId = env.ids.next(),
            capability = "HVAC_TEMPERATURE_CONTROL",
            action = CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = authorization,
            timestamp = env.clock.tickMillis(),
            timeout = 5_000,
        )
        val result: VehicleCommandResult = env.adapter.executeCommand(command)
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome, "ACK-level: accepted, not verified")

        // The fake VHAL actually holds the new value — no success was claimed yet.
        assertEquals(
            24.0f,
            env.hardware.read(
                VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                AaosAreaIds.SEAT_ROW_1_LEFT,
            ).value,
        )

        // spec §8: verification is the ONLY success-licensing step.
        val observed = env.adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        val record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = "HVAC_TEMPERATURE_CONTROL",
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = env.clock.tickMillis(),
        ).transitionTo(VerificationState.OBSERVING, env.clock.tickMillis())
        val outcome = env.verificationEngine.verify(
            target = Value.NumberValue(24.0),
            observed = observed,
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
        )
        val resolved = record.withObservation(observed, outcome, env.clock.tickMillis())

        assertEquals(VerificationState.MATCHED, resolved.state)
        assertTrue(licensesSuccessClaim(resolved), "MATCHED licenses the success wording")
    }

    // ---- fail-closed: unknown capability is denied before any VHAL contact ----

    @Test
    fun `an intent for an unknown capability is denied by policy and never reaches the VHAL`() {
        val env = Sprint3VehicleTestEnvironment()
        val permissions = emulatorDevPermissionState()
        val before = env.hardware.read(
            VehiclePropertyIds.HVAC_TEMPERATURE_SET,
            AaosAreaIds.SEAT_ROW_1_LEFT,
        )

        val decision = env.policyEngine.evaluate(
            toolCallId = UUID.randomUUID(),
            capabilityId = "LIGHTING_COLOR", // not in the registry — unknown capability
            action = CommandAction.SET,
            arguments = mapOf("color" to Value.StringValue("WARM")),
            safetyClassification = SafetyClassification.CONVENIENCE,
            permissionState = permissions,
        )

        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, decision.denyReason)
        assertNull(decision.authorizationRef)
        // Structurally, no VehicleCommand can be created without an authorizationRef
        // (spec §6), so the VHAL was never reachable through the architecture.
        assertEquals(
            before.value,
            env.hardware.read(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT).value,
        )
    }

    // ---- fail-closed: privilege without allowlist is denied (no emulator-dev allowlist) ----

    @Test
    fun `a privileged HVAC intent without the priv-app allowlist is denied as PERMISSION_ERROR`() {
        // No self-signed priv-app allowlist -> the signature|privileged HVAC slice is NOT
        // grantable (the locked-commercial-vehicle case, feasibility §2/§14).
        val env = Sprint3VehicleTestEnvironment(permissionState = denyAllPermissionState())
        val registry = CapabilityRegistry().apply { refresh(env.adapter.getCapabilities()) }
        val engine = PolicyEngine(registry)
        val denied = denyAllPermissionState()

        val decision = engine.evaluate(
            toolCallId = UUID.randomUUID(),
            capabilityId = "HVAC_TEMPERATURE_CONTROL",
            action = CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            permissionState = denied,
        )

        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.PERMISSION_ERROR, decision.denyReason)
        assertNull(decision.authorizationRef)
    }

    // ---- fail-closed: VHAL failure surfaces as REPORTED_FAILURE and no success claim ----

    @Test
    fun `a VHAL failure produces REPORTED_FAILURE with the structured error and no success claim`() {
        val env = Sprint3VehicleTestEnvironment()
        val permissions = emulatorDevPermissionState()
        env.hardware.setFault(VehiclePropertyIds.HVAC_TEMPERATURE_SET, FakeVhalFault.NOT_AVAILABLE)

        val decision = env.policyEngine.evaluate(
            toolCallId = UUID.randomUUID(),
            capabilityId = "HVAC_TEMPERATURE_CONTROL",
            action = CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            permissionState = permissions,
        )
        assertEquals(PolicyOutcome.ALLOW, decision.outcome, "policy grants; the VHAL refuses")

        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = env.ids.next(),
            correlationId = env.ids.next(),
            capability = "HVAC_TEMPERATURE_CONTROL",
            action = CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = requireNotNull(decision.authorizationRef),
            timestamp = env.clock.tickMillis(),
            timeout = 5_000,
        )
        val result = env.adapter.executeCommand(command)

        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        val error = env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }
        assertEquals(ErrorType.VEHICLE_ERROR, error.type)
        assertEquals(command.correlationId, error.correlationId)
        // No verification record can resolve from no observation: the record stays PENDING,
        // which never licenses success wording (spec §8).
        val pending = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = "HVAC_TEMPERATURE_CONTROL",
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = env.clock.tickMillis(),
        )
        assertFalse(licensesSuccessClaim(pending.state))
    }

    // ---- verification nuance: CLOSE_MATCH and MISMATCH behave per spec §8 ----

    @Test
    fun `a panel-injected near-miss verifies as CLOSE_MATCH (caveat wording, not unqualified success)`() {
        val env = Sprint3VehicleTestEnvironment()
        env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        // The emulator "Vhal properties" panel pushes a nearby value (a dial moved).
        env.hardware.injectPropertyValue(
            VehiclePropertyIds.HVAC_TEMPERATURE_SET,
            AaosAreaIds.SEAT_ROW_1_LEFT,
            23.0f,
        )

        val resolved = resolveVerification(env, target = 24.0)

        assertEquals(VerificationState.CLOSE_MATCH, resolved.state, "|24 - 23| = 1 <= closeMatchBand 2")
        assertTrue(
            licensesSuccessClaim(resolved.state),
            "CLOSE_MATCH licenses CAVEAT wording (Phase 0.3 §15.5)",
        )
    }

    @Test
    fun `a panel-injected far-miss verifies as MISMATCH and never licenses success`() {
        val env = Sprint3VehicleTestEnvironment()
        env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        env.hardware.injectPropertyValue(
            VehiclePropertyIds.HVAC_TEMPERATURE_SET,
            AaosAreaIds.SEAT_ROW_1_LEFT,
            27.0f,
        )

        val resolved = resolveVerification(env, target = 24.0)

        assertEquals(VerificationState.MISMATCH, resolved.state, "|24 - 27| = 3 > closeMatchBand 2")
        assertFalse(licensesSuccessClaim(resolved.state))
    }

    // ---- helpers ----

    /** Observe the adapter, verify against [target], and attach the observation (ADR-018 D4). */
    private fun resolveVerification(
        env: Sprint3VehicleTestEnvironment,
        target: Double,
    ): VerificationRecord {
        val observed = env.adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        val record = VerificationRecord.pending(
            commandId = UUID.randomUUID(),
            propertyId = "HVAC_TEMPERATURE_CONTROL",
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = Value.NumberValue(target),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = env.clock.tickMillis(),
        ).transitionTo(VerificationState.OBSERVING, env.clock.tickMillis())
        return record.withObservation(
            observed,
            env.verificationEngine.verify(
                Value.NumberValue(target),
                observed,
                ToleranceClass.NUMERIC_TOLERANCE,
            ),
            env.clock.tickMillis(),
        )
    }

    /**
     * Fixed Intent fixture standing in for whatever the SLM would have produced (Part 26:
     * deterministic fixtures, never a model, inside the system-correctness suite). VALID
     * per the ADR-018 D6 graph; only a VALID intent may reach L5 (spec §1).
     */
    private fun hvacTemperatureIntent(target: Double): Intent = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = UUID.randomUUID(),
        turnId = UUID.randomUUID(),
        userRequestId = UUID.randomUUID(),
        intent = "set_hvac_temperature",
        target = "HVAC_TEMPERATURE_CONTROL",
        entities = emptyMap(),
        arguments = mapOf("temperature" to Value.NumberValue(target)),
        contextRequirements = emptyList(),
        requestedTool = "set_hvac_temperature",
        confidence = 0.92f,
        ambiguityState = AmbiguityState.RESOLVED,
        responseMode = ResponseMode.CONFIRM_RESULT,
        rawUtterance = "AC 24 pe kar do",
        language = Language.MIXED,
        state = IntentState.VALID,
        timestamp = Instant.now(),
    )
}
