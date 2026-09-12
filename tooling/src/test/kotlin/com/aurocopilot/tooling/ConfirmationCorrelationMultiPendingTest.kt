package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Multi-pending and unknown-id behavior for [ConfirmationCorrelationRegistry] (spec §13.2).
 */
class ConfirmationCorrelationMultiPendingTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now = t0
    private val clock = { now }

    private fun pendingDecision(correlationId: UUID): PolicyDecision = PolicyDecision(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        decisionId = UUID.randomUUID(),
        toolCallId = UUID.randomUUID(),
        outcome = PolicyOutcome.NEEDS_CONFIRMATION,
        denyReason = null,
        authorizationRef = null,
        confirmationCorrelationId = correlationId,
        timestamp = now,
    )

    private fun toolCall(toolName: String = "set_hvac_temperature"): ToolCall = ToolCall(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        toolCallId = UUID.randomUUID(),
        intentId = UUID.randomUUID(),
        toolName = toolName,
        boundArguments = mapOf("temperature" to Value.NumberValue(24.0)),
        requiredCapability = "HVAC_TEMPERATURE_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        timestamp = now,
    )

    @Test
    fun twoPendingConfirmationsConsumeSecondLeavesFirst() {
        val registry = ConfirmationCorrelationRegistry(clock = clock)
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()

        registry.registerPending(pendingDecision(id1), toolCall("set_hvac_temperature"))
        registry.registerPending(pendingDecision(id2), toolCall("set_audio_volume"))
        assertEquals(2, registry.pendingCount())

        val consumed = registry.consume(id2)
        assertNotNull(consumed)
        assertEquals("set_audio_volume", consumed.toolCall.toolName)
        assertEquals(1, registry.pendingCount())

        // The first confirmation is still pending.
        assertNotNull(registry.consume(id1))
        assertEquals(0, registry.pendingCount())
    }

    @Test
    fun unknownIdDoesNotAffectEitherPending() {
        val registry = ConfirmationCorrelationRegistry(clock = clock)
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()

        registry.registerPending(pendingDecision(id1), toolCall("set_hvac_temperature"))
        registry.registerPending(pendingDecision(id2), toolCall("set_audio_volume"))
        assertEquals(2, registry.pendingCount())

        val unknownId = UUID.randomUUID()
        val consumed = registry.consume(unknownId)
        assertNull(consumed)
        assertEquals(2, registry.pendingCount())
    }

    @Test
    fun expiryPurgesOnlyExpiredEntries() {
        val registry = ConfirmationCorrelationRegistry(
            confirmationTimeoutMillis = 1_000,
            clock = clock,
        )
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()

        registry.registerPending(pendingDecision(id1), toolCall("set_hvac_temperature"))
        now = now.plusMillis(500)
        registry.registerPending(pendingDecision(id2), toolCall("set_audio_volume"))
        assertEquals(2, registry.pendingCount())

        // Advance past the deadline for id1 only.
        now = now.plusMillis(600)
        assertEquals(1, registry.pendingCount())

        // id1 is expired and removed; id2 is still valid (registered at t0+500, deadline 1000, now t0+1100).
        val consumed = registry.consume(id2)
        assertNotNull(consumed)
        assertEquals("set_audio_volume", consumed.toolCall.toolName)
        assertEquals(0, registry.pendingCount())
    }

    @Test
    fun consumeIsSingleUseAndReplayDiscards() {
        val registry = ConfirmationCorrelationRegistry(clock = clock)
        val id1 = UUID.randomUUID()

        registry.registerPending(pendingDecision(id1), toolCall("set_hvac_temperature"))
        assertEquals(1, registry.pendingCount())

        val first = registry.consume(id1)
        assertNotNull(first)
        assertEquals(0, registry.pendingCount())

        // Replaying the same id must discard (single-use).
        val replay = registry.consume(id1)
        assertNull(replay)
    }
}
