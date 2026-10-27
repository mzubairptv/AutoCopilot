package com.aurocopilot.ui

import com.aurocopilot.agent.chat.SmallTalk
import com.aurocopilot.agent.chat.SmallTalkKind

/**
 * ADR-105: how the Copilot surface takes speech.
 *
 * [VOICE] (the default) makes one tap of the mic start a hands-free conversation: the car listens,
 * answers, speaks the answer, and listens again until the driver stops talking, says goodbye or
 * taps Stop. [TEXT] makes the mic a single push-to-talk press, as before. Typing works in both,
 * so text stays available beside voice. Neither mode opens the microphone without a tap.
 */
enum class ConversationMode {
    VOICE,
    TEXT,
    ;

    companion object {
        val DEFAULT: ConversationMode = VOICE

        /** Closed parse: an unknown stored value is null, and the caller falls back to [DEFAULT]. */
        fun fromNameOrNull(name: String?): ConversationMode? = entries.firstOrNull { it.name == name }
    }
}

/** ADR-105: where a hands-free conversation is, for the surface's status line. */
enum class HandsFreePhase { LISTENING, THINKING, SPEAKING }

/** ADR-105: why a hands-free conversation ended. Each is stated on the surface, none is silent. */
enum class HandsFreeStop {
    /** The driver tapped Stop. */
    DRIVER_STOPPED,

    /** The driver did not speak within the listening window. */
    SILENCE,

    /** A capture or recognition failure: the outcome's own label says which. */
    FAILURE,

    /** The driver said goodbye ("bye", "khuda hafiz", …). */
    FAREWELL,

    /** [HandsFreeConversation.MAX_TURNS] turns in one conversation: a bound, so no loop runs unattended. */
    TURN_LIMIT,
}

/**
 * ADR-105: the hands-free loop's one decision, pure so every branch is a JVM test. After each
 * spoken turn: null = listen again, otherwise the reason to stop.
 *
 * A turn that raised a confirmation CONTINUES: the next utterance is the spoken answer, which the
 * voice session routes through the same §13.2 authority as the Yes/No buttons.
 */
object HandsFreeConversation {

    /** The most turns one tap can run. */
    const val MAX_TURNS: Int = 12

    fun afterTurn(outcome: UiPushToTalkOutcome, turnsTaken: Int, stopRequested: Boolean): HandsFreeStop? = when {
        stopRequested -> HandsFreeStop.DRIVER_STOPPED
        outcome.errorLabel != null -> HandsFreeStop.FAILURE
        outcome.noSpeech || outcome.reply == null -> HandsFreeStop.SILENCE
        outcome.utteranceText?.let { SmallTalk.classify(it) } == SmallTalkKind.FAREWELL -> HandsFreeStop.FAREWELL
        turnsTaken >= MAX_TURNS -> HandsFreeStop.TURN_LIMIT
        else -> null
    }
}
