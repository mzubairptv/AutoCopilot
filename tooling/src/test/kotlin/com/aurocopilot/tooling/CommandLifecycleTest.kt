package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): the command lifecycle tracker (roadmap §20) against
 * the pinned §13.1 state machine, plus the Phase 0.5 replay and expiry invariants.
 */
class CommandLifecycleTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private val commandId = UUID.nameUUIDFromBytes("command-1".toByteArray())

    /** Fixed clock so deadline math is deterministic; tests advance it explicitly. */
    private var now: Instant = t0
    private val clock = { now }

    private val tracker = CommandLifecycleTracker(clock = clock)

    private fun command(
        id: UUID = commandId,
        timestamp: Instant = t0,
        timeoutMs: Int = 10_000,
    ) = VehicleCommand(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = id,
        correlationId = UUID.nameUUIDFromBytes("correlation-1".toByteArray()),
        capability = "HVAC_TEMPERATURE_CONTROL",
        action = CommandAction.SET,
        arguments = mapOf("temperature" to Value.NumberValue(22.0)),
        safetyClassification = SafetyClassification.COMFORT,
        authorizationRef = UUID.nameUUIDFromBytes("authorization-1".toByteArray()),
        timestamp = timestamp,
        timeout = timeoutMs,
    )

    // ---- happy path ----

    @Test
    fun `a command walks the pinned happy path exactly`() {
        tracker.register(command())
        assertEquals(CommandLifecycleState.CREATED, tracker.state(commandId))

        val expected = listOf(
            CommandLifecycleState.VALIDATED,
            CommandLifecycleState.POLICY_CHECKED,
            CommandLifecycleState.AUTHORIZED,
            CommandLifecycleState.EXECUTING,
            CommandLifecycleState.REPORTED,
            CommandLifecycleState.VERIFYING,
            CommandLifecycleState.VERIFIED,
        )
        for (state in expected) {
            assertEquals(state, tracker.advance(commandId))
        }
        assertTrue(tracker.isTerminal(commandId))
    }

    // ---- illegal transitions (any transition not drawn in §13.1) ----

    @Test
    fun `CREATED can never jump straight to EXECUTING (no-shortcut rule)`() {
        tracker.register(command())
        assertFailsWith<CommandLifecycleException> {
            tracker.transition(commandId, CommandLifecycleState.EXECUTING)
        }
        assertEquals(CommandLifecycleState.CREATED, tracker.state(commandId))
    }

    @Test
    fun `backwards transitions are rejected`() {
        tracker.register(command())
        tracker.advance(commandId) // VALIDATED
        assertFailsWith<CommandLifecycleException> {
            tracker.transition(commandId, CommandLifecycleState.CREATED)
        }
    }

    @Test
    fun `terminal states have no outgoing transitions`() {
        tracker.register(command())
        repeat(7) { tracker.advance(commandId) } // -> VERIFIED
        assertFailsWith<CommandLifecycleException> {
            tracker.transition(commandId, CommandLifecycleState.VERIFYING)
        }
    }

    @Test
    fun `transitions on untracked commands are refused`() {
        assertFailsWith<CommandLifecycleException> {
            tracker.transition(commandId, CommandLifecycleState.VALIDATED)
        }
        assertNull(tracker.state(commandId))
    }

    // ---- replay invariant (Phase 0.5: replay detected -> DENY) ----

    @Test
    fun `re-registering the same commandId is refused as a replay`() {
        tracker.register(command())
        assertFailsWith<CommandReplayException> {
            tracker.register(command())
        }
    }

    @Test
    fun `a different command with a fresh id registers normally after a replay refusal`() {
        tracker.register(command())
        val secondId = UUID.nameUUIDFromBytes("command-2".toByteArray())
        assertEquals(
            CommandLifecycleState.CREATED,
            tracker.register(command(id = secondId)),
        )
        assertFalse(tracker.isTerminal(secondId))
    }

    // ---- expiry invariant (Phase 0.5: expired command -> DENY) ----

    @Test
    fun `forward transitions past the deadline are refused with CommandExpiredException`() {
        tracker.register(command(timeoutMs = 1_000))
        now = t0.plusSeconds(2) // deadline was t0 + 1s
        assertFailsWith<CommandExpiredException> {
            tracker.advance(commandId)
        }
    }

    /** ADR-133's exemptions start only after the write: past the deadline, nothing may start executing. */
    @Test
    fun `past the deadline an authorized command cannot start executing`() {
        tracker.register(command(timeoutMs = 1_000))
        repeat(3) { tracker.advance(commandId) } // -> AUTHORIZED
        now = t0.plusSeconds(2)
        assertFailsWith<CommandExpiredException> { tracker.transition(commandId, CommandLifecycleState.EXECUTING) }
        assertEquals(CommandLifecycleState.AUTHORIZED, tracker.state(commandId))
    }

    /** ADR-133: a write that overran can still end, and it can never end as VERIFIED. */
    @Test
    fun `past the deadline a sent command can reach EXECUTION_FAILED but never VERIFIED`() {
        tracker.register(command(timeoutMs = 1_000))
        repeat(4) { tracker.advance(commandId) } // -> EXECUTING
        now = t0.plusSeconds(2)
        assertTrue(tracker.isExpired(commandId))

        tracker.transition(commandId, CommandLifecycleState.REPORTED)
        tracker.transition(commandId, CommandLifecycleState.VERIFYING)
        assertFailsWith<CommandExpiredException> { tracker.transition(commandId, CommandLifecycleState.VERIFIED) }
        assertEquals(CommandLifecycleState.EXECUTION_FAILED, tracker.transition(commandId, CommandLifecycleState.EXECUTION_FAILED))
    }

    @Test
    fun `denyForExpiry moves an expired pre-execution command to the terminal DENIED state`() {
        tracker.register(command(timeoutMs = 1_000))
        now = t0.plusSeconds(2)
        assertEquals(CommandLifecycleState.DENIED, tracker.denyForExpiry(commandId))
        assertTrue(tracker.isTerminal(commandId))
    }

    @Test
    fun `denyForExpiry is refused while the command is still live`() {
        tracker.register(command(timeoutMs = 10_000))
        assertFailsWith<IllegalStateException> {
            tracker.denyForExpiry(commandId)
        }
    }

    @Test
    fun `expiry denial is not applicable once execution has begun`() {
        tracker.register(command(timeoutMs = 10_000))
        repeat(4) { tracker.advance(commandId) } // -> EXECUTING
        now = t0.plusSeconds(60)
        assertFailsWith<IllegalStateException> {
            tracker.denyForExpiry(commandId)
        }
        // Execution-stage overrun surfaces through the adapter result / verification path.
        assertEquals(CommandLifecycleState.EXECUTING, tracker.state(commandId))
    }

    // ---- denial escape (pre-execution fail-closed stages) ----

    @Test
    fun `DENIED is reachable from every post-validation pre-execution stage and is terminal`() {
        for (preSteps in 1..3) { // VALIDATED..AUTHORIZED
            val local = CommandLifecycleTracker(clock = clock)
            val id = UUID.nameUUIDFromBytes("command-deny-$preSteps".toByteArray())
            local.register(command(id = id))
            repeat(preSteps) { local.advance(id) }
            assertEquals(CommandLifecycleState.DENIED, local.transition(id, CommandLifecycleState.DENIED))
            assertTrue(local.isTerminal(id))
        }
    }

    @Test
    fun `EXECUTION_FAILED is the execution-stage failure terminal`() {
        tracker.register(command())
        repeat(4) { tracker.advance(commandId) } // -> EXECUTING
        assertEquals(
            CommandLifecycleState.EXECUTION_FAILED,
            tracker.transition(commandId, CommandLifecycleState.EXECUTION_FAILED),
        )
        assertTrue(tracker.isTerminal(commandId))
    }

    // ---- verification-failure escape (ADR-018 D3) ----

    @Test
    fun `VERIFYING to EXECUTION_FAILED is the legal verification-failure escape (ADR-018 D3)`() {
        tracker.register(command())
        repeat(6) { tracker.advance(commandId) } // -> VERIFYING
        assertEquals(
            CommandLifecycleState.EXECUTION_FAILED,
            tracker.transition(commandId, CommandLifecycleState.EXECUTION_FAILED),
        )
        assertTrue(tracker.isTerminal(commandId))
    }

    @Test
    fun `the verification-failure escape terminates - EXECUTION_FAILED has no outgoing edges`() {
        tracker.register(command())
        repeat(6) { tracker.advance(commandId) } // -> VERIFYING
        tracker.transition(commandId, CommandLifecycleState.EXECUTION_FAILED)
        for (to in CommandLifecycleState.entries - CommandLifecycleState.EXECUTION_FAILED) {
            assertFailsWith<CommandLifecycleException>("EXECUTION_FAILED -> $to must be rejected") {
                tracker.transition(commandId, to)
            }
        }
    }

    @Test
    fun `the verification-failure escape does not shortcut the happy path - REPORTED still required`() {
        tracker.register(command())
        repeat(5) { tracker.advance(commandId) } // -> REPORTED
        assertFailsWith<CommandLifecycleException> {
            tracker.transition(commandId, CommandLifecycleState.EXECUTION_FAILED)
        }
        assertEquals(CommandLifecycleState.REPORTED, tracker.state(commandId))
    }

    // ---- exhaustive §13.1 matrix: every (from, to) pair, not just spot checks ----
    // Data-driven over CommandLifecycleState.LEGAL_TRANSITIONS, so it exercises the full
    // amended graph including the ADR-018 D3 edge (VERIFYING -> EXECUTION_FAILED): every
    // ordered (from, to) pair outside the pinned graph is asserted rejected, every pair
    // inside it asserted to succeed.

    /** Drives a freshly registered command to [target] through the pinned graph. */
    private fun driveTo(local: CommandLifecycleTracker, id: UUID, target: CommandLifecycleState) {
        when (target) {
            CommandLifecycleState.CREATED -> Unit
            CommandLifecycleState.VALIDATED -> local.advance(id)
            CommandLifecycleState.POLICY_CHECKED -> repeat(2) { local.advance(id) }
            CommandLifecycleState.AUTHORIZED -> repeat(3) { local.advance(id) }
            CommandLifecycleState.EXECUTING -> repeat(4) { local.advance(id) }
            CommandLifecycleState.REPORTED -> repeat(5) { local.advance(id) }
            CommandLifecycleState.VERIFYING -> repeat(6) { local.advance(id) }
            CommandLifecycleState.VERIFIED -> repeat(7) { local.advance(id) }
            CommandLifecycleState.DENIED -> {
                local.advance(id) // VALIDATED (a pre-execution stage)
                local.transition(id, CommandLifecycleState.DENIED)
            }
            CommandLifecycleState.EXECUTION_FAILED -> {
                repeat(4) { local.advance(id) } // EXECUTING
                local.transition(id, CommandLifecycleState.EXECUTION_FAILED)
            }
        }
        assertEquals(target, local.state(id))
    }

    @Test
    fun `every state-to-state move outside the pinned graph is rejected and every inside one succeeds`() {
        for (from in CommandLifecycleState.entries) {
            for (to in CommandLifecycleState.entries) {
                val local = CommandLifecycleTracker(clock = clock)
                val id = UUID.nameUUIDFromBytes("matrix-$from-$to".toByteArray())
                local.register(command(id = id))
                driveTo(local, id, from)

                val legal = to in CommandLifecycleState.LEGAL_TRANSITIONS.getValue(from)
                if (legal) {
                    assertEquals(to, local.transition(id, to), "$from -> $to must succeed")
                } else {
                    assertFailsWith<CommandLifecycleException>("$from -> $to must be rejected") {
                        local.transition(id, to)
                    }
                    assertEquals(from, local.state(id), "$from must be unchanged after refusal")
                }
            }
        }
    }
}
