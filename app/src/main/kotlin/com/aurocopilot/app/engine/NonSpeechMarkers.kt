package com.aurocopilot.app.engine

/** Bracketed upper-case tags only: "[BLANK_AUDIO]", "[ MUSIC ]". Lower-case text in brackets is kept. */
private val NON_SPEECH_MARKER = Regex("""\[\s*[A-Z][A-Z_ ]*\s*]""")

/**
 * The transcript without whisper's non-speech markers, shared by both whisper bindings. whisper writes what it heard that was NOT
 * speech as bracketed upper-case tags ("[BLANK_AUDIO]", "[MUSIC]", "[NOISE]"). Passed on, a noise-only capture would become a turn
 * whose "utterance" is the tag. Only that closed shape is removed: ordinary words, brackets around lower-case text and numbers
 * are kept, and a transcript that was nothing but markers comes back blank, which each binding reports as a stated failure.
 */
internal fun withoutNonSpeechMarkers(text: String): String =
    text.replace(NON_SPEECH_MARKER, " ").replace(Regex("\\s+"), " ").trim()
