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
) : VoiceActivityDetector {

    override fun splitSpeech(audio: List<AudioChunk>): List<SpeechSegment> {
        val segments = ArrayList<SpeechSegment>()
        var current = ArrayList<AudioChunk>()
        for (chunk in audio) {
            if (isSpeech(chunk)) {
                current.add(chunk)
            } else if (current.isNotEmpty()) {
                segments.add(SpeechSegment(current))
                current = ArrayList()
            }
        }
        if (current.isNotEmpty()) segments.add(SpeechSegment(current))
        return segments
    }

    private fun isSpeech(chunk: AudioChunk): Boolean {
        if (chunk.bytes.isEmpty()) return false
        var sum = 0.0
        for (sample in chunk.samples) {
            sum += abs(sample.toDouble() / Short.MAX_VALUE)
        }
        return sum / chunk.samples.size >= minEnergy
    }

    companion object {
        /** Mean-normalized amplitude gate; a tuning seam (Part 14 OPEN), not a frozen value. */
        const val DEFAULT_MIN_ENERGY: Double = 0.01
    }
}
