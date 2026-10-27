package com.aurocopilot.aaos

import android.content.Context
import androidx.core.content.edit
import com.aurocopilot.ui.ConversationMode
import com.aurocopilot.ui.HandsFreePhase
import com.aurocopilot.ui.HandsFreeStop

/**
 * ADR-105: where the driver's Voice / Text choice is kept. A preference, not a consent scope, so it
 * is read at bind like the chrome language; an unknown stored value reads as the default (VOICE).
 */
internal interface ConversationModeStore {
    fun read(): ConversationMode
    fun write(mode: ConversationMode)
}

internal class SharedPreferencesConversationModeStore(context: Context) : ConversationModeStore {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun read(): ConversationMode =
        ConversationMode.fromNameOrNull(preferences.getString(KEY_MODE, null)) ?: ConversationMode.DEFAULT

    override fun write(mode: ConversationMode) {
        preferences.edit { putString(KEY_MODE, mode.name) }
    }

    private companion object {
        const val PREFERENCES_NAME = "aurocopilot.voice"
        const val KEY_MODE = "conversation_mode"
    }
}

/** For tests and hosts with no preference area; defaults exactly as the production store does. */
internal class InMemoryConversationModeStore(
    private var mode: ConversationMode = ConversationMode.DEFAULT,
) : ConversationModeStore {
    override fun read(): ConversationMode = mode
    override fun write(mode: ConversationMode) {
        this.mode = mode
    }
}

/** ADR-105: the status line while a hands-free conversation runs. */
internal fun handsFreePhaseLabel(phase: HandsFreePhase): LabelSpec = when (phase) {
    HandsFreePhase.LISTENING -> LabelSpec(R.string.shell_voice_listening)
    HandsFreePhase.THINKING -> LabelSpec(R.string.shell_voice_thinking)
    HandsFreePhase.SPEAKING -> LabelSpec(R.string.shell_voice_speaking)
}

/**
 * ADR-105: the line a finished conversation leaves. A FAILURE keeps the outcome's own line (the
 * recognizer failed, the microphone is missing…), so the driver sees what went wrong rather than a
 * generic "stopped".
 */
internal fun handsFreeStopLabel(stop: HandsFreeStop, failureLine: LabelSpec?): LabelSpec? = when (stop) {
    HandsFreeStop.DRIVER_STOPPED -> LabelSpec(R.string.shell_voice_stopped)
    HandsFreeStop.SILENCE -> LabelSpec(R.string.shell_voice_stopped_silence)
    HandsFreeStop.FAREWELL -> LabelSpec(R.string.shell_voice_stopped_farewell)
    HandsFreeStop.TURN_LIMIT -> LabelSpec(R.string.shell_voice_stopped_limit)
    HandsFreeStop.FAILURE -> failureLine
}

/** ADR-105: the Mic button's spoken name: what a press does in this mode and state. */
internal fun micA11yLabel(mode: ConversationMode, conversationRunning: Boolean): LabelSpec = when {
    conversationRunning -> LabelSpec(R.string.shell_a11y_mic_stop)
    mode == ConversationMode.VOICE -> LabelSpec(R.string.shell_a11y_mic_conversation)
    else -> LabelSpec(R.string.shell_a11y_mic)
}

/** ADR-105: the System card's description of the current mode. */
internal fun conversationModeLabel(mode: ConversationMode): LabelSpec = when (mode) {
    ConversationMode.VOICE -> LabelSpec(R.string.shell_conversation_mode_voice)
    ConversationMode.TEXT -> LabelSpec(R.string.shell_conversation_mode_text)
}

/** ADR-105: the System card's switch names the mode it switches TO. */
internal fun conversationModeSwitchLabel(mode: ConversationMode): LabelSpec = when (mode) {
    ConversationMode.VOICE -> LabelSpec(R.string.shell_conversation_mode_use_text)
    ConversationMode.TEXT -> LabelSpec(R.string.shell_conversation_mode_use_voice)
}
