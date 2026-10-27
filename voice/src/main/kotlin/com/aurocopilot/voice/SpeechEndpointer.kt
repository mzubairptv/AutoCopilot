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
 * **Noise floor (ADR-107).** A fixed energy gate cannot tell road noise from speech: replayed through
 * seeded cabin rumble, the spoken corpus never ended at 10 dB SNR (every capture would have run its
 * 30 s bound). So the first [calibrationChunks] (300 ms — the moment between the tap and the first
 * word) only measure the floor, and from then on a chunk is speech when it is at least
 * [floorFactor] × the floor (the calibration mean, then a moving average of the chunks judged
 * silent — speech never raises it) and at least [minEnergy]. In a quiet cabin the floor is near zero
 * and the gate is [minEnergy], exactly as before.
 *
 * The capture's own 30 s bound still applies on top. One instance per capture: it holds that
 * capture's counters.
 */
class SpeechEndpointer(
    private val minEnergy: Double = EnergyVoiceActivityDetector.DEFAULT_MIN_ENERGY,
    private val minSpeechChunks: Int = DEFAULT_MIN_SPEECH_CHUNKS,
    private val trailingSilenceChunks: Int = DEFAULT_TRAILING_SILENCE_CHUNKS,
    private val noSpeechTimeoutChunks: Int = DEFAULT_NO_SPEECH_TIMEOUT_CHUNKS,
    private val calibrationChunks: Int = DEFAULT_CALIBRATION_CHUNKS,
    private val floorFactor: Double = DEFAULT_FLOOR_FACTOR,
) {
    init {
        require(minSpeechChunks > 0) { "SpeechEndpointer.minSpeechChunks must be positive, was: $minSpeechChunks" }
        require(trailingSilenceChunks > 0) { "SpeechEndpointer.trailingSilenceChunks must be positive, was: $trailingSilenceChunks" }
        require(noSpeechTimeoutChunks > 0) { "SpeechEndpointer.noSpeechTimeoutChunks must be positive, was: $noSpeechTimeoutChunks" }
        require(calibrationChunks >= 0) { "SpeechEndpointer.calibrationChunks must be >= 0, was: $calibrationChunks" }
        require(floorFactor >= 1.0) { "SpeechEndpointer.floorFactor must be >= 1, was: $floorFactor" }
    }

    /** Why a capture ended early, or [CONTINUE]. */
    enum class Decision { CONTINUE, END_OF_SPEECH, NO_SPEECH }

    private var chunks = 0
    private var speechChunks = 0
    private var silenceRun = 0
    private var floor = 0.0
    private var calibrationSum = 0.0

    /** Feeds the next captured chunk; anything but [Decision.CONTINUE] ends the capture. */
    fun accept(chunk: AudioChunk): Decision {
        chunks++
        val energy = EnergyVoiceActivityDetector.energyOf(chunk)
        if (chunks <= calibrationChunks) {
            calibrationSum += energy
            if (chunks == calibrationChunks) floor = calibrationSum / calibrationChunks
            return Decision.CONTINUE
        }
        val gate = maxOf(minEnergy, floorFactor * floor)
        if (energy >= gate) {
            speechChunks++
            silenceRun = 0
        } else {
            silenceRun++
            // Only silence moves the floor, so speech can never raise the gate above itself.
            floor = floor * (1 - FLOOR_ADAPTATION) + energy * FLOOR_ADAPTATION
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

        /** 300 ms after the tap measure the cabin before any chunk can count as speech. */
        const val DEFAULT_CALIBRATION_CHUNKS: Int = 3

        /** Speech is at least this many times the noise floor. */
        const val DEFAULT_FLOOR_FACTOR: Double = 2.0

        /** How fast the floor follows the cabin during silence (per 100 ms chunk). */
        private const val FLOOR_ADAPTATION = 0.1

        /** The pause the session's detector should bridge to agree with this endpointer (800 ms). */
        const val MATCHING_PAUSE_CHUNKS: Int = DEFAULT_TRAILING_SILENCE_CHUNKS - 1
    }
}
