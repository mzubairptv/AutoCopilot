package com.aurocopilot.aaos

import com.aurocopilot.app.engine.KeywordSpotterEngine

/** ADR-150: what the build's wake-word factory produced. A missing model is stated by name, never a silent off. */
/** The failure that has its own sentence in both languages: this device cannot hear the driver at all. */
internal const val WAKE_WORD_VOICE_UNAVAILABLE = "voice-unavailable"

internal sealed interface WakeEngineResult {
    data class Ready(val engine: KeywordSpotterEngine) : WakeEngineResult
    data class Missing(val what: String) : WakeEngineResult
}

/**
 * ADR-150: the one line the wake-word card shows. Pure, so every state is tested; the order is what the driver most
 * needs to know first: off, then what is missing or broken, then the permission, then paused or listening.
 */
internal fun wakeWordStatus(
    enabled: Boolean,
    micGranted: Boolean,
    missing: String?,
    failure: String?,
    busy: Boolean,
    justWoke: Boolean = false,
): LabelSpec = when {
    !enabled -> LabelSpec(R.string.shell_wake_word_off)
    missing != null -> LabelSpec(R.string.shell_wake_word_no_model, listOf(missing))
    failure == WAKE_WORD_VOICE_UNAVAILABLE -> LabelSpec(R.string.shell_wake_word_voice_unavailable)
    failure != null -> LabelSpec(R.string.shell_wake_word_failed, listOf(failure))
    !micGranted -> LabelSpec(R.string.shell_wake_word_needs_mic)
    justWoke -> LabelSpec(R.string.shell_wake_word_heard)
    busy -> LabelSpec(R.string.shell_wake_word_paused)
    else -> LabelSpec(R.string.shell_wake_word_listening)
}
