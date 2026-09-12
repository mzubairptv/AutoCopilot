package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Explicit supplementary tests for terminal-state invariants in [CommandLifecycleTracker]
 * (spec §13.1). The exhaustive state-pair matrix in [CommandLifecycleTest] already covers
 * these implicitly; this file provides readable, documentation-grade explicit tests.
 */
class CommandLifecycleTerminalStateTest {

    private val now = Instant.parse("2026-01-01T00:00:00Z")
    private val clock = { now }

    private fun command(id: UUID = UUID.randomUUID()): VehicleCommand = VehicleCommand(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = id,
        correlationId = UUID.randomUUID(),
        capability = "HVAC_TEMPERATURE_CONTROL",
        action = com.aurocopilot.domain.CommandAction.SET,
        arguments = mapOf("temperature" to com.aurocopilot.domain.Value.NumberValue(22.0)),
        safetyClassification = SafetyClassification.COMFORT,
        authorizationRef = UUID.randomUUID(),
        timestamp = now,
        timeout = 10_000,
    )

    @Test
    fun verifiedTerminalRejectsAllTransitions() {
        val tracker = CommandLifecycleTracker(clock = clock)
        val cmd = command()
        tracker.register(cmd)
        // Advance through the happy path to VERIFIED.
        tracker.advance(cmd.commandId) // CREATED -> VALIDATED
        tracker.advance(cmd.commandId) // VALIDATED -> POLICY_CHECKED
        tracker.advance(cmd.commandId) // POLICY_CHECKED -> AUTHORIZED
        tracker.advance(cmd.commandId) // AUTHORIZED -> EXECUTING
        tracker.advance(cmd.commandId) // EXECUTING -> REPORTED
        tracker.advance(cmd.commandId) // REPORTED -> VERIFYING
        tracker.advance(cmd.commandId) // VERIFYING -> VERIFIED
        assertTrue(tracker.isTerminal(cmd.commandId))

        // Any further transition from VERIFIED must be rejected.
        for (state in CommandLifecycleState.entries) {
            assertFailsWith<CommandLifecycleException>("VERIFIED -> $state must be illegal") {
                tracker.transition(cmd.commandId, state)
            }
        }
    }

    @Test
    fun deniedTerminalRejectsAllTransitions() {
        val tracker = CommandLifecycleTracker(clock = clock)
        val cmd = command()
        tracker.register(cmd)
        tracker.transition(cmd.commandId, CommandLifecycleState.VALIDATED)
        tracker.transition(cmd.commandId, CommandLifecycleState.DENIED)
        assertTrue(tracker.isTerminal(cmd.commandId))

        for (state in CommandLifecycleState.entries) {
            assertFailsWith<CommandLifecycleException>("DENIED -> $state must be illegal") {
                tracker.transition(cmd.commandId, state)
            }
        }
    }

    @Test
    fun executionFailedTerminalRejectsAllTransitions() {
        val tracker = CommandLifecycleTracker(clock = clock)
        val cmd = command()
        tracker.register(cmd)
        tracker.advance(cmd.commandId) // CREATED -> VALIDATED
        tracker.advance(cmd.commandId) // VALIDATED -> POLICY_CHECKED
        tracker.advance(cmd.commandId) // POLICY_CHECKED -> AUTHORIZED
        tracker.advance(cmd.commandId) // AUTHORIZED -> EXECUTING
        tracker.transition(cmd.commandId, CommandLifecycleState.EXECUTION_FAILED)
        assertTrue(tracker.isTerminal(cmd.commandId))

        for (state in CommandLifecycleState.entries) {
            assertFailsWith<CommandLifecycleException>("EXECUTION_FAILED -> $state must be illegal") {
                tracker.transition(cmd.commandId, state)
            }
        }
    }

    @Test
    fun denyForExpiryOnTerminalCommandThrows() {
        val tracker = CommandLifecycleTracker(clock = clock)
        val cmd = command()
        tracker.register(cmd)
        tracker.advance(cmd.commandId) // CREATED -> VALIDATED
        tracker.transition(cmd.commandId, CommandLifecycleState.DENIED)

        assertFailsWith<IllegalStateException> {
            tracker.denyForExpiry(cmd.commandId)
        }
    }

    @Test
    fun reRegisterTerminalCommandIdThrowsReplay() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val tracker = CommandLifecycleTracker(clock = clock, audit = audit)
        val cmd = command()
        tracker.register(cmd)
        tracker.advance(cmd.commandId)
        tracker.transition(cmd.commandId, CommandLifecycleState.DENIED)

        // Re-registering the same commandId after terminal must be refused as replay.
        assertFailsWith<CommandReplayException> {
            tracker.register(cmd)
        }
        assertTrue(audit.events().any { it.type == com.aurocopilot.safety.SecurityEventType.REPLAY_REJECTED })
    }
}
