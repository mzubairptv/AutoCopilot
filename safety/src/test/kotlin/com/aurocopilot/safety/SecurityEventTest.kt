package com.aurocopilot.safety

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Security-event vocabulary tests (Phase 0.5 §23; ADR-021 D4):
 *  - the type vocabulary is closed at §23's seven classes;
 *  - [SecurityInvariant] rows are legal only on the POLICY_DENIAL class;
 *  - ADR-015: every event carries a valid schemaVersion.
 */
class SecurityEventTest {

    private val t0 = Instant.parse("2026-09-05T12:00:00Z")

    @Test
    fun `type vocabulary is closed at the seven section-23 classes`() {
        assertEquals(
            setOf(
                SecurityEventType.POLICY_DENIAL,
                SecurityEventType.PERMISSION_DENIAL,
                SecurityEventType.REPLAY_REJECTED,
                SecurityEventType.MALFORMED_TOOL_OUTPUT,
                SecurityEventType.VERIFICATION_MISMATCH,
                SecurityEventType.MODEL_FAILURE,
                SecurityEventType.UNEXPECTED_GRAPH_TERMINATION,
            ),
            SecurityEventType.entries.toSet(),
            "Phase 0.5 §23 names exactly seven auditable classes; ADR-021 D4 forbids adding more",
        )
    }

    @Test
    fun `event carries schemaVersion and correlation (ADR-015 cross-boundary shape)`() {
        val id = UUID.randomUUID()
        val commandId = UUID.randomUUID()
        val event = SecurityEvent.of(
            type = SecurityEventType.REPLAY_REJECTED,
            occurredAt = t0,
            eventId = id,
            correlationId = commandId,
        )
        assertEquals(CURRENT_SCHEMA_VERSION, event.schemaVersion)
        assertEquals(id, event.eventId)
        assertEquals(commandId, event.correlationId)
        assertNull(event.errorType)
        assertNull(event.invariant)
    }

    @Test
    fun `invariant is legal only on the POLICY_DENIAL class`() {
        val ok = SecurityEvent.of(
            type = SecurityEventType.POLICY_DENIAL,
            occurredAt = t0,
            correlationId = UUID.randomUUID(),
            invariant = SecurityInvariant.EXPIRED_COMMAND,
        )
        assertEquals(SecurityInvariant.EXPIRED_COMMAND, ok.invariant)

        // Every other §23 class must reject an invariant at construction (vocabulary
        // violation, never silently dropped).
        SecurityEventType.entries.filter { it != SecurityEventType.POLICY_DENIAL }.forEach { type ->
            assertFailsWith<IllegalStateException>(
                "invariant on $type must be a construction violation (ADR-021 D4)",
            ) {
                SecurityEvent.of(
                    type = type,
                    occurredAt = t0,
                    invariant = SecurityInvariant.EXPIRED_COMMAND,
                )
            }
        }
    }

    @Test
    fun `model failure can carry the provider error type from the closed domain taxonomy`() {
        val event = SecurityEvent.of(
            type = SecurityEventType.MODEL_FAILURE,
            occurredAt = t0,
            correlationId = UUID.randomUUID(),
            errorType = ErrorType.AI_ERROR,
        )
        assertEquals(ErrorType.AI_ERROR, event.errorType)
    }
}
