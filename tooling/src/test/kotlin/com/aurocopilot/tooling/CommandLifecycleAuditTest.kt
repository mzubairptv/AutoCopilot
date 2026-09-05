package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.Value
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.safety.SecurityInvariant
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Sprint 8 audit-emission tests (roadmap §26, ADR-021 D2): CommandLifecycleTracker is one
 * of the deterministic gates that OBSERVE refusal outcomes, so the refusals it owns are
 * audited into the §23 security log at the gate — register-collision -> REPLAY_REJECTED,
 * denyForExpiry -> POLICY_DENIAL with the §4 EXPIRED_COMMAND invariant. The audit sink is
 * optional: the tracker behaves identically when none is wired (the pre-Sprint-8 tests
 * pin that unchanged behavior).
 */
class CommandLifecycleAuditTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }
    private val commandId = UUID.nameUUIDFromBytes("command-audit-1".toByteArray())

    private fun command(id: UUID = commandId, timestamp: Instant = t0) = VehicleCommand(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = id,
        correlationId = UUID.nameUUIDFromBytes("correlation-audit".toByteArray()),
        capability = "HVAC_TEMPERATURE_CONTROL",
        action = CommandAction.SET,
        arguments = mapOf("temperature" to Value.NumberValue(22.0)),
        safetyClassification = SafetyClassification.COMFORT,
        authorizationRef = UUID.nameUUIDFromBytes("authorization-audit".toByteArray()),
        timestamp = timestamp,
        timeout = 10_000,
    )

    @Test
    fun `register collision is audited as REPLAY_REJECTED with the commandId correlation`() {
        val audit = InMemoryBoundedAuditLog()
        val tracker = CommandLifecycleTracker(clock = clock, audit = audit)
        tracker.register(command())

        assertFailsWith<CommandReplayException> { tracker.register(command()) }

        val events = audit.events()
        assertEquals(1, events.size)
        assertEquals(SecurityEventType.REPLAY_REJECTED, events.single().type)
        assertEquals(commandId, events.single().correlationId, "the refused commandId is the correlation subject")
        assertEquals(CURRENT_SCHEMA_VERSION, events.single().schemaVersion, "ADR-015: cross-boundary event carries schemaVersion")
    }

    @Test
    fun `expiry denial is audited as POLICY_DENIAL with the EXPIRED_COMMAND invariant`() {
        val audit = InMemoryBoundedAuditLog()
        val tracker = CommandLifecycleTracker(clock = clock, audit = audit)
        tracker.register(command())

        now = t0.plusMillis(10_001) // deadline passed
        tracker.denyForExpiry(commandId)

        val events = audit.events()
        assertEquals(1, events.size)
        assertEquals(SecurityEventType.POLICY_DENIAL, events.single().type)
        assertEquals(SecurityInvariant.EXPIRED_COMMAND, events.single().invariant)
        assertEquals(commandId, events.single().correlationId)
    }

    @Test
    fun `happy path and healthy expiry-adjacent operations emit nothing`() {
        val audit = InMemoryBoundedAuditLog()
        val tracker = CommandLifecycleTracker(clock = clock, audit = audit)
        tracker.register(command())
        tracker.advance(commandId) // CREATED -> VALIDATED (live deadline: no event)

        assertTrue(audit.events().isEmpty(), "no refusal occurred — the audit log must stay empty")
    }
}
