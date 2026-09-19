package com.aurocopilot.aaos

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.ui.UiPushToTalkOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * ADR-045: the push-to-talk STATUS label the driver reads — outside Compose for the same
 * reason [verificationBadgeLabel] is. What it pins:
 *
 *  - an error is STATED ("MIC — …"), never swallowed;
 *  - "no speech detected" is a NORMAL outcome with its own stated line, not an error;
 *  - a voiced reply renders NO status line — the reply itself is the visible outcome, so a
 *    stale failure can never outlive the success that followed it.
 */
class PushToTalkStatusLabelTest {

    private fun reply(): TurnResponse =
        TurnResponse(text = "Temperature set to 22", language = Language.EN, mode = ResponseMode.CONFIRM_RESULT)

    @Test
    fun `no press yet renders no status line`() {
        assertNull(pushToTalkStatusLabel(null))
    }

    @Test
    fun `an error is stated with the MIC prefix`() {
        val outcome = UiPushToTalkOutcome(
            reply = null,
            utteranceText = null,
            noSpeech = false,
            errorLabel = UiPushToTalkOutcome.NO_MICROPHONE,
        )
        assertEquals("MIC — no microphone bound (capture unavailable)", pushToTalkStatusLabel(outcome))
    }

    @Test
    fun `no speech is a stated normal outcome, not an error`() {
        val outcome = UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = true, errorLabel = null)
        assertEquals("MIC — no speech detected", pushToTalkStatusLabel(outcome))
    }

    @Test
    fun `a voiced reply renders no status line - the reply is the visible outcome`() {
        val outcome = UiPushToTalkOutcome(reply = reply(), utteranceText = "set the temperature to 22", noSpeech = false, errorLabel = null)
        assertNull(pushToTalkStatusLabel(outcome))
    }
}
