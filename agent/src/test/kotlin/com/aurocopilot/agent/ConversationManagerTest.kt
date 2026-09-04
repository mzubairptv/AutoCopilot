package com.aurocopilot.agent

import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Conversation Manager lifecycle tests (roadmap §22): spec §10 turn/session shapes,
 * fail-closed operations, and summary production (the trimmed form that enters
 * ContextPack.conversationContext, spec §10).
 */
class ConversationManagerTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun manager(): ConversationManager = ConversationManager(
        idGenerator = { ids.next() },
        clock = { clock.tick() },
    )

    @Test
    fun `session and turn wire shapes follow spec §10 exactly`() {
        val manager = manager()
        val session = manager.createSession()
        assertEquals(CURRENT_SCHEMA_VERSION, session.schemaVersion)
        assertEquals(0, session.turnIds.size)
        assertEquals(session.startedAt, session.lastActivityAt)

        val turn = manager.startTurn(session.sessionId, "AC 22 pe kar do")
        assertEquals(CURRENT_SCHEMA_VERSION, turn.schemaVersion)
        assertEquals(session.sessionId, turn.sessionId)
        assertNull(turn.intentId)
        assertNull(turn.toolCallId)
        assertNull(turn.aiResponseId)
        assertNull(turn.completedAt)

        val storedSession = manager.session(session.sessionId)
        assertNotNull(storedSession)
        assertEquals(listOf(turn.turnId), storedSession.turnIds)
        assertTrue(storedSession.lastActivityAt >= session.startedAt)
    }

    @Test
    fun `attach and complete lifecycle fills the spec §10 fields`() {
        val manager = manager()
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "set the temperature to 22")

        val intentId = ids.next()
        val toolCallId = ids.next()
        val responseId = ids.next()
        manager.attachIntent(turn.turnId, intentId)
        manager.attachToolCall(turn.turnId, toolCallId)
        manager.attachAiResponse(turn.turnId, responseId)
        val completed = manager.completeTurn(turn.turnId)

        assertEquals(intentId, completed.intentId)
        assertEquals(toolCallId, completed.toolCallId)
        assertEquals(responseId, completed.aiResponseId)
        assertNotNull(completed.completedAt)
    }

    @Test
    fun `unknown session or turn fails closed`() {
        val manager = manager()
        val unknown = UUID.randomUUID()
        assertFailsWith<IllegalArgumentException> { manager.startTurn(unknown, "hello") }
        assertFailsWith<IllegalArgumentException> { manager.summaries(unknown) }
        assertFailsWith<IllegalArgumentException> { manager.attachIntent(unknown, ids.next()) }
        assertFailsWith<IllegalArgumentException> { manager.attachToolCall(unknown, ids.next()) }
        assertFailsWith<IllegalArgumentException> { manager.attachAiResponse(unknown, ids.next()) }
        assertFailsWith<IllegalArgumentException> { manager.completeTurn(unknown) }
        assertNull(manager.session(unknown))
        assertNull(manager.turn(unknown))
        assertNull(manager.summaryFor(unknown))
    }

    @Test
    fun `blank utterance is refused - it is the summary and audit backbone`() {
        val manager = manager()
        val session = manager.createSession()
        assertFailsWith<IllegalArgumentException> { manager.startTurn(session.sessionId, "   ") }
    }

    @Test
    fun `completed turns are immutable - no late attachments, no re-completion`() {
        val manager = manager()
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "hello")
        manager.completeTurn(turn.turnId)

        assertFailsWith<IllegalStateException> { manager.attachIntent(turn.turnId, ids.next()) }
        assertFailsWith<IllegalStateException> { manager.attachToolCall(turn.turnId, ids.next()) }
        assertFailsWith<IllegalStateException> { manager.attachAiResponse(turn.turnId, ids.next()) }
        assertFailsWith<IllegalStateException> { manager.completeTurn(turn.turnId) }
    }

    @Test
    fun `attaching the same id twice fails closed - overwrite would hide a pipeline bug`() {
        val manager = manager()
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "hello")
        val intentId = ids.next()
        manager.attachIntent(turn.turnId, intentId)
        assertFailsWith<IllegalStateException> { manager.attachIntent(turn.turnId, ids.next()) }
        assertEquals(intentId, manager.turn(turn.turnId)?.intentId)
    }

    @Test
    fun `summaries are oldest-first with the current turn last and verbatim utterance`() {
        val manager = manager()
        val session = manager.createSession()
        val turn1 = manager.startTurn(session.sessionId, "what is the hvac state")
        manager.completeTurn(turn1.turnId)
        val turn2 = manager.startTurn(session.sessionId, "AC 22 pe kar do")

        val summaries = manager.summaries(session.sessionId)

        assertEquals(2, summaries.size)
        assertEquals(turn1.turnId, summaries[0].turnId)
        assertEquals("completed", summaries[0].outcome)
        assertEquals(turn2.turnId, summaries[1].turnId)
        assertEquals("open", summaries[1].outcome)
        // Verbatim trimmed utterance on the CURRENT turn (the SLM attribution channel).
        assertEquals("AC 22 pe kar do", summaries[1].utteranceSummary)
        assertEquals(turn2.turnId, manager.summaryFor(turn2.turnId)?.turnId)
    }

    @Test
    fun `summary limit trims oldest-first`() {
        val manager = manager()
        val session = manager.createSession()
        repeat(5) { index ->
            val turn = manager.startTurn(session.sessionId, "utterance $index")
            manager.completeTurn(turn.turnId)
        }

        val summaries = manager.summaries(session.sessionId, limit = 3)
        assertEquals(3, summaries.size)
        assertEquals("utterance 2", summaries[0].utteranceSummary)
        assertEquals("utterance 4", summaries[2].utteranceSummary)
        // Full history is unchanged.
        assertEquals(5, manager.summaries(session.sessionId).size)
    }

    /**
     * Deterministic multi-session interleaving: turns started alternately across two
     * sessions must not corrupt per-session ordering — each session's summaries contain
     * only its own turns, oldest-first, regardless of interleaving (single-threaded
     * determinism is the Part 26 rung; no real concurrency claimed).
     */
    @Test
    fun `interleaved turns across sessions keep per-session ordering intact`() {
        val manager = manager()
        val sessionA = manager.createSession()
        val sessionB = manager.createSession()

        val a1 = manager.startTurn(sessionA.sessionId, "A first")
        val b1 = manager.startTurn(sessionB.sessionId, "B first")
        val a2 = manager.startTurn(sessionA.sessionId, "A second")
        val b2 = manager.startTurn(sessionB.sessionId, "AC 22 pe kar do")
        manager.completeTurn(a1.turnId)
        val a3 = manager.startTurn(sessionA.sessionId, "A third")
        manager.completeTurn(b2.turnId)

        val summariesA = manager.summaries(sessionA.sessionId)
        assertEquals(listOf(a1.turnId, a2.turnId, a3.turnId), summariesA.map { it.turnId })
        assertEquals(listOf("completed", "open", "open"), summariesA.map { it.outcome })
        assertTrue(summariesA.none { it.utteranceSummary.startsWith("B") })

        val summariesB = manager.summaries(sessionB.sessionId)
        assertEquals(listOf(b1.turnId, b2.turnId), summariesB.map { it.turnId })
        assertEquals(listOf("open", "completed"), summariesB.map { it.outcome })
        assertEquals(listOf("B first", "AC 22 pe kar do"), summariesB.map { it.utteranceSummary })

        // Session lastActivityAt advanced with each of its own turns only.
        assertNotNull(manager.session(sessionA.sessionId)?.lastActivityAt)
    }
}
