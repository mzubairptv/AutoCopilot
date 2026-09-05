package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.domain.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * ADR-020 D1 seam tests: the L3 turn API carries an additive optional language channel
 * (startTurn + ConversationTurn.detectedLanguage + summary utteranceLanguage); null is the
 * text-input path and is never coerced.
 */
class LanguageSeamTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun manager(): ConversationManager =
        ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })

    @Test
    fun `startTurn with language records detectedLanguage on the turn`() {
        val manager = manager()
        val session = manager.createSession()

        val turn = manager.startTurn(session.sessionId, "AC 22 pe kar do", Language.ROMAN_UR)

        assertEquals(Language.ROMAN_UR, turn.detectedLanguage)
        assertEquals(Language.ROMAN_UR, manager.summaryFor(turn.turnId)?.utteranceLanguage)
    }

    @Test
    fun `summaries carry each turn's own register in turn order`() {
        val manager = manager()
        val session = manager.createSession()
        manager.startTurn(session.sessionId, "set the temperature to 22", Language.EN)
        manager.startTurn(session.sessionId, "AC chala do", Language.ROMAN_UR)
        manager.startTurn(session.sessionId, "درجہ حرارت کم کرو", Language.UR_SCRIPT)

        val languages = manager.summaries(session.sessionId).map { it.utteranceLanguage }

        assertEquals(listOf(Language.EN, Language.ROMAN_UR, Language.UR_SCRIPT), languages)
    }

    @Test
    fun `null language (text input) is recorded as null - never coerced`() {
        val manager = manager()
        val session = manager.createSession()

        val turn = manager.startTurn(session.sessionId, "what is the hvac state")

        assertNull(turn.detectedLanguage)
        assertNull(manager.summaryFor(turn.turnId)?.utteranceLanguage)
        // The default-parameter call site still compiles unchanged (additive, ADR-020 D1).
        val turnAgain = manager.startTurn(session.sessionId, "set fan speed to two")
        assertNull(turnAgain.detectedLanguage)
    }
}
