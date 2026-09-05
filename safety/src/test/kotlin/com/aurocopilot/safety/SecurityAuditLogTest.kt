package com.aurocopilot.safety

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Audit-log tests (Phase 0.5 §23 "local, bounded, privacy-aware"; §20 Diagnostics scope):
 *  - recording never fails and the store is bounded (oldest evicted at capacity);
 *  - events are viewable oldest-first and clearable (§20 view/reset);
 *  - no free-text path exists: the event shape is the only recorded content.
 */
class SecurityAuditLogTest {

    private var clock = Instant.parse("2026-09-05T12:00:00Z")

    private fun event(type: SecurityEventType = SecurityEventType.REPLAY_REJECTED): SecurityEvent {
        clock = clock.plusSeconds(1)
        return SecurityEvent.of(type = type, occurredAt = clock, correlationId = UUID.randomUUID())
    }

    @Test
    fun `log is bounded and evicts the oldest event at capacity`() {
        val log = InMemoryBoundedAuditLog(capacity = 3)
        val first = event()
        val second = event()
        val third = event()
        val newest = event()
        log.record(first)
        log.record(second)
        log.record(third)
        log.record(newest)

        val retained = log.events()
        assertEquals(3, retained.size, "capacity exceeded: oldest must be evicted, never dropped silently")
        assertEquals(second.eventId, retained[0].eventId, "capacity exceeded: the OLDEST retained event should be the second recorded")
        assertEquals(third.eventId, retained[1].eventId)
        assertEquals(newest.eventId, retained[2].eventId)
    }

    @Test
    fun `events are viewable oldest-first and clearable (section-20 diagnostics scope)`() {
        val log = InMemoryBoundedAuditLog(capacity = 10)
        val a = event()
        val b = event()
        val c = event()
        log.record(a)
        log.record(b)
        log.record(c)

        // §20 Diagnostics view.
        assertEquals(listOf(a.eventId, b.eventId, c.eventId), log.events().map { it.eventId })

        // §20 Diagnostics reset.
        log.clear()
        assertTrue(log.events().isEmpty(), "clear must delete every retained event (§20 reset)")
    }

    @Test
    fun `record never throws even at capacity and capacity is fixed and positive`() {
        val log = InMemoryBoundedAuditLog(capacity = 2)
        repeat(50) { log.record(event()) }
        assertEquals(2, log.events().size, "recording beyond capacity must evict, never throw")
        assertFailsWith<IllegalArgumentException> { InMemoryBoundedAuditLog(capacity = 0) }
    }

    @Test
    fun `privacy by construction - event carries no free-text transcript field`() {
        // §22 never-log list (raw audio, full transcripts, PII, location) is structurally
        // unrepresentable: the event's only members are closed enums, a closed domain
        // ErrorType, and ids. This test pins that the shape did not silently grow a
        // free-text carrier. (Plain JVM reflection — kotlin-reflect is not on the classpath.)
        val fieldNames = SecurityEvent::class.java.declaredFields.map { it.name }
        val textCarriers = listOf("text", "transcript", "utterance", "detail", "message", "audio", "location")
        val violations = textCarriers.filter { carrier ->
            fieldNames.any { it.lowercase().contains(carrier) }
        }
        assertTrue(
            violations.isEmpty(),
            "SecurityEvent must stay free of transcript/PII carriers (§22): found $violations in ${SecurityEvent::class.simpleName}",
        )
    }
}
