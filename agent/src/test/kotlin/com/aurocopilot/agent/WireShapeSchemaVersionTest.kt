package com.aurocopilot.agent

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.agent.context.ConversationContext
import com.aurocopilot.agent.context.PreferenceSource
import com.aurocopilot.agent.context.PreferenceRecord
import com.aurocopilot.agent.conversation.ConversationSession
import com.aurocopilot.agent.conversation.ConversationTurn
import com.aurocopilot.agent.conversation.ConversationTurnSummary
import com.aurocopilot.agent.context.VehicleContext
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * ADR-015 schemaVersion discipline on the Sprint 4 wire-boundary shapes (ContextPack is
 * spec §9; ConversationTurn/ConversationSession are spec §10). Both are pinned wire shapes
 * living in :agent this sprint (placement flagged by the implementer): each carries
 * `schemaVersion` and must REJECT a value other than the pinned CURRENT_SCHEMA_VERSION at
 * construction time — a shape from another schema version is never silently accepted to
 * fail deep in a pipeline (spec §0 / requireSchemaVersion).
 */
class WireShapeSchemaVersionTest {

    private val ids = SequentialIds()

    private fun pack(schemaVersion: Int): ContextPack = ContextPack(
        schemaVersion = schemaVersion,
        turnId = ids.next(),
        coarseDomains = listOf("HVAC"),
        conversationContext = ConversationContext(
            turns = listOf(
                ConversationTurnSummary(turnId = ids.next(), utteranceSummary = "u", outcome = "open"),
            ),
            sessionId = ids.next(),
        ),
        vehicleContext = null,
        userContext = null,
        knowledgeContext = null,
        temporalContext = null,
        drivingContext = null,
        tokenBudget = 2048,
        assembledAt = Instant.ofEpochMilli(1_700_000_000_000L),
    )

    private fun turn(schemaVersion: Int): ConversationTurn = ConversationTurn(
        schemaVersion = schemaVersion,
        turnId = ids.next(),
        sessionId = ids.next(),
        userRequestId = ids.next(),
        intentId = null,
        toolCallId = null,
        aiResponseId = null,
        startedAt = Instant.ofEpochMilli(1_700_000_000_000L),
        completedAt = null,
    )

    private fun session(schemaVersion: Int): ConversationSession = ConversationSession(
        schemaVersion = schemaVersion,
        sessionId = ids.next(),
        startedAt = Instant.ofEpochMilli(1_700_000_000_000L),
        lastActivityAt = Instant.ofEpochMilli(1_700_000_000_000L),
        turnIds = emptyList(),
    )

    @Test
    fun `ContextPack carries the pinned schemaVersion`() {
        assertEquals(CURRENT_SCHEMA_VERSION, pack(CURRENT_SCHEMA_VERSION).schemaVersion)
    }

    @Test
    fun `ContextPack rejects a future schemaVersion (fail-closed, ADR-015)`() {
        assertFailsWith<IllegalArgumentException> { pack(schemaVersion = CURRENT_SCHEMA_VERSION + 1) }
    }

    @Test
    fun `ContextPack rejects a stale schemaVersion`() {
        assertFailsWith<IllegalArgumentException> { pack(schemaVersion = 0) }
    }

    @Test
    fun `ConversationTurn carries the pinned schemaVersion and rejects mismatches`() {
        assertEquals(CURRENT_SCHEMA_VERSION, turn(CURRENT_SCHEMA_VERSION).schemaVersion)
        assertFailsWith<IllegalArgumentException> { turn(schemaVersion = CURRENT_SCHEMA_VERSION + 1) }
        assertFailsWith<IllegalArgumentException> { turn(schemaVersion = 0) }
    }

    @Test
    fun `ConversationSession carries the pinned schemaVersion and rejects mismatches`() {
        assertEquals(CURRENT_SCHEMA_VERSION, session(CURRENT_SCHEMA_VERSION).schemaVersion)
        assertFailsWith<IllegalArgumentException> { session(schemaVersion = CURRENT_SCHEMA_VERSION + 1) }
        assertFailsWith<IllegalArgumentException> { session(schemaVersion = 0) }
    }

    @Test
    fun `PreferenceSource is a closed two-value set - unknown source is rejected, never coerced (spec §0, §9)`() {
        assertEquals(PreferenceSource.EXPLICIT, PreferenceSource.fromWire("explicit"))
        assertEquals(PreferenceSource.INFERRED, PreferenceSource.fromWire("inferred"))
        assertFailsWith<IllegalArgumentException> { PreferenceSource.fromWire("learned") }
        assertFailsWith<IllegalArgumentException> { PreferenceSource.fromWire("EXPLICIT") }
        assertFailsWith<IllegalArgumentException> { PreferenceSource.fromWire("") }
    }

    @Test
    fun `PreferenceRecord bounds are fail-closed - blank key and out-of-range confidence rejected`() {
        assertFailsWith<IllegalArgumentException> {
            PreferenceRecord(key = "  ", value = Value.NumberValue(22.0), confidence = 1.0f, source = PreferenceSource.EXPLICIT)
        }
        assertFailsWith<IllegalArgumentException> {
            PreferenceRecord(key = "k", value = Value.NumberValue(22.0), confidence = 1.4f, source = PreferenceSource.EXPLICIT)
        }
    }

    @Test
    fun `a ContextPack with every optional field null is a valid, expected state (spec §9)`() {
        val allNull = pack(CURRENT_SCHEMA_VERSION)
        assertEquals(null, allNull.vehicleContext)
        assertEquals(null, allNull.userContext)
        assertEquals(null, allNull.knowledgeContext)
        assertEquals(null, allNull.drivingContext)
        // conversationContext is populated by the assembler pipeline; a null one is still
        // constructible — the DECODER refuses it (attribution), not the shape.
        assertEquals(null, ContextPack(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = ids.next(),
            coarseDomains = emptyList(),
            conversationContext = null,
            vehicleContext = VehicleContext(properties = emptyMap(), capabilities = emptyList()),
            userContext = null,
            knowledgeContext = null,
            temporalContext = null,
            drivingContext = null,
            tokenBudget = 0,
            assembledAt = Instant.EPOCH,
        ).conversationContext)
    }
}
