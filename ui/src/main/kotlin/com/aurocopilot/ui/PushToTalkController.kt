package com.aurocopilot.ui

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language

/**
 * ADR-045: the push-to-talk seam the shell can name.
 *
 * The routing problem this exists to solve: `:aaos-shell` reaches `:app` through
 * `implementation(project(":app"))`, so `:voice` types are not on its compile classpath and
 * naming `VoiceSession` there would widen the entry module's pinned dependency set — the exact
 * change ADR-041 D1/D12 said to bring as an ACR. This seam avoids that change entirely by the
 * ADR-040 D3 pattern: the interface is declared HERE (in `:ui`, whose `api` set is `:agent` and
 * needs nothing new), implemented in `:app` where the `VoiceSession` lives, and the shell wires
 * the interface. Every module dependency set is unchanged, and there is still exactly ONE turn
 * path: the implementation calls the real `VoiceSession.pushToTalk` — capture, ASR, the agent
 * chain, verification and TTS are the rung-25 code path, never a second pipeline.
 *
 * The method is deliberately BLOCKING (like `CommandTurnProcessor.process`): dispatch is the
 * caller's choice and belongs to the composition root side, not to a UI seam. The shell launches
 * it off the main thread exactly as it launches text turns.
 */
fun interface PushToTalkController {

    /**
     * Captures one push-to-talk utterance and runs it through the production turn chain.
     *
     * Fail-closed: a session with no capture provider bound reports a stated [UiPushToTalkOutcome.errorLabel]
     * rather than dispatching an empty turn as if the driver had said nothing (ADR-041 D2).
     */
    fun beginPushToTalk(): UiPushToTalkOutcome

    /**
     * ADR-105: blocks until the reply the last press produced has finished playing (naturally, by
     * failure, or interrupted), so a hands-free conversation never opens the microphone over the
     * car's own voice. Returns at once when nothing is playing. The default is for controllers
     * with no speaker.
     */
    fun awaitReplySpoken() {}

    /**
     * ADR-114 (V6): Stop pressed while the car is speaking — the reply is cut at once, through the
     * same cut a spoken barge-in uses, and nothing new is heard or run. Returns at once when nothing
     * is playing. The default is for controllers with no speaker.
     */
    fun stopReply() {}
}

/**
 * P8 (ADR-057): the §13.2 answer path for a confirmation raised by a SPOKEN turn. The shell
 * submits the ANSWER WORD only; the implementation drives the session's own REAL pending
 * through the one `processConfirmation` authority — the shell never holds (and can never
 * fabricate) the correlation token. Same blocking contract as [beginPushToTalk].
 */
fun interface PushToTalkConfirmationAnswerer {
    fun answer(answer: String, language: Language?): UiAnswerOutcome
}

/** The outcome of a submitted spoken-confirmation answer: the reply and, when a command ran, its result. */
data class UiAnswerOutcome(
    val reply: TurnResponse,
    val commandResultJson: String? = null,
    /** ADR-166: what the executor reported for the answered command, for [UiStateMapper]; null when none ran. */
    val result: com.aurocopilot.tooling.CommandResult? = null,
)

/**
 * The primitive-shaped outcome of one push-to-talk press.
 *
 * [reply] carries the turn's `TurnResponse` (an `:agent` type `:ui` already exposes) so the
 * shell can render a voice turn through its existing conversation surface; [utteranceText] is
 * the ASR transcript as a plain string (the `:voice` `Transcription` type never crosses this
 * seam). [noSpeech] is the NORMAL "VAD found nothing" outcome — not an error. [errorLabel] is a
 * fixed-vocabulary label or an exception CLASS name only, never a message (Phase 0.5 §22: a
 * message could carry stored content).
 */
data class UiPushToTalkOutcome(
    val reply: TurnResponse?,
    val utteranceText: String?,
    val noSpeech: Boolean,
    val errorLabel: String?,
    /**
     * P8 (ADR-057): the §13.2 pending state the turn raised, as the DISPLAY-ONLY prompt facts
     * (tool + argument summary + the register the asking turn replied in) — never the token.
     * The shell holds these beside its text-path pending and renders the SAME Yes/No
     * controls, whose answer still travels the one `processConfirmation` authority. Null
     * when the turn raised no confirmation.
     */
    val pendingToolName: String? = null,
    val pendingArgumentsSummary: String? = null,
    val pendingLanguage: Language? = null,
    /**
     * ADR-075 limit closed: the `Concept › Section` titles the spoken answer was grounded in —
     * plain strings, display-only, rendered as the same "Source: …" line a typed answer gets.
     */
    val sources: List<String> = emptyList(),
    /**
     * ADR-166: what the executor reported for the spoken command, handed to [UiStateMapper] exactly as a typed
     * command's is. Display only. Null when this press ran no command, so an older result never rides along.
     */
    val result: com.aurocopilot.tooling.CommandResult? = null,
    /**
     * False when the press heard nothing while a reply was playing: [reply] is then that same old reply, and what the
     * screen shows about the last command still stands.
     */
    val newTurn: Boolean = true,
) {
    companion object {
        /** The stated failure for a session with no capture provider bound (ADR-041 D2). */
        const val NO_MICROPHONE: String = "no microphone bound (capture unavailable)"

        /**
         * ADR-088: the speech engine failed (no recognizer on the image, no model for the
         * driver's language, an engine error). Distinct from "no speech": the driver may well
         * have spoken, and the car could not hear them.
         */
        const val RECOGNITION_FAILED: String = "speech recognition failed (engine unavailable or errored)"

        /** The stated failure for a turn that asked to speak with the §23 wake gate off. */
        const val UNREACHABLE_OUTCOME: String = "unreachable outcome (wake-word result on a push-to-talk press)"
    }
}
