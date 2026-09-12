package com.aurocopilot.safety

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Bounds, thread-safety, and defensive-copy tests for [InMemoryBoundedAuditLog]
 * (Phase 0.5 §23).
 */
class SecurityAuditLogBoundsTest {

    @Test
    fun capacityOneKeepsOnlyLatest() {
        val log = InMemoryBoundedAuditLog(capacity = 1)
        val e1 = eventOf("PERMISSION_DENIAL")
        val e2 = eventOf("POLICY_DENIAL")
        val e3 = eventOf("VERIFICATION_MISMATCH")

        log.record(e1)
        log.record(e2)
        log.record(e3)

        assertEquals(1, log.events().size)
        assertEquals(e3.eventId, log.events().single().eventId)
    }

    @Test
    fun concurrentRecordingNeverExceedsCapacity() {
        val capacity = 50
        val log = InMemoryBoundedAuditLog(capacity = capacity)
        val threadCount = 4
        val eventsPerThread = 250
        val latch = CountDownLatch(threadCount)
        val executor = Executors.newFixedThreadPool(threadCount)

        repeat(threadCount) { threadIndex ->
            executor.submit {
                repeat(eventsPerThread) { eventIndex ->
                    log.record(
                        SecurityEvent.of(
                            type = SecurityEventType.PERMISSION_DENIAL,
                            occurredAt = java.time.Instant.now(),
                            correlationId = UUID.randomUUID(),
                            errorType = com.aurocopilot.domain.ErrorType.PERMISSION_ERROR,
                        ),
                    )
                }
                latch.countDown()
            }
        }

        latch.await()
        executor.shutdown()

        val events = log.events()
        assertEquals(capacity, events.size, "Log must never exceed its capacity under concurrency")
        // All events must be valid SecurityEvents (no corruption from concurrent access).
        assertTrue(events.all { it.type == SecurityEventType.PERMISSION_DENIAL })
    }

    @Test
    fun eventsReturnsDefensiveCopy() {
        val log = InMemoryBoundedAuditLog(capacity = 10)
        val e1 = eventOf("PERMISSION_DENIAL")
        log.record(e1)

        val snapshot = log.events()
        assertEquals(1, snapshot.size)

        // The returned list is a defensive copy (toList() -> immutable in Kotlin).
        // Mutating it must throw, proving it doesn't share the log's internal storage.
        var threw = false
        try {
            (snapshot as MutableList<SecurityEvent>).clear()
        } catch (e: UnsupportedOperationException) {
            threw = true
        }
        assertTrue(threw, "events() must return an immutable defensive copy")
        assertEquals(1, log.events().size, "Log must be unaffected by attempts to mutate the snapshot")
    }

    @Test
    fun clearThenRecordWorks() {
        val log = InMemoryBoundedAuditLog(capacity = 10)
        log.record(eventOf("PERMISSION_DENIAL"))
        log.record(eventOf("POLICY_DENIAL"))
        assertEquals(2, log.events().size)

        log.clear()
        assertEquals(0, log.events().size)

        log.record(eventOf("VERIFICATION_MISMATCH"))
        assertEquals(1, log.events().size)
        assertEquals(SecurityEventType.VERIFICATION_MISMATCH, log.events().single().type)
    }

    @Test
    fun capacityBoundEvictsOldestFirst() {
        val log = InMemoryBoundedAuditLog(capacity = 3)
        val e1 = eventOf("PERMISSION_DENIAL")
        val e2 = eventOf("POLICY_DENIAL")
        val e3 = eventOf("VERIFICATION_MISMATCH")
        val e4 = eventOf("REPLAY_REJECTED")

        log.record(e1)
        log.record(e2)
        log.record(e3)
        log.record(e4)

        val events = log.events()
        assertEquals(3, events.size)
        assertEquals(e2.eventId, events[0].eventId)
        assertEquals(e3.eventId, events[1].eventId)
        assertEquals(e4.eventId, events[2].eventId)
    }

    private fun eventOf(typeWire: String): SecurityEvent = SecurityEvent.of(
        type = SecurityEventType.valueOf(typeWire),
        occurredAt = java.time.Instant.now(),
        correlationId = UUID.randomUUID(),
    )
}
