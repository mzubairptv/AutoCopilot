package com.aurocopilot.aaos

import com.aurocopilot.ui.ConversationMode
import com.aurocopilot.ui.HandsFreePhase
import com.aurocopilot.ui.HandsFreeStop
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * ADR-105: what the Copilot surface says about a hands-free conversation — every phase and every
 * stop reason has its own line, a failure keeps the outcome's own line, and the Mic button's
 * spoken name says what a press does in each mode and state.
 */
class HandsFreeLabelTest {

    @Test
    fun `each phase has its own status line`() {
        assertEquals(R.string.shell_voice_listening, handsFreePhaseLabel(HandsFreePhase.LISTENING).id)
        assertEquals(R.string.shell_voice_thinking, handsFreePhaseLabel(HandsFreePhase.THINKING).id)
        assertEquals(R.string.shell_voice_speaking, handsFreePhaseLabel(HandsFreePhase.SPEAKING).id)
    }

    @Test
    fun `each stop reason is stated, and a failure keeps the outcome's own line`() {
        val failure = LabelSpec(R.string.shell_mic_recognition_failed)
        assertEquals(R.string.shell_voice_stopped, handsFreeStopLabel(HandsFreeStop.DRIVER_STOPPED, failure)?.id)
        assertEquals(R.string.shell_voice_stopped_silence, handsFreeStopLabel(HandsFreeStop.SILENCE, failure)?.id)
        assertEquals(R.string.shell_voice_stopped_farewell, handsFreeStopLabel(HandsFreeStop.FAREWELL, failure)?.id)
        assertEquals(R.string.shell_voice_stopped_limit, handsFreeStopLabel(HandsFreeStop.TURN_LIMIT, failure)?.id)
        assertEquals(failure, handsFreeStopLabel(HandsFreeStop.FAILURE, failure))
        assertNull(handsFreeStopLabel(HandsFreeStop.FAILURE, null))
    }

    @Test
    fun `the mic's spoken name says what a press does`() {
        assertEquals(R.string.shell_a11y_mic_conversation, micA11yLabel(ConversationMode.VOICE, conversationRunning = false).id)
        assertEquals(R.string.shell_a11y_mic, micA11yLabel(ConversationMode.TEXT, conversationRunning = false).id)
        assertEquals(R.string.shell_a11y_mic_stop, micA11yLabel(ConversationMode.VOICE, conversationRunning = true).id)
    }

    @Test
    fun `the mode switch names the mode it switches to`() {
        assertEquals(R.string.shell_conversation_mode_use_text, conversationModeSwitchLabel(ConversationMode.VOICE).id)
        assertEquals(R.string.shell_conversation_mode_use_voice, conversationModeSwitchLabel(ConversationMode.TEXT).id)
        assertEquals(R.string.shell_conversation_mode_voice, conversationModeLabel(ConversationMode.VOICE).id)
    }

    @Test
    fun `the in-memory store defaults to voice and reads back what it was given`() {
        val store = InMemoryConversationModeStore()
        assertEquals(ConversationMode.VOICE, store.read())
        store.write(ConversationMode.TEXT)
        assertEquals(ConversationMode.TEXT, store.read())
    }
}
