package com.aurocopilot.app.voice

import com.aurocopilot.ui.PushToTalkController
import com.aurocopilot.ui.UiPushToTalkOutcome
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.VoiceSession
import com.aurocopilot.voice.VoiceSessionException

/**
 * ADR-045: the `:app`-side implementation of the `:ui` push-to-talk seam.
 *
 * The class is deliberately thin and the MAPPING is the tested half: [mapOutcome] is a pure
 * function over `InteractionResult`, so the outcome translation is provable on a plain JVM
 * while the wiring around it (blocking call, exception boundary) stays a few lines. The turn
 * itself is `VoiceSession.pushToTalk` UNCHANGED — capture through the rung-25 port, then the
 * identical `interaction` path (state machine, §13.2, verification, wording). This factory
 * adds no behaviour to the turn; it only carries the result across the `:ui` seam, whose
 * primitive shape exists so `:aaos-shell` never needs a `:voice` type (no dependency-set
 * widening, no ACR — see [PushToTalkController]'s KDoc).
 */
object PushToTalkControllerFactory {

    /**
     * The controller for [session]. The call is BLOCKING (the seam's contract): the capture is
     * blocking and `pushToTalk` suspends around it, so the bridge is `runBlocking` — the caller
     * chose the thread, exactly as `CommandTurnProcessor`'s streaming leg documents (ADR-042 D4).
     * A failure is a STATED outcome, never a throw across the seam: the shell renders
     * [UiPushToTalkOutcome.errorLabel] and the driver sees what happened.
     */
    fun controller(session: VoiceSession): PushToTalkController = object : PushToTalkController {
        override fun beginPushToTalk(): UiPushToTalkOutcome = press(session)

        // ADR-105: the hands-free loop waits here before it reopens the microphone. A session that
        // has spoken nothing yet has nothing to wait for (awaitSpeechEnd states that as an error).
        override fun awaitReplySpoken() {
            try {
                kotlinx.coroutines.runBlocking { session.awaitSpeechEnd() }
            } catch (_: IllegalStateException) {
                // nothing has been spoken in this session
            }
        }

        // ADR-114 (V6): Stop during SPEAKING cuts the reply through the barge-in cut.
        override fun stopReply() {
            // A Stop press never throws across the seam (like press()): the loop's own Stop flag
            // still ends the conversation even if the cut could not run.
            try {
                kotlinx.coroutines.runBlocking { session.stopSpeaking() }
            } catch (_: RuntimeException) {
                // nothing playing, or the reply ended in the same instant
            }
        }
    }

    private fun press(session: VoiceSession): UiPushToTalkOutcome =
        try {
            val before = session.lastTurnOutcome
            kotlinx.coroutines.runBlocking { session.pushToTalk() }.let { result ->
                // P8 (ADR-057): the session's §13.2 pending state rides the outcome so the
                // shell can render the answerable Yes/No controls for a SPOKEN command —
                // display-only facts; the token itself never crosses the `:ui` seam.
                val pending = session.lastPendingConfirmation
                val pendingLanguage = session.lastPendingLanguage
                val outcome = mapPress(result, session.lastAsrFailure)
                outcome.copy(
                    pendingToolName = pending?.toolName,
                    pendingArgumentsSummary = pending?.argumentsSummary,
                    pendingLanguage = pendingLanguage,
                    // Only a press that produced a reply this time carries the session's citations.
                    sources = if (outcome.reply != null) session.lastKnowledgeSources else emptyList(),
                ).withTurn(before, session.lastTurnOutcome)
            }
        } catch (e: VoiceSessionException) {
            // No capture provider bound — the fail-closed ADR-041 D2 posture, surfaced as the
            // seam's fixed-vocabulary label rather than an exception crossing into the shell.
            UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = false, errorLabel = UiPushToTalkOutcome.NO_MICROPHONE)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt() // restore the flag: the caller owns the outcome
            UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = false, errorLabel = e.javaClass.simpleName)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Rethrown before the generic handler (ADR-042 D4's own precedent): a cancelled
            // press belongs to its canceller, and swallowing it would state a fake outcome.
            throw e
        } catch (e: Exception) {
            // Exception CLASS name only — a message could carry stored content (Phase 0.5 §22).
            UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = false, errorLabel = e.javaClass.simpleName)
        }

    /**
     * ADR-166: only a press that ran a turn of its own carries a command's result. Silence over a playing reply hands the
     * old reply back, and that reply's result may be older than the one on screen.
     */
    internal fun UiPushToTalkOutcome.withTurn(before: com.aurocopilot.agent.conversation.VoiceTurnOutcome?, after: com.aurocopilot.agent.conversation.VoiceTurnOutcome?): UiPushToTalkOutcome {
        val ran = reply != null && after !== before
        return copy(result = if (ran) after?.result else null, newTurn = reply == null || ran)
    }

    /**
     * P8 (ADR-057): the session-backed §13.2 answer path. The WORD goes through the session's
     * own pending via `VoiceSession.answerPendingConfirmation` — the real correlation token
     * and target value never leave the layer the registry put them in.
     */
    fun confirmationAnswerer(session: VoiceSession): com.aurocopilot.ui.PushToTalkConfirmationAnswerer =
        com.aurocopilot.ui.PushToTalkConfirmationAnswerer { answer, language ->
            kotlinx.coroutines.runBlocking { session.answerPendingConfirmation(answer, language) }.let { outcome ->
                com.aurocopilot.ui.UiAnswerOutcome(reply = outcome.response, result = outcome.result)
            }
        }

    /**
     * ADR-088: one press's outcome. "No transcript" is two different facts — the driver said
     * nothing, or the speech engine could not hear them ([lastAsrFailure], cleared by the session
     * at the start of every interaction). The second is a stated recognition failure, never
     * "no speech detected".
     */
    internal fun mapPress(result: InteractionResult, lastAsrFailure: String?): UiPushToTalkOutcome =
        mapOutcome(result).let {
            if (it.noSpeech && lastAsrFailure != null) {
                it.copy(noSpeech = false, errorLabel = UiPushToTalkOutcome.RECOGNITION_FAILED)
            } else {
                it
            }
        }

    /** Pure mapping from the `:voice` outcome to the `:ui` seam's primitive shape. */
    internal fun mapOutcome(result: InteractionResult): UiPushToTalkOutcome = when (result) {
        is InteractionResult.Speaking -> UiPushToTalkOutcome(
            reply = result.reply,
            utteranceText = result.transcript.text,
            noSpeech = false,
            errorLabel = null,
        )
        is InteractionResult.BargeIn -> when (val next = result.next) {
            // A barge-in press during SPEAKING: the driver interrupted the old reply and this
            // press's own turn already ran — its outcome IS the press's outcome.
            is InteractionResult.Speaking -> UiPushToTalkOutcome(
                reply = next.reply,
                utteranceText = next.transcript.text,
                noSpeech = false,
                errorLabel = null,
            )
            else -> UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = true, errorLabel = null)
        }
        InteractionResult.NoSpeech -> UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = true, errorLabel = null)
        // Unreachable with the PUSH_TO_TALK trigger this seam always sends: the wake-word
        // outcomes exist for the WAKE_WORD trigger. Fail-closed honesty over a silent default
        // (spec §0: closed enums reject unknowns, they never coerce them).
        InteractionResult.WakeWordDisabled -> UiPushToTalkOutcome(
            reply = null,
            utteranceText = null,
            noSpeech = false,
            errorLabel = UiPushToTalkOutcome.UNREACHABLE_OUTCOME,
        )
    }
}
