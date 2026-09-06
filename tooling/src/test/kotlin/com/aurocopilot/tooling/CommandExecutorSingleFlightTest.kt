package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sprint 11 (ADR-023 D3): single-flight [CommandExecutor.execute]. Two concurrent execute()
 * calls must serialize — no interleaved lifecycle transitions — and both complete honestly
 * in their own right: the second caller's command starts only after the first has reached
 * its terminal state.
 */
class CommandExecutorSingleFlightTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")

    private val idCounter = java.util.concurrent.atomic.AtomicInteger(0)
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("single-flight-${idCounter.getAndIncrement()}".toByteArray())

    private val hvacCapabilityId = "HVAC_TEMPERATURE_CONTROL"

    private val everythingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    /** Delegating adapter that HOLDS the first executeCommand until the test releases it. */
    private fun blockingAdapter(
        firstArrived: CountDownLatch,
        releaseFirst: CountDownLatch,
    ): Pair<MockVehicleAdapter, VehicleAdapter> {
        val inner = MockVehicleAdapter(clock = { t0 }, idGenerator = { nextId() })
        val blocking = object : VehicleAdapter by inner {
            private var firstCall = true
            override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult {
                if (firstCall) {
                    firstCall = false
                    // Signal the test that call #1 is mid-execution (holding the monitor),
                    // then stay inside it until the test has submitted caller #2.
                    firstArrived.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                }
                return inner.executeCommand(cmd)
            }
        }
        return inner to blocking
    }

    @Test
    fun `concurrent executions serialize instead of interleaving`() {
        val firstArrived = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val (inner, adapter) = blockingAdapter(firstArrived, releaseFirst)
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val lifecycle = CommandLifecycleTracker(clock = { t0 }, audit = audit)
        val registry = CapabilityRegistry().apply { refresh(MockVehicleAdapter.DEFAULT_CAPABILITIES) }
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = everythingGranted,
            lifecycle = lifecycle,
            idGenerator = { nextId() },
            clock = { t0 },
            audit = audit,
        )

        val pool = Executors.newFixedThreadPool(2)
        val first = pool.submit<CommandResult> {
            executor.execute(toolCall(tag = "caller-1", temperature = 24.0), CommandAction.SET, Value.NumberValue(24.0))
        }
        // Wait until caller 1 is INSIDE the adapter call (i.e. holds the execution monitor).
        assertTrue(firstArrived.await(5, TimeUnit.SECONDS), "first caller never reached execution")
        val second = pool.submit<CommandResult> {
            executor.execute(toolCall(tag = "caller-2", temperature = 25.0), CommandAction.SET, Value.NumberValue(25.0))
        }
        // Give caller 2 a moment to queue up behind the monitor, then let caller 1 finish.
        Thread.sleep(150)
        releaseFirst.countDown()

        val firstResult = first.get(5, TimeUnit.SECONDS)
        val secondResult = second.get(5, TimeUnit.SECONDS)
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))

        // Both complete honestly, in their own right — serialized, not collapsed.
        val firstVerified = firstResult as? CommandResult.Verified
        val secondVerified = secondResult as? CommandResult.Verified
        assertNotNull(firstVerified, "first result was: $firstResult")
        assertNotNull(secondVerified, "second result was: $secondResult")
        assertEquals(Value.NumberValue(24.0), firstVerified.record.targetValue)
        assertEquals(Value.NumberValue(25.0), secondVerified.record.targetValue)
        // The vehicle reflects the LAST completed write (25.0) — both truly executed.
        assertEquals(Value.NumberValue(25.0), inner.getProperty(hvacCapabilityId))
        // Both lifecycles reached VERIFIED and no refusal/replay noise was audited.
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(firstVerified.command.commandId))
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(secondVerified.command.commandId))
        assertTrue(audit.events().isEmpty())
    }

    /** One bound argument: the mock's write contract (exactly one bound argument). */
    private fun toolCall(tag: String, temperature: Double): ToolCall = ToolCall(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        toolCallId = nextId(),
        intentId = nextId(),
        toolName = "set_hvac_temperature",
        boundArguments = mapOf("temperature" to Value.NumberValue(temperature)),
        requiredCapability = hvacCapabilityId,
        safetyClassification = SafetyClassification.COMFORT,
        timestamp = t0,
    )
}
