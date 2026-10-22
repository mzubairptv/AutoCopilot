package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.PolicyEngine
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Sprint 11 (ADR-023 D2): §13.2 confirmation correlation, production-realized.
 *
 * Proven here:
 *  - a matched correlation id executes the EXACT pending call, re-driven from policy
 *    (no cached ALLOW) — the success is still verification-gated;
 *  - an unknown correlation id is DISCARDED (nothing executes — the §13.2 anti-"wrong
 *    action" guarantee);
 *  - a correlation id is SINGLE-USE: the second consume/find is a discard;
 *  - an expired pending confirmation is discarded (deadline seam, Phase 0.2 Part 3/21);
 *  - an explicit denial consumes the entry and audits; the call never executes.
 */
class ConfirmationCorrelationTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("confirm-${idCounter++}".toByteArray())

    private val hvacCapabilityId = "HVAC_TEMPERATURE_CONTROL"

    private val everythingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    private fun toolCall(temperature: Double = 24.0): ToolCall = ToolCall(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        toolCallId = nextId(),
        intentId = nextId(),
        toolName = "set_hvac_temperature",
        boundArguments = mapOf("temperature" to Value.NumberValue(temperature)),
        requiredCapability = hvacCapabilityId,
        // SAFETY_RESTRICTED is structurally confirmable (Phase 0.5 §6) — the posture that
        // produces a NEEDS_CONFIRMATION decision in the first place.
        safetyClassification = SafetyClassification.SAFETY_RESTRICTED,
        timestamp = now,
    )

    /** A fresh executor + registry pair with the SAFETY_RESTRICTED call pending confirmation. */
    private fun pendingSetup(): Triple<CommandExecutor, ConfirmationCorrelationRegistry, PolicyDecision> {
        val adapter = MockVehicleAdapter(clock = clock, idGenerator = { nextId() })
        val registry = CapabilityRegistry().apply { refresh(MockVehicleAdapter.DEFAULT_CAPABILITIES) }
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = everythingGranted,
            lifecycle = CommandLifecycleTracker(clock = clock),
            idGenerator = { nextId() },
            clock = clock,
        )
        val confirmations = ConfirmationCorrelationRegistry(clock = clock)
        val decision = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))
        // Sanity: the structural confirmable produced a NEEDS_CONFIRMATION, not a result.
        val pending = assertIs<CommandResult.ConfirmationRequired>(decision)
        confirmations.registerPending(pending.decision, toolCall())
        return Triple(executor, confirmations, pending.decision)
    }

    @Test
    fun `matched confirmation re-drives the chain from policy and verifies`() {
        val (executor, confirmations, decision) = pendingSetup()
        val correlationId = assertIs<UUID>(decision.confirmationCorrelationId)
        val confirmationExecutor = ConfirmationExecutor(
            commandExecutor = executor,
            registry = confirmations,
            clock = clock,
        )

        val result = confirmationExecutor.executeConfirmed(
            correlationId,
            CommandAction.SET,
            Value.NumberValue(24.0),
        )

        // The confirmed call ran the FULL chain: executed AND verified — never a cached
        // ALLOW, and never an unverified claim.
        val verified = result as? CommandResult.Verified
        assertNotNull(verified, "result was: $result")
        assertEquals(Value.NumberValue(24.0), verified.record.targetValue)
        // Single-use: the correlation id is consumed; a replay finds nothing pending.
        assertEquals(0, confirmations.pendingCount())
        val replay = confirmationExecutor.executeConfirmed(
            correlationId,
            CommandAction.SET,
            Value.NumberValue(24.0),
        )
        val discarded = assertIs<CommandResult.Refused>(replay)
        assertEquals(RefusalReason.CONFIRMATION_NOT_PENDING, discarded.reason)
    }

    @Test
    fun `unknown correlation id is discarded and executes nothing`() {
        val (executor, confirmations, _) = pendingSetup()
        val confirmationExecutor = ConfirmationExecutor(
            commandExecutor = executor,
            registry = confirmations,
            clock = clock,
        )

        val result = confirmationExecutor.executeConfirmed(
            UUID.fromString("00000000-0000-0000-0000-00000000dead"),
            CommandAction.SET,
            Value.NumberValue(24.0),
        )

        // §13.2: a mismatched id is DISCARDED — never applied to the pending confirmation.
        val refused = assertIs<CommandResult.Refused>(result)
        assertEquals(RefusalReason.CONFIRMATION_NOT_PENDING, refused.reason)
        assertEquals(1, confirmations.pendingCount())
    }

    @Test
    fun `expired pending confirmation is discarded`() {
        val (executor, confirmations, decision) = pendingSetup()
        val correlationId = assertIs<UUID>(decision.confirmationCorrelationId)
        val confirmationExecutor = ConfirmationExecutor(
            commandExecutor = executor,
            registry = confirmations,
            clock = clock,
        )

        // Advance past the confirmation deadline.
        now = t0.plusMillis(ConfirmationCorrelationRegistry.DEFAULT_CONFIRMATION_TIMEOUT_MILLIS + 1)

        val result = confirmationExecutor.executeConfirmed(
            correlationId,
            CommandAction.SET,
            Value.NumberValue(24.0),
        )

        val refused = assertIs<CommandResult.Refused>(result)
        assertEquals(RefusalReason.CONFIRMATION_NOT_PENDING, refused.reason)
        assertEquals(0, confirmations.pendingCount())
    }

    @Test
    fun `explicit denial consumes the pending confirmation and never executes`() {
        val (executor, confirmations, decision) = pendingSetup()
        val correlationId = assertIs<UUID>(decision.confirmationCorrelationId)
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val confirmationExecutor = ConfirmationExecutor(
            commandExecutor = executor,
            registry = confirmations,
            audit = audit,
            clock = clock,
        )

        confirmationExecutor.denyConfirmed(correlationId)

        // Consumed and audited — the §13.2 DISCARD arm of an explicit "no".
        assertEquals(0, confirmations.pendingCount())
        assertTrue(audit.events().any { it.type == SecurityEventType.POLICY_DENIAL })
        // And the vehicle was never touched: a fresh confirm on the consumed id discards.
        val after = confirmationExecutor.executeConfirmed(
            correlationId,
            CommandAction.SET,
            Value.NumberValue(24.0),
        )
        assertEquals(RefusalReason.CONFIRMATION_NOT_PENDING, (after as CommandResult.Refused).reason)
    }

    @Test
    fun `re-driven confirmation still respects a policy denial`() {
        // The "yes never caches an ALLOW" guarantee: between the pending registration and
        // the confirmation, permission is REVOKED — the re-driven chain must re-deny.
        val adapter = MockVehicleAdapter(clock = clock, idGenerator = { nextId() })
        val nothingGranted = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = false
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
        }
        // Promote HVAC temperature to DANGEROUS so the revoked permission actually bites
        // (NORMAL protection is grantable when the install holds it — computeGrantability, spec §4 as amended by ADR-095).
        val dangerousCaps = MockVehicleAdapter.DEFAULT_CAPABILITIES.map { capability ->
            if (capability.id == hvacCapabilityId) capability.copy(protectionLevel = ProtectionLevel.DANGEROUS) else capability
        }
        val registry = CapabilityRegistry().apply { refresh(dangerousCaps) }
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = nothingGranted,
            lifecycle = CommandLifecycleTracker(clock = clock),
            idGenerator = { nextId() },
            clock = clock,
        )
        val confirmations = ConfirmationCorrelationRegistry(clock = clock)
        // Pending was registered under a permissive posture; the executor above is now
        // deny-by-default — the confirmation re-runs policy anyway.
        val call = toolCall()
        val pendingDecision = decisionOfConfirmable(call)
        confirmations.registerPending(pendingDecision, call)
        val correlationId = assertIs<UUID>(pendingDecision.confirmationCorrelationId)

        val result = ConfirmationExecutor(commandExecutor = executor, registry = confirmations, clock = clock)
            .executeConfirmed(correlationId, CommandAction.SET, Value.NumberValue(24.0))

        val denied = result as? CommandResult.Denied
        assertNotNull(denied, "result was: $result")
        assertEquals(PolicyOutcome.DENY, denied.decision.outcome)
        assertEquals(ErrorType.PERMISSION_ERROR, denied.decision.denyReason)
    }

    /** Builds a fresh structural NEEDS_CONFIRMATION decision (Phase 0.5 §6). */
    private fun decisionOfConfirmable(call: ToolCall): PolicyDecision {
        val registry = CapabilityRegistry().apply { refresh(MockVehicleAdapter.DEFAULT_CAPABILITIES) }
        val policy = PolicyEngine(
            capabilityRegistry = registry,
            idGenerator = { nextId() },
            clock = clock,
        )
        return policy.evaluate(
            toolCallId = call.toolCallId,
            capabilityId = call.requiredCapability,
            action = CommandAction.SET,
            arguments = call.boundArguments,
            safetyClassification = call.safetyClassification,
            permissionState = everythingGranted,
        )
    }
}
