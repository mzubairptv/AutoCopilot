package com.aurocopilot.voice

/**
 * ADR-105: live end-of-speech detection for a microphone capture: the capture loop asks after
 * every chunk whether the driver has finished.
 *
 * Before this, a mic press recorded its full 30 s bound and only then looked for speech, so every
 * spoken turn cost 30 s and a back-and-forth conversation was impossible. The endpointer ends the
 * capture at the first of:
 *  - **end of speech**: [minSpeechChunks] speech chunks were heard, then [trailingSilenceChunks]
 *    silent ones in a row (the driver stopped talking);
 *  - **no speech**: [noSpeechTimeoutChunks] chunks passed and speech never started (the driver said
 *    nothing; the session reports NoSpeech as before).
 *
 * The capture's own 30 s bound still applies on top. The speech test is
 * [EnergyVoiceActivityDetector.isSpeech], the same one the session's detector runs on the result,
 * and [trailingSilenceChunks] must exceed that detector's pause bridge so a pause the endpointer
 * waited through is one the detector keeps inside the utterance.
 *
 * One instance per capture: it holds that capture's counters.
 */
class SpeechEndpointer(
    private val minEnergy: Double = EnergyVoiceActivityDetector.DEFAULT_MIN_ENERGY,
    private val minSpeechChunks: Int = DEFAULT_MIN_SPEECH_CHUNKS,
    private val trailingSilenceChunks: Int = DEFAULT_TRAILING_SILENCE_CHUNKS,
    private val noSpeechTimeoutChunks: Int = DEFAULT_NO_SPEECH_TIMEOUT_CHUNKS,
) {
    init {
        require(minSpeechChunks > 0) { "SpeechEndpointer.minSpeechChunks must be positive, was: $minSpeechChunks" }
        require(trailingSilenceChunks > 0) { "SpeechEndpointer.trailingSilenceChunks must be positive, was: $trailingSilenceChunks" }
        require(noSpeechTimeoutChunks > 0) { "SpeechEndpointer.noSpeechTimeoutChunks must be positive, was: $noSpeechTimeoutChunks" }
    }

    /** Why a capture ended early, or [CONTINUE]. */
    enum class Decision { CONTINUE, END_OF_SPEECH, NO_SPEECH }

    private var chunks = 0
    private var speechChunks = 0
    private var silenceRun = 0

    /** Feeds the next captured chunk; anything but [Decision.CONTINUE] ends the capture. */
    fun accept(chunk: AudioChunk): Decision {
        chunks++
        if (EnergyVoiceActivityDetector.isSpeech(chunk, minEnergy)) {
            speechChunks++
            silenceRun = 0
        } else {
            silenceRun++
        }
        val speechStarted = speechChunks >= minSpeechChunks
        return when {
            speechStarted && silenceRun >= trailingSilenceChunks -> Decision.END_OF_SPEECH
            // Only on a SILENT chunk: speech that begins right at the window's edge is never cut off.
            !speechStarted && chunks >= noSpeechTimeoutChunks && silenceRun > 0 -> Decision.NO_SPEECH
            else -> Decision.CONTINUE
        }
    }

    companion object {
        /** 200 ms of speech (at 100 ms chunks) before a capture counts as "the driver spoke". */
        const val DEFAULT_MIN_SPEECH_CHUNKS: Int = 2

        /** 900 ms of silence after speech ends the utterance. */
        const val DEFAULT_TRAILING_SILENCE_CHUNKS: Int = 9

        /** 7 s with no speech ends the capture as "nothing said". */
        const val DEFAULT_NO_SPEECH_TIMEOUT_CHUNKS: Int = 70

        /** The pause the session's detector should bridge to agree with this endpointer (800 ms). */
        const val MATCHING_PAUSE_CHUNKS: Int = DEFAULT_TRAILING_SILENCE_CHUNKS - 1
    }
}
