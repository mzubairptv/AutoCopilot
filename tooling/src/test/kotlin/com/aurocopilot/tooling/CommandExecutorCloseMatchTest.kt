package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.PermissionState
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
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * CLOSE_MATCH outcome path for [CommandExecutor] (spec §8, Phase 0.3 §15.5).
 *
 * Proves that an observation in the close-match band produces [CommandResult.Verified]
 * with [VerificationState.CLOSE_MATCH] (licensing a caveated success claim), while an
 * observation just beyond the band produces [CommandResult.ExecutedUnverified].
 */
class CommandExecutorCloseMatchTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("closematch-id-${idCounter++}".toByteArray())

    private val hvacCapabilityId = "HVAC_TEMPERATURE_CONTROL"

    private val everythingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    private fun toolCall(
        capability: String = hvacCapabilityId,
        arguments: Map<String, Value> = mapOf("temperature" to Value.NumberValue(24.0)),
    ): ToolCall = ToolCall(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        toolCallId = nextId(),
        intentId = nextId(),
        toolName = "set_hvac_temperature",
        boundArguments = arguments,
        requiredCapability = capability,
        safetyClassification = SafetyClassification.COMFORT,
        timestamp = now,
    )

    private fun mockAdapter(
        caps: List<VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
    ): MockVehicleAdapter = MockVehicleAdapter(
        capabilities = caps,
        clock = clock,
        idGenerator = { nextId() },
    )

    private fun executor(
        adapter: VehicleAdapter,
        caps: List<VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
    ): Pair<CommandExecutor, CommandLifecycleTracker> {
        val lifecycle = CommandLifecycleTracker(clock = clock)
        val registry = CapabilityRegistry().apply { refresh(caps) }
        val commandExecutor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = everythingGranted,
            lifecycle = lifecycle,
            idGenerator = { nextId() },
            clock = clock,
        )
        return commandExecutor to lifecycle
    }

    /** Delegating adapter so we can script the observed value after execution. */
    private fun scriptingAdapter(
        inner: VehicleAdapter,
        read: (String) -> Value = { inner.getProperty(it) },
    ): VehicleAdapter = object : VehicleAdapter by inner {
        override fun getProperty(id: String): Value = read(id)
    }

    @Test
    fun closeMatchObservationProducesVerifiedWithCloseMatchState() {
        val inner = mockAdapter()
        // Target 24.0, observed 25.5: delta = 1.5, within PROVISIONAL closeMatchBand = 2.0
        val adapter = scriptingAdapter(inner = inner, read = { Value.NumberValue(25.5) })
        val (executor, lifecycle) = executor(adapter = adapter)

        val result = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val verified = assertIs<CommandResult.Verified>(result)
        assertEquals(VerificationState.CLOSE_MATCH, verified.record.state)
        assertTrue(licensesSuccessClaim(verified.record))
        assertEquals(Value.NumberValue(25.5), verified.record.observedValue)
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(verified.command.commandId))
    }

    @Test
    fun justBeyondCloseMatchBandIsMismatchAndExecutedUnverified() {
        val inner = mockAdapter()
        // Target 24.0, observed 26.1: delta = 2.1, beyond PROVISIONAL closeMatchBand = 2.0
        val adapter = scriptingAdapter(inner = inner, read = { Value.NumberValue(26.1) })
        val (executor, lifecycle) = executor(adapter = adapter)

        val result = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val unverified = assertIs<CommandResult.ExecutedUnverified>(result)
        assertEquals(VerificationState.MISMATCH, unverified.record.state)
        assertTrue(!licensesSuccessClaim(unverified.record))
        assertEquals(Value.NumberValue(26.1), unverified.record.observedValue)
        assertEquals(CommandLifecycleState.EXECUTION_FAILED, lifecycle.state(unverified.command.commandId))
    }

    @Test
    fun closeMatchAtExactBandBoundaryIsVerified() {
        val inner = mockAdapter()
        // Target 24.0, observed 26.0: delta = 2.0, exactly at closeMatchBand boundary (<=)
        val adapter = scriptingAdapter(inner = inner, read = { Value.NumberValue(26.0) })
        val (executor, _) = executor(adapter = adapter)

        val result = executor.execute(toolCall(), CommandAction.SET, Value.NumberValue(24.0))

        val verified = assertIs<CommandResult.Verified>(result)
        assertEquals(VerificationState.CLOSE_MATCH, verified.record.state)
        assertTrue(licensesSuccessClaim(verified.record))
    }
}
