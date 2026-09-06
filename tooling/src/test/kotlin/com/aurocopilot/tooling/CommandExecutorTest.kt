package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-022 D1/D2/D3 tests: the [CommandExecutor] is the PRODUCTION caller of the frozen §8
 * chain (policy -> command -> lifecycle -> execute -> observe -> verify). These prove the
 * executor mints no shortcut: success wording exists ONLY behind a licensing verification
 * state; policy denials and verification failures terminate as typed [CommandResult]s and are
 * audited into the §23 log at the caller (closing ADR-021 D2's DESIGNED rows); replay is
 * refused; and a DENY never constructs a command.
 *
 * Uses `MockVehicleAdapter` via the ADR-019 TEST-ONLY `:tooling` -> `:vehicle-integration`
 * edge (no `:vehicle-integration` dependency in `:tooling` production — ADR-022 D1).
 */
class CommandExecutorTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("executor-id-${idCounter++}".toByteArray())

    private val hvacCapabilityId = "HVAC_TEMPERATURE_CONTROL"
    private val audioCapabilityId = "AUDIO_VOLUME_CONTROL"

    /** Everything granted: the Phase 0 Refinement §9 "mock: yes" grantability posture. */
    private val everythingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    /** Nothing granted: the fail-closed posture must deny. */
    private val nothingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    private fun toolCall(
        capability: String = hvacCapabilityId,
        toolName: String = "set_hvac_temperature",
        arguments: Map<String, Value> = mapOf("temperature" to Value.NumberValue(24.0)),
        classification: SafetyClassification = SafetyClassification.COMFORT,
    ): ToolCall = ToolCall(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        toolCallId = nextId(),
        intentId = nextId(),
        toolName = toolName,
        boundArguments = arguments,
        requiredCapability = capability,
        safetyClassification = classification,
        timestamp = now,
    )

    /** The Sprint 1/2 mock posture: built-in defaults (temp 22.0, volume 20.0). */
    private fun mockAdapter(
        caps: List<VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
    ): MockVehicleAdapter = MockVehicleAdapter(
        capabilities = caps,
        clock = clock,
        idGenerator = { nextId() },
    )

    private fun executor(
        adapter: VehicleAdapter,
        permissions: PermissionState = everythingGranted,
        audit: SecurityAuditLog = InMemoryBoundedAuditLog(capacity = 64),
        idGenerator: () -> UUID = { nextId() },
        caps: List<VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
    ): Pair<CommandExecutor, CommandLifecycleTracker> {
        val lifecycle = CommandLifecycleTracker(clock = clock, audit = audit)
        val registry = CapabilityRegistry().apply { refresh(caps) }
        val commandExecutor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = permissions,
            lifecycle = lifecycle,
            idGenerator = idGenerator,
            clock = clock,
            audit = audit,
        )
        return commandExecutor to lifecycle
    }

    /** Delegating adapter wrapper so failure scenarios can script execution/reads only. */
    private fun scriptingAdapter(
        inner: VehicleAdapter,
        execute: (VehicleCommand) -> VehicleCommandResult = { inner.executeCommand(it) },
        read: (String) -> Value = { inner.getProperty(it) },
    ): VehicleAdapter = object : VehicleAdapter by inner {
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult = execute(cmd)
        override fun getProperty(id: String): Value = read(id)
    }

    // ---- the license: success wording exists only behind a MATCHED/CLOSE_MATCH record ----

    @Test
    fun `matching observation executes and is the only success-claimable result`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        val (executor, lifecycle) = executor(adapter = adapter, audit = audit)

        val result = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val verified = assertIs<CommandResult.Verified>(result)
        assertEquals(VerificationState.MATCHED, verified.record.state)
        assertTrue(licensesSuccessClaim(verified.record))
        // The vehicle actually changed (observed, not assumed) and the chain reached VERIFIED.
        assertEquals(Value.NumberValue(24.0), adapter.getProperty(hvacCapabilityId))
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(verified.command.commandId))
        // A clean success audits nothing.
        assertTrue(audit.events().isEmpty())
    }

    @Test
    fun `mismatched observation is executed unverified and audits a verification mismatch`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val inner = mockAdapter()
        // The write is ACKed but the vehicle lands at 27.0 — beyond the provisional
        // CLOSE_MATCH band of a 24.0 target, so the only honest outcome is MISMATCH.
        val adapter = scriptingAdapter(inner = inner, read = { Value.NumberValue(27.0) })
        val (executor, lifecycle) = executor(adapter = adapter, audit = audit)

        val result = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val unverified = assertIs<CommandResult.ExecutedUnverified>(result)
        assertEquals(VerificationState.MISMATCH, unverified.record.state)
        // ADR-018 D4: a MISMATCH record carries what was observed; it licenses no success.
        assertEquals(Value.NumberValue(27.0), unverified.record.observedValue)
        assertTrue(!licensesSuccessClaim(unverified.record))
        assertEquals(CommandLifecycleState.EXECUTION_FAILED, lifecycle.state(unverified.command.commandId))
        // §23 VERIFICATION_MISMATCH was audited by the executor — the caller that owns the outcome.
        val events = audit.events()
        assertEquals(1, events.size)
        assertEquals(SecurityEventType.VERIFICATION_MISMATCH, events.single().type)
        assertEquals(ErrorType.STATE_VERIFICATION_ERROR, events.single().errorType)
        assertEquals(unverified.command.commandId, events.single().correlationId)
    }

    @Test
    fun `execution ack with no observation lands in unknown and never claims success`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val inner = mockAdapter()
        // The adapter ACKs execution but the follow-up observation fails entirely.
        val adapter = scriptingAdapter(inner = inner, read = { throw IllegalStateException("read path down") })
        val (executor, lifecycle) = executor(adapter = adapter, audit = audit)

        val result = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val unverified = assertIs<CommandResult.ExecutedUnverified>(result)
        assertEquals(VerificationState.UNKNOWN, unverified.record.state)
        assertNull(unverified.record.observedValue)
        assertTrue(!licensesSuccessClaim(unverified.record))
        assertEquals(CommandLifecycleState.EXECUTION_FAILED, lifecycle.state(unverified.command.commandId))
    }

    @Test
    fun `execution failure terminates refused with no command claim`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val inner = mockAdapter()
        val adapter = scriptingAdapter(
            inner = inner,
            execute = { cmd ->
                VehicleCommandResult(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    commandId = cmd.commandId,
                    correlationId = cmd.correlationId,
                    outcome = CommandOutcome.REPORTED_FAILURE,
                    reportedValue = null,
                    errorRef = UUID.randomUUID(),
                    timestamp = now,
                )
            },
        )
        val (executor, lifecycle) = executor(adapter = adapter, audit = audit)

        val result = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val refused = assertIs<CommandResult.Refused>(result)
        assertEquals(RefusalReason.EXECUTION_FAILED, refused.reason)
        // Vehicle untouched, nothing claimable.
        assertEquals(Value.NumberValue(22.0), inner.getProperty(hvacCapabilityId))
        assertEquals(CommandLifecycleState.EXECUTION_FAILED, lifecycle.state(refused.commandId!!))
    }

    // ---- policy denials: DENY mints no command, audits at the caller ----

    @Test
    fun `permission denial terminates denied and audits a permission denial`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        // Promote audio volume to DANGEROUS so the permission gate actually bites.
        val dangerousCaps = MockVehicleAdapter.DEFAULT_CAPABILITIES.map { capability ->
            if (capability.id == audioCapabilityId) {
                capability.copy(protectionLevel = ProtectionLevel.DANGEROUS)
            } else {
                capability
            }
        }
        val adapter = mockAdapter(caps = dangerousCaps)
        // The registry must see the SAME promoted capability list — policy re-derives from
        // the registry, never from the adapter's claims (L6 deny-by-default).
        val (executor, _) = executor(
            adapter = adapter,
            permissions = nothingGranted,
            audit = audit,
            caps = dangerousCaps,
        )

        val result = executor.execute(
            toolCall(capability = audioCapabilityId, toolName = "set_audio_volume"),
            CommandAction.SET,
            Value.NumberValue(50.0),
        )

        val denied = assertIs<CommandResult.Denied>(result)
        assertEquals(PolicyOutcome.DENY, denied.decision.outcome)
        assertEquals(ErrorType.PERMISSION_ERROR, denied.decision.denyReason)
        assertNull(denied.decision.authorizationRef)
        // No ref, no execution: the vehicle is untouched and nothing was audited as executed.
        assertEquals(Value.NumberValue(20.0), adapter.getProperty(audioCapabilityId))
        val event = audit.events().single()
        assertEquals(SecurityEventType.PERMISSION_DENIAL, event.type)
        assertEquals(ErrorType.PERMISSION_ERROR, event.errorType)
    }

    @Test
    fun `unknown capability denial audits a policy denial`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        val (executor, _) = executor(adapter = adapter, audit = audit)

        val result = executor.execute(
            toolCall(capability = "NOT_A_REAL_CAPABILITY", toolName = "set_hvac_temperature"),
            CommandAction.SET,
            Value.NumberValue(24.0),
        )

        val denied = assertIs<CommandResult.Denied>(result)
        assertEquals(ErrorType.CAPABILITY_ERROR, denied.decision.denyReason)
        val event = audit.events().single()
        assertEquals(SecurityEventType.POLICY_DENIAL, event.type)
        assertEquals(ErrorType.CAPABILITY_ERROR, event.errorType)
    }

    @Test
    fun `structurally confirmable request returns confirmation required and executes nothing`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        val (executor, _) = executor(adapter = adapter, audit = audit)

        // SAFETY_RESTRICTED is always confirmable (Phase 0.5 §6 structural rule).
        val result = executor.execute(
            toolCall(classification = SafetyClassification.SAFETY_RESTRICTED),
            CommandAction.SET,
            Value.NumberValue(24.0),
        )

        val pending = assertIs<CommandResult.ConfirmationRequired>(result)
        assertEquals(PolicyOutcome.NEEDS_CONFIRMATION, pending.decision.outcome)
        assertNull(pending.decision.authorizationRef)
        // A fresh, never-reused correlation id anchors the future confirmation (spec §7).
        assertTrue(pending.decision.confirmationCorrelationId != null)
        // Nothing executed, nothing audited (a pending confirmation is not a denial).
        assertEquals(Value.NumberValue(22.0), adapter.getProperty(hvacCapabilityId))
        assertTrue(audit.events().isEmpty())
    }

    // ---- read branch and replay refusal ----

    @Test
    fun `read request takes the read branch without any lifecycle involvement`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val inner = mockAdapter()
        // Any execution attempt on the read path is a shortcut and must fail the test.
        val adapter = scriptingAdapter(
            inner = inner,
            execute = { error("GET must never reach the execution path (freeze \u00a78)") },
        )
        val (executor, _) = executor(adapter = adapter, audit = audit)

        val result = executor.execute(
            toolCall(classification = SafetyClassification.READ_ONLY),
            CommandAction.GET,
            targetValue = null,
        )

        val read = assertIs<CommandResult.ReadResult>(result)
        assertEquals(Value.NumberValue(22.0), read.observed)
        // The GET branch is structurally command-free: a ReadResult carries no command and
        // no verification record, and the adapter never sees an execution attempt — a write
        // here would fail the test loudly rather than silently pass.
        assertTrue(audit.events().isEmpty())
    }

    @Test
    fun `replaying a command identity is refused and audited as replay rejection`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        // A constant id generator makes every call mint the SAME command identity — the
        // transport-retry shape that must be refused as a replay (§4).
        val constantId = UUID.fromString("00000000-0000-0000-0000-00000000beef")
        val (executor, _) = executor(adapter = adapter, audit = audit, idGenerator = { constantId })

        executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))
        val second = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val refused = assertIs<CommandResult.Refused>(second)
        assertEquals(RefusalReason.REPLAYED, refused.reason)
        // The tracker — the gate that detected the replay — audited REPLAY_REJECTED (ADR-021
        // D2); the executor does not double-emit.
        assertTrue(audit.events().any { it.type == SecurityEventType.REPLAY_REJECTED })
    }
}
