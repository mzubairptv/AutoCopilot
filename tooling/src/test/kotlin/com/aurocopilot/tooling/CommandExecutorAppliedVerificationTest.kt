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
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-133: "Verified" means the read-back shows the write took effect, not just that the ACK came back and
 * the value happened to be nearby. Everything here runs on a scripted test double, so it proves the
 * executor's logic and nothing about a real vehicle.
 */
class CommandExecutorAppliedVerificationTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("applied-${idCounter++}".toByteArray())

    private val granted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    private val audit = InMemoryBoundedAuditLog(capacity = 64)
    private val lifecycle = CommandLifecycleTracker(clock = { now }, audit = audit)
    private val sleeps = ArrayList<Long>()

    /**
     * Answers [reads] in order, with null meaning the read throws, and repeats the last one after that. The
     * first answer is the baseline read. The write is only counted: this vehicle moves only as scripted.
     */
    private inner class ScriptedVehicle(
        private val reads: List<Value?>,
        private val onExecute: () -> Unit = {},
        private val onRead: (readNumber: Int) -> Unit = {},
    ) : VehicleAdapter by MockVehicleAdapter() {
        var writes = 0
        var readCount = 0
        private val inner = MockVehicleAdapter()

        override fun getProperty(id: String): Value {
            val answer = reads[minOf(readCount, reads.lastIndex)]
            readCount += 1
            onRead(readCount)
            return answer ?: throw IllegalStateException("read failed")
        }

        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult {
            writes += 1
            onExecute()
            return inner.executeCommand(cmd)
        }
    }

    private fun executor(
        adapter: VehicleAdapter,
        sleeper: (Long) -> Unit = { sleeps += it },
        tracker: CommandLifecycleTracker = lifecycle,
    ) = CommandExecutor(
        adapter = adapter,
        capabilityRegistry = CapabilityRegistry().apply { refresh(MockVehicleAdapter.DEFAULT_CAPABILITIES) },
        permissionState = granted,
        lifecycle = tracker,
        idGenerator = { nextId() },
        clock = { now },
        audit = audit,
        settleProfile = { SettleProfile(windowMillis = 1_000, pollMillis = 250) },
        sleeper = sleeper,
    )

    private fun call(tool: Tool, argument: String, value: Value) = ToolCall(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        toolCallId = nextId(),
        intentId = nextId(),
        toolName = tool.toolName,
        boundArguments = mapOf(argument to value),
        requiredCapability = tool.capability,
        safetyClassification = SafetyClassification.COMFORT,
        timestamp = now,
    )

    private enum class Tool(val toolName: String, val capability: String) {
        TEMPERATURE("set_hvac_temperature", "HVAC_TEMPERATURE_CONTROL"),
        FAN("set_fan_speed", "HVAC_FAN_CONTROL"),
        VOLUME("set_audio_volume", "AUDIO_VOLUME_CONTROL"),
        POWER("set_hvac_power", "HVAC_POWER_CONTROL"),
    }

    private fun n(v: Double) = Value.NumberValue(v)

    private fun execute(adapter: VehicleAdapter, tool: Tool, argument: String, target: Value, sleeper: (Long) -> Unit = { sleeps += it }) =
        executor(adapter, sleeper).execute(call(tool, argument, target), CommandAction.SET, target)

    private fun assertNotSuccess(result: CommandResult, expected: VerificationState): CommandResult.ExecutedUnverified {
        val unverified = assertIs<CommandResult.ExecutedUnverified>(result)
        assertEquals(expected, unverified.record.state)
        assertFalse(licensesSuccessClaim(unverified.record))
        assertEquals(CommandLifecycleState.EXECUTION_FAILED, lifecycle.state(unverified.command.commandId))
        assertTrue(audit.events().any { it.type == SecurityEventType.VERIFICATION_MISMATCH })
        return unverified
    }

    // ---- EXACT_MATCH comes from the frozen catalog (spec §3.1) ----

    @Test
    fun `a fan one step away is a mismatch, not close`() {
        val result = execute(ScriptedVehicle(listOf(n(0.0), n(1.0))), Tool.FAN, "speed", n(3.0))
        assertEquals(n(1.0), assertNotSuccess(result, VerificationState.MISMATCH).record.observedValue)
    }

    @Test
    fun `a volume near the request is a mismatch, not close`() {
        assertNotSuccess(execute(ScriptedVehicle(listOf(n(20.0), n(28.0))), Tool.VOLUME, "level", n(30.0)), VerificationState.MISMATCH)
    }

    @Test
    fun `a fan or volume at exactly the request is verified`() {
        assertIs<CommandResult.Verified>(execute(ScriptedVehicle(listOf(n(0.0), n(3.0))), Tool.FAN, "speed", n(3.0)))
        assertIs<CommandResult.Verified>(execute(ScriptedVehicle(listOf(n(20.0), n(30.0))), Tool.VOLUME, "level", n(30.0)))
    }

    @Test
    fun `temperature alone keeps its tolerance, and close is still no success`() {
        assertIs<CommandResult.Verified>(execute(ScriptedVehicle(listOf(n(20.0), n(24.4))), Tool.TEMPERATURE, "temperature", n(24.0)))
        assertNotSuccess(execute(ScriptedVehicle(listOf(n(20.0), n(25.5))), Tool.TEMPERATURE, "temperature", n(24.0)), VerificationState.CLOSE_MATCH)
    }

    @Test
    fun `a tool outside the catalog gets the strictest class`() {
        val vehicle = ScriptedVehicle(listOf(n(20.0), n(24.4)))
        val unknown = call(Tool.TEMPERATURE, "temperature", n(24.0)).copy(toolName = "not_in_catalog")
        val result = executor(vehicle).execute(unknown, CommandAction.SET, n(24.0))
        assertNotSuccess(result, VerificationState.MISMATCH)
    }

    // ---- the baseline: was anything actually applied? ----

    @Test
    fun `a lost write inside the close band is no success`() {
        val vehicle = ScriptedVehicle(listOf(n(22.0)))
        val result = execute(vehicle, Tool.TEMPERATURE, "temperature", n(24.0))
        assertEquals(1, vehicle.writes, "the ACK came back")
        assertEquals(n(22.0), assertNotSuccess(result, VerificationState.CLOSE_MATCH).record.observedValue)
    }

    @Test
    fun `a lost write inside the tolerance is no success`() {
        assertNotSuccess(execute(ScriptedVehicle(listOf(n(22.0))), Tool.TEMPERATURE, "temperature", n(22.4)), VerificationState.MISMATCH)
    }

    @Test
    fun `a value that changed inside the tolerance but away from the target is no success`() {
        // The write was lost and something else nudged the value: within 0.5 of 24, and further from it.
        val result = execute(ScriptedVehicle(listOf(n(23.8), n(23.6))), Tool.TEMPERATURE, "temperature", n(24.0))
        assertNotSuccess(result, VerificationState.MISMATCH)
    }

    @Test
    fun `a car that started at the target and drifted is no success and not no-change either`() {
        // The write was lost: 24 before, 23.6 after. Within tolerance, and further from what was asked.
        val unverified = assertNotSuccess(execute(ScriptedVehicle(listOf(n(24.0), n(23.6))), Tool.TEMPERATURE, "temperature", n(24.0)), VerificationState.MISMATCH)
        assertEquals(n(23.6), unverified.record.observedValue)
    }

    @Test
    fun `a command that expires before execution is refused and writes nothing`() {
        // Every deadline check moves the clock on, so the deadline passes during the pre-execution gates.
        val stepping = CommandLifecycleTracker(clock = { now.also { now = now.plusSeconds(6) } }, audit = audit)
        val vehicle = ScriptedVehicle(listOf(n(22.0), n(24.0)))
        val result = executor(vehicle, tracker = stepping).execute(call(Tool.TEMPERATURE, "temperature", n(24.0)), CommandAction.SET, n(24.0))
        val refused = assertIs<CommandResult.Refused>(result)
        assertEquals(RefusalReason.EXPIRED, refused.reason)
        assertEquals(0, vehicle.writes, "an expired command must never reach the vehicle")
        assertEquals(CommandLifecycleState.DENIED, stepping.state(assertNotNull(refused.commandId)))
    }

    @Test
    fun `a car already exactly at the target is verified and says nothing moved`() {
        val vehicle = ScriptedVehicle(listOf(n(22.0)))
        val verified = assertIs<CommandResult.Verified>(execute(vehicle, Tool.TEMPERATURE, "temperature", n(22.0)))
        assertTrue(verified.alreadyAtTarget)
        assertEquals(1, vehicle.writes, "the write still ran the whole chain")
        assertTrue(sleeps.isEmpty(), "the state already holds, so no waiting")
    }

    @Test
    fun `a value that moved to the target is not marked as already there`() {
        val verified = assertIs<CommandResult.Verified>(execute(ScriptedVehicle(listOf(n(22.0), n(24.0))), Tool.TEMPERATURE, "temperature", n(24.0)))
        assertFalse(verified.alreadyAtTarget)
        assertEquals(n(24.0), verified.record.observedValue)
        assertEquals(CommandLifecycleState.VERIFIED, lifecycle.state(verified.command.commandId))
        assertTrue(audit.events().isEmpty(), "a clean success audits nothing")
    }

    @Test
    fun `power that never switches is a mismatch`() {
        assertNotSuccess(
            execute(ScriptedVehicle(listOf(Value.BooleanValue(false))), Tool.POWER, "power", Value.BooleanValue(true)),
            VerificationState.MISMATCH,
        )
    }

    @Test
    fun `an unreadable property is refused before anything is written`() {
        val vehicle = ScriptedVehicle(listOf(null))
        val refused = assertIs<CommandResult.Refused>(execute(vehicle, Tool.FAN, "speed", n(3.0)))
        assertEquals(RefusalReason.OBSERVATION_FAILED, refused.reason)
        assertNull(refused.commandId, "no command was minted")
        assertEquals(0, vehicle.writes)
    }

    @Test
    fun `the target must be a value that was actually written`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0)))
        assertFailsWith<IllegalArgumentException> {
            executor(vehicle).execute(call(Tool.FAN, "speed", n(3.0)), CommandAction.SET, n(5.0))
        }
        assertEquals(0, vehicle.writes)
    }

    // ---- settling: bounded, and only proof stops it early ----

    @Test
    fun `a value that arrives late is verified inside the window, with no wait after it`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0), n(0.0), n(0.0), n(3.0)))
        val verified = assertIs<CommandResult.Verified>(execute(vehicle, Tool.FAN, "speed", n(3.0)))
        assertFalse(verified.alreadyAtTarget)
        assertEquals(listOf(250L, 250L), sleeps)
        assertEquals(4, vehicle.readCount, "baseline, then three reads")
        assertEquals(VerificationStrategy.BOUNDED_POLLING, verified.record.strategy)
    }

    @Test
    fun `a first read at the target needs no wait`() {
        assertIs<CommandResult.Verified>(execute(ScriptedVehicle(listOf(n(0.0), n(3.0))), Tool.FAN, "speed", n(3.0)))
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun `a value that never arrives stops at the window's bound`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0)))
        assertNotSuccess(execute(vehicle, Tool.FAN, "speed", n(3.0)), VerificationState.MISMATCH)
        assertEquals(1 + 5, vehicle.readCount, "baseline plus maxReads = 1000 / 250 + 1")
        assertEquals(4, sleeps.size)
    }

    @Test
    fun `the verdict is what the last read shows`() {
        // Near the target mid-window, then gone: the last reading decides, not the best one.
        val vehicle = ScriptedVehicle(listOf(n(20.0), n(25.0), n(25.0), n(25.0), n(25.0), n(30.0)))
        assertNotSuccess(execute(vehicle, Tool.TEMPERATURE, "temperature", n(24.0)), VerificationState.MISMATCH)
    }

    @Test
    fun `a failed read mid-window is survived`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0), null, n(3.0)))
        assertIs<CommandResult.Verified>(execute(vehicle, Tool.FAN, "speed", n(3.0)))
    }

    @Test
    fun `a window that ends on a failed read is unknown, even after an earlier reading`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0), n(1.0), null))
        assertNull(assertNotSuccess(execute(vehicle, Tool.FAN, "speed", n(3.0)), VerificationState.UNKNOWN).record.observedValue)
    }

    @Test
    fun `an interrupted wait is unknown and keeps the interrupt`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0)))
        val result = execute(vehicle, Tool.FAN, "speed", n(3.0), sleeper = { throw InterruptedException() })
        assertNotSuccess(result, VerificationState.UNKNOWN)
        assertTrue(Thread.interrupted(), "the interrupt survives (and is cleared here for the next test)")
    }

    // ---- the command's deadline ----

    @Test
    fun `a write call that outlasts the deadline is a timeout, whatever the value now reads`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0), n(3.0)), onExecute = { now = now.plusSeconds(11) })
        val result = execute(vehicle, Tool.FAN, "speed", n(3.0))
        assertNull(assertNotSuccess(result, VerificationState.TIMEOUT).record.observedValue)
        assertEquals(1, vehicle.readCount, "only the baseline: no read can turn this into a success")
    }

    @Test
    fun `a deadline that passes while settling is a timeout`() {
        val vehicle = ScriptedVehicle(listOf(n(0.0)))
        val result = execute(vehicle, Tool.FAN, "speed", n(3.0), sleeper = { now = now.plusSeconds(11) })
        assertNotSuccess(result, VerificationState.TIMEOUT)
    }

    @Test
    fun `a matching read that came back after the deadline is a timeout, not a success`() {
        // The read itself outlasts the deadline: the value is right, the command is over.
        val vehicle = ScriptedVehicle(listOf(n(0.0), n(3.0)), onRead = { if (it == 2) now = now.plusSeconds(11) })
        assertNotSuccess(execute(vehicle, Tool.FAN, "speed", n(3.0)), VerificationState.TIMEOUT)
    }

    // ---- the provisional windows themselves ----

    @Test
    fun `every write tool has a window, and each fits inside the command deadline`() {
        val writes = MvpToolCatalog.ALL.filter { it.execution != com.aurocopilot.domain.ExecutionSemantics.GET_PROPERTY }
        assertEquals(writes.map { it.name }.toSet(), VerificationSettleProfiles.PROVISIONAL.keys)
        (VerificationSettleProfiles.PROVISIONAL.values + VerificationSettleProfiles.PROVISIONAL_DEFAULT).forEach {
            assertTrue(it.windowMillis < CommandExecutor.DEFAULT_TIMEOUT_MILLIS, "$it")
        }
    }
}
