package com.aurocopilot.agent.conversation

import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.memory.ConversationMemoryStore
import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.InMemoryConversationMemoryStore
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Sprint 21 (ADR-037): the conversation WRITE path's producer.
 *
 * What these tests pin:
 *
 *  - §12's per-turn fields actually land (speaker, text, language/register, timestamp,
 *    session), and the pair is recorded USER-then-ASSISTANT.
 *  - The one intent summary the turn outcome genuinely carries — a pending §13.2 confirmation
 *    names its tool — is recorded, and nothing is invented when it does not.
 *  - A storage failure does NOT propagate and does NOT rewrite the turn, but it is DISCLOSED
 *    via `lastWriteFailure` rather than swallowed. This is the deliberate alternative to
 *    inventing a §23 audit class (ADR-021 D4's vocabulary is closed at seven classes and none
 *    of them is a memory write that failed).
 */
class ConversationRecorderTest {

    private val session = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val clock = { Instant.parse("2026-09-21T00:00:00Z") }

    private fun outcome(
        text: String = "AC on ho gaya",
        language: Language = Language.EN,
        pending: PendingConfirmation? = null,
    ) = CommandTurnOutcome(
        turnId = UUID.fromString("44444444-4444-4444-4444-444444444444"),
        response = TurnResponse(text = text, language = language, mode = ResponseMode.CONFIRM_RESULT),
        result = null,
        pendingConfirmation = pending,
    )

    private fun pending(toolName: String = "set_hvac_power") = PendingConfirmation(
        correlationId = UUID.fromString("55555555-5555-5555-5555-555555555555"),
        toolName = toolName,
        argumentsSummary = "power=on",
        targetValue = com.aurocopilot.domain.Value.StringValue("on"),
    )

    @Test
    fun `one completed turn records the user utterance then the assistant reply`() {
        val store = InMemoryConversationMemoryStore()
        val recorder = ConversationRecorder(store = store, clock = clock)

        recorder.recordTurn(session, "turn on the ac", outcome(text = "AC on ho gaya"))

        val turns = store.turnsForSession(session)
        assertEquals(2, turns.size)
        assertEquals(ConversationSpeaker.USER, turns[0].speaker)
        assertEquals("turn on the ac", turns[0].text)
        assertEquals(ConversationSpeaker.ASSISTANT, turns[1].speaker)
        assertEquals("AC on ho gaya", turns[1].text)
    }

    @Test
    fun `the stored pair carries §12's fields - session, language register and timestamp`() {
        val store = InMemoryConversationMemoryStore()
        val recorder = ConversationRecorder(store = store, clock = clock)

        recorder.recordTurn(session, "thanda karo", outcome(language = Language.ROMAN_UR))

        val turns = store.turnsForSession(session)
        turns.forEach { turn ->
            assertEquals(session, turn.sessionId)
            assertEquals("ROMAN_UR", turn.language)
            assertEquals(clock(), turn.timestamp)
            assertEquals(
                com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
                turn.schemaVersion,
                "the record crosses the :memory → :agent boundary, so ADR-015 applies",
            )
        }
    }

    @Test
    fun `a pending confirmation names its tool, and an ordinary turn invents no summary`() {
        val store = InMemoryConversationMemoryStore()
        val recorder = ConversationRecorder(store = store, clock = clock)

        recorder.recordTurn(session, "turn on the ac", outcome(pending = pending("set_hvac_power")))

        val turns = store.turnsForSession(session)
        assertNull(turns[0].intentSummary, "the user turn carries no derived summary")
        assertEquals("awaiting_confirmation:set_hvac_power", turns[1].intentSummary)

        recorder.recordTurn(session, "set the temperature to 24", outcome())
        val ordinary = store.turnsForSession(session).last()
        assertNull(ordinary.intentSummary, "§12 lists the summary as optional — never fabricated")
    }

    @Test
    fun `a storage failure is disclosed and does not propagate - the turn outcome is untouched`() {
        val recorder = ConversationRecorder(store = FailingConversationStore(), clock = clock)

        // Must not throw: the command has already run and its verification is the success
        // authority, so a memory fault cannot be allowed to rewrite the turn.
        recorder.recordTurn(session, "turn on the ac", outcome())

        val failure = assertNotNull(recorder.lastWriteFailure, "the failure must be disclosed")
        assertEquals(
            ConversationSpeaker.ASSISTANT,
            failure.speaker,
            "lastWriteFailure names the MOST RECENT failure — the assistant append runs second",
        )
        assertEquals("IOException", failure.cause, "the class name only — never a message (§22)")
        assertEquals(session, failure.sessionId)
    }

    @Test
    fun `a healthy run leaves no failure recorded`() {
        val recorder = ConversationRecorder(store = InMemoryConversationMemoryStore(), clock = clock)
        recorder.recordTurn(session, "turn on the ac", outcome())
        assertNull(recorder.lastWriteFailure)
    }

    /** A store whose every append fails — the disk-full / unreadable-payload shape. */
    private class FailingConversationStore : ConversationMemoryStore {
        override fun append(record: ConversationRecord) = throw IOException("injected")
        override fun turnsForSession(sessionId: UUID): List<ConversationRecord> = emptyList()
        override fun recentTurns(limit: Int): List<ConversationRecord> = emptyList()
        override fun deleteByTurn(turnId: UUID): Boolean = false
        override fun deleteBySession(sessionId: UUID): Int = 0
        override fun purgeOlderThan(cutoff: Instant): Int = 0
        override fun countAll(): Int = 0
        override fun clear() = Unit
    }
}
