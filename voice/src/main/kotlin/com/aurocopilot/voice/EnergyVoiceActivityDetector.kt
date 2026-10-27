package com.aurocopilot.voice

import kotlin.math.abs

/**
 * Deterministic energy-gate VAD (roadmap §24 "VAD"; Part 14: noisiness is tuned
 * conservatively — favor asking over guessing). A chunk is speech when its mean absolute
 * sample amplitude (normalized to [0.0, 1.0]) is at least [minEnergy]; contiguous speech
 * chunks form one [SpeechSegment]; silence runs separate utterances.
 *
 * This is the honest deterministic baseline the §24 pipeline needs to be testable on the
 * JVM (roadmap §29 hardware-free MVP). Cabin-noise-robust, model-grade VAD remains a
 * provider choice on the benchmark track (Part 14 OPEN — REQUIRES BENCHMARK), behind the
 * [VoiceActivityDetector] port.
 */
class EnergyVoiceActivityDetector(
    private val minEnergy: Double = DEFAULT_MIN_ENERGY,
    /**
     * ADR-105: silent chunks a pause may last INSIDE one utterance. 0 (the default, every fixture
     * rung) splits at the first silent chunk. A microphone needs more: people pause between words,
     * and the session takes only the FIRST segment, so "set the … temperature to 22" would reach
     * the recognizer as "set the". Gap chunks inside a bridged pause stay in the segment (the
     * recognizer hears the pause); trailing silence never does.
     */
    private val maxPauseChunks: Int = 0,
) : VoiceActivityDetector {

    init {
        require(maxPauseChunks >= 0) { "EnergyVoiceActivityDetector.maxPauseChunks must be >= 0, was: $maxPauseChunks" }
    }

    override fun splitSpeech(audio: List<AudioChunk>): List<SpeechSegment> {
        val segments = ArrayList<SpeechSegment>()
        var current = ArrayList<AudioChunk>()
        val pause = ArrayList<AudioChunk>()
        for (chunk in audio) {
            if (isSpeech(chunk, minEnergy)) {
                if (current.isNotEmpty()) current.addAll(pause)
                pause.clear()
                current.add(chunk)
            } else if (current.isNotEmpty()) {
                pause.add(chunk)
                if (pause.size > maxPauseChunks) {
                    segments.add(SpeechSegment(current))
                    current = ArrayList()
                    pause.clear()
                }
            }
        }
        if (current.isNotEmpty()) segments.add(SpeechSegment(current))
        return segments
    }

    companion object {
        /** Mean-normalized amplitude gate; a tuning seam (Part 14 OPEN), not a frozen value. */
        const val DEFAULT_MIN_ENERGY: Double = 0.01

        /**
         * The one speech test both this detector and [SpeechEndpointer] use, so a capture the
         * endpointer ended "after speech" is one this detector also finds speech in.
         */
        fun isSpeech(chunk: AudioChunk, minEnergy: Double = DEFAULT_MIN_ENERGY): Boolean =
            chunk.bytes.isNotEmpty() && energyOf(chunk) >= minEnergy

        /** Mean normalised absolute amplitude of [chunk], in [0, 1] (0 for an empty chunk). */
        fun energyOf(chunk: AudioChunk): Double {
            if (chunk.bytes.isEmpty()) return 0.0
            var sum = 0.0
            for (sample in chunk.samples) {
                sum += abs(sample.toDouble() / Short.MAX_VALUE)
            }
            return sum / chunk.samples.size
        }
    }
}
