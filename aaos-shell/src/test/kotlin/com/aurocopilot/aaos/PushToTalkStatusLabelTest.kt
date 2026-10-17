package com.aurocopilot.aaos

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.ui.UiPushToTalkOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * ADR-045, P2 (ADR-049): the push-to-talk STATUS label the driver reads — outside Compose for the
 * same reason [verificationBadgeLabel] is. What it pins:
 *
 *  - an error is STATED, never swallowed;
 *  - "no speech detected" is a NORMAL outcome with its own stated line, not an error;
 *  - a voiced reply renders NO status line — the reply itself is the visible outcome, so a
 *    stale failure can never outlive the success that followed it.
 *
 * P2 migrated the assertions from prose to `(id, args)`. The distinction the third rule draws is
 * now structural: "no status line" is `null`, and it cannot be confused with "a status line whose
 * text happens to be empty" the way a string comparison could.
 */
class PushToTalkStatusLabelTest {

    private fun reply(): TurnResponse =
        TurnResponse(text = "Temperature set to 22", language = Language.EN, mode = ResponseMode.CONFIRM_RESULT)

    @Test
    fun `no press yet renders no status line`() {
        assertNull(pushToTalkStatusLabel(null))
    }

    @Test
    fun `an error is stated through the MIC error resource with the label as its argument`() {
        val outcome = UiPushToTalkOutcome(
            reply = null,
            utteranceText = null,
            noSpeech = false,
            errorLabel = UiPushToTalkOutcome.NO_MICROPHONE,
        )
        assertEquals(
            LabelSpec(R.string.shell_mic_error, listOf(UiPushToTalkOutcome.NO_MICROPHONE)),
            pushToTalkStatusLabel(outcome),
        )
    }

    @Test
    fun `no speech is a stated normal outcome, not an error`() {
        val outcome = UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = true, errorLabel = null)
        val spec = pushToTalkStatusLabel(outcome)
        assertEquals(LabelSpec(R.string.shell_mic_no_speech), spec)
        // The distinction that matters: "the driver said nothing" and "the microphone was
        // unavailable" are different facts and must not resolve from the same resource.
        assertEquals(
            false,
            spec?.id == R.string.shell_mic_error,
            "no-speech is not an error and must not borrow the error resource",
        )
    }

    @Test
    fun `a voiced reply renders no status line - the reply is the visible outcome`() {
        val outcome = UiPushToTalkOutcome(
            reply = reply(),
            utteranceText = "set the temperature to 22",
            noSpeech = false,
            errorLabel = null,
        )
        assertNull(pushToTalkStatusLabel(outcome))
    }

    @Test
    fun `a recognizer failure has its own localised line, distinct from no-speech and from the raw error`() {
        val outcome = UiPushToTalkOutcome(
            reply = null,
            utteranceText = null,
            noSpeech = false,
            errorLabel = UiPushToTalkOutcome.RECOGNITION_FAILED,
        )
        assertEquals(LabelSpec(R.string.shell_mic_recognition_failed), pushToTalkStatusLabel(outcome))
    }
}
