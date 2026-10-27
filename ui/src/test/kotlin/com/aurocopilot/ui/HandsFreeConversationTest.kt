package com.aurocopilot.ui

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR-105: every branch of the hands-free loop's one decision, and the mode's closed parse. */
class HandsFreeConversationTest {

    private val reply = TurnResponse(text = "The cabin is 21 degrees.", language = Language.EN, mode = com.aurocopilot.domain.ResponseMode.CONFIRM_RESULT)

    private fun spoke(utterance: String = "what is the temperature") =
        UiPushToTalkOutcome(reply = reply, utteranceText = utterance, noSpeech = false, errorLabel = null)

    @Test
    fun `an answered turn listens again`() {
        assertNull(HandsFreeConversation.afterTurn(spoke(), turnsTaken = 1, stopRequested = false))
    }

    @Test
    fun `a turn that raised a confirmation listens again for the spoken answer`() {
        val asking = spoke("set the temperature to 24").copy(pendingToolName = "set_hvac_temperature", pendingArgumentsSummary = "24")
        assertNull(HandsFreeConversation.afterTurn(asking, turnsTaken = 1, stopRequested = false))
    }

    @Test
    fun `silence ends the conversation`() {
        val silent = UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = true, errorLabel = null)
        assertEquals(HandsFreeStop.SILENCE, HandsFreeConversation.afterTurn(silent, 2, false))
    }

    @Test
    fun `a failure ends the conversation, and outranks silence`() {
        val failed = UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = true, errorLabel = UiPushToTalkOutcome.RECOGNITION_FAILED)
        assertEquals(HandsFreeStop.FAILURE, HandsFreeConversation.afterTurn(failed, 1, false))
    }

    @Test
    fun `Stop outranks everything`() {
        val failed = UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = false, errorLabel = "IOException")
        assertEquals(HandsFreeStop.DRIVER_STOPPED, HandsFreeConversation.afterTurn(failed, 1, stopRequested = true))
    }

    @Test
    fun `a goodbye in any register ends the conversation after its reply`() {
        listOf("bye", "goodbye", "khuda hafiz", "Allah hafiz").forEach { farewell ->
            assertEquals(HandsFreeStop.FAREWELL, HandsFreeConversation.afterTurn(spoke(farewell), 1, false), farewell)
        }
    }

    @Test
    fun `the turn bound stops a conversation that would otherwise run on`() {
        assertNull(HandsFreeConversation.afterTurn(spoke(), HandsFreeConversation.MAX_TURNS - 1, false))
        assertEquals(HandsFreeStop.TURN_LIMIT, HandsFreeConversation.afterTurn(spoke(), HandsFreeConversation.MAX_TURNS, false))
    }

    @Test
    fun `voice is the default mode and an unknown stored value is not coerced`() {
        assertEquals(ConversationMode.VOICE, ConversationMode.DEFAULT)
        assertEquals(ConversationMode.TEXT, ConversationMode.fromNameOrNull("TEXT"))
        assertNull(ConversationMode.fromNameOrNull("voice"))
        assertNull(ConversationMode.fromNameOrNull(null))
    }
}
