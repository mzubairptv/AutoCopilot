package com.aurocopilot.app.voice

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.ui.UiPushToTalkOutcome
import com.aurocopilot.voice.BargeInEvent
import com.aurocopilot.voice.BargeInType
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.SpeechOutput
import com.aurocopilot.voice.Transcription
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-045: the push-to-talk seam's MAPPING half — the pure translation from the `:voice`
 * outcome to the `:ui` primitive shape. The wiring around it (runBlocking, exception boundary)
 * is a few lines by design; the mapping is where a wrong shape would silently drop a driver
 * fact (a "no speech" rendered as an error, or an error swallowed into silence), so every
 * branch is pinned here.
 */
class PushToTalkControllerFactoryTest {

    private fun speaking(replyText: String = "Temperature set to 22"): InteractionResult.Speaking {
        val turnId = UUID.randomUUID()
        return InteractionResult.Speaking(
            transcript = Transcription(
                schemaVersion = 1,
                segmentId = turnId,
                text = "set the temperature to 22",
                confidence = 0.9f,
                language = Language.EN,
            ),
            reply = TurnResponse(text = replyText, language = Language.EN, mode = ResponseMode.CONFIRM_RESULT),
            speech = SpeechOutput(
                schemaVersion = 1,
                turnId = turnId,
                text = replyText,
                targetLanguage = Language.EN,
            ),
            turnId = turnId,
        )
    }

    private fun bargeIn(next: InteractionResult?): InteractionResult.BargeIn {
        val turnId = UUID.randomUUID()
        return InteractionResult.BargeIn(
            interrupted = SpeechOutput(schemaVersion = 1, turnId = turnId, text = "old reply", targetLanguage = Language.EN),
            events = listOf(
                BargeInEvent(schemaVersion = 1, turnId = turnId, type = BargeInType.USER_INTERRUPT, timestamp = Instant.now()),
            ),
            next = next,
        )
    }

    @Test
    fun `a speaking turn maps to its reply and transcript with no error`() {
        val outcome = PushToTalkControllerFactory.mapOutcome(speaking())
        assertEquals("Temperature set to 22", assertNotNull(outcome.reply).text)
        assertEquals("set the temperature to 22", outcome.utteranceText)
        assertEquals(false, outcome.noSpeech)
        assertNull(outcome.errorLabel)
    }

    @Test
    fun `a barge-in whose next turn spoke maps to the NEW turn, never the interrupted one`() {
        val outcome = PushToTalkControllerFactory.mapOutcome(bargeIn(next = speaking(replyText = "new reply")))
        assertEquals("new reply", assertNotNull(outcome.reply).text)
        assertNull(outcome.errorLabel)
    }

    @Test
    fun `a barge-in whose interrupting press found no speech reports noSpeech - not an error`() {
        val outcome = PushToTalkControllerFactory.mapOutcome(bargeIn(next = InteractionResult.NoSpeech))
        assertNull(outcome.reply)
        assertEquals(true, outcome.noSpeech)
        assertNull(outcome.errorLabel, "a normal no-speech outcome must not wear an error label")
    }

    @Test
    fun `NoSpeech maps to noSpeech with no reply and no error`() {
        val outcome = PushToTalkControllerFactory.mapOutcome(InteractionResult.NoSpeech)
        assertNull(outcome.reply)
        assertEquals(true, outcome.noSpeech)
        assertNull(outcome.errorLabel)
    }

    @Test
    fun `the wake-word outcomes are unreachable on this trigger and fail closed with a stated label`() {
        // The seam always sends PUSH_TO_TALK, so these outcomes cannot arise; the mapping must
        // not coerce them into a plausible success (spec §0 posture).
        val outcome = PushToTalkControllerFactory.mapOutcome(InteractionResult.WakeWordDisabled)
        assertNull(outcome.reply)
        assertEquals(UiPushToTalkOutcome.UNREACHABLE_OUTCOME, outcome.errorLabel)
    }

    @Test
    fun `the no-microphone label is the fixed vocabulary, not an exception message`() {
        // VoiceSessionException is caught in the controller; the seam's label is the fixed
        // constant so a message change upstream can never leak into the driver surface.
        assertEquals(
            "no microphone bound (capture unavailable)",
            UiPushToTalkOutcome.NO_MICROPHONE,
        )
        assertTrue(UiPushToTalkOutcome.NO_MICROPHONE.isNotBlank())
    }

    /** ADR-166 (audit A2): the old reply comes back on such a press, and an older result must not come back with it. */
    @Test
    fun `silence over a playing reply is no new turn and carries no result`() {
        val old = com.aurocopilot.agent.conversation.VoiceTurnOutcome(turnId = null, response = speaking().reply, result = com.aurocopilot.tooling.CommandResult.ReadResult(java.util.UUID.randomUUID(), com.aurocopilot.domain.Value.NumberValue(22.0)))
        val new = old.copy()
        with(PushToTalkControllerFactory) {
            val silent = mapOutcome(speaking()).withTurn(before = old, after = old)
            assertEquals(false, silent.newTurn)
            assertNull(silent.result)

            val spoken = mapOutcome(speaking()).withTurn(before = old, after = new)
            assertEquals(true, spoken.newTurn)
            assertEquals(new.result, spoken.result)

            val failed = mapPress(InteractionResult.NoSpeech, lastAsrFailure = "AsrProviderException").withTurn(before = old, after = old)
            assertEquals(true, failed.newTurn, "a failed press replaces what the screen shows")
            assertNull(failed.result)
        }
    }

    @Test
    fun `no transcript after an engine failure is a stated recognition failure, not no-speech (ADR-088)`() {
        val outcome = PushToTalkControllerFactory.mapPress(InteractionResult.NoSpeech, lastAsrFailure = "AsrProviderException")
        assertEquals(UiPushToTalkOutcome.RECOGNITION_FAILED, outcome.errorLabel)
        assertEquals(false, outcome.noSpeech)
        assertNull(outcome.reply)
    }

    @Test
    fun `no transcript with no engine failure stays no-speech`() {
        val outcome = PushToTalkControllerFactory.mapPress(InteractionResult.NoSpeech, lastAsrFailure = null)
        assertTrue(outcome.noSpeech)
        assertNull(outcome.errorLabel)
    }

    @Test
    fun `a reply is never relabelled as a failure`() {
        val outcome = PushToTalkControllerFactory.mapPress(speaking(), lastAsrFailure = "AsrProviderException")
        assertNotNull(outcome.reply)
        assertNull(outcome.errorLabel)
    }
}
