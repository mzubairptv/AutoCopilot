package com.aurocopilot.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * ADR-105: live end-of-speech detection and the detector's pause bridge — the two halves that turn a
 * 30-second fixed recording into a spoken turn that ends when the driver stops talking.
 */
class SpeechEndpointerTest {

    private fun loud(): AudioChunk = pcm(8_000)
    private fun quiet(): AudioChunk = pcm(0)

    private fun pcm(amplitude: Int, samples: Int = 160): AudioChunk {
        val bytes = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val v = if (i % 2 == 0) amplitude else -amplitude
            bytes[i * 2] = (v and 0xFF).toByte()
            bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return AudioChunk(bytes)
    }

    private fun SpeechEndpointer.feed(chunks: List<AudioChunk>): List<SpeechEndpointer.Decision> = chunks.map { accept(it) }

    @Test
    fun `speech followed by the trailing silence ends the utterance`() {
        val endpointer = SpeechEndpointer(minSpeechChunks = 2, trailingSilenceChunks = 3, noSpeechTimeoutChunks = 50, calibrationChunks = 0)
        val decisions = endpointer.feed(List(4) { loud() } + List(3) { quiet() })
        assertEquals(List(6) { SpeechEndpointer.Decision.CONTINUE }, decisions.dropLast(1))
        assertEquals(SpeechEndpointer.Decision.END_OF_SPEECH, decisions.last())
    }

    @Test
    fun `a pause shorter than the trailing silence does not end the utterance`() {
        val endpointer = SpeechEndpointer(minSpeechChunks = 2, trailingSilenceChunks = 3, noSpeechTimeoutChunks = 50, calibrationChunks = 0)
        val decisions = endpointer.feed(List(3) { loud() } + List(2) { quiet() } + List(3) { loud() } + List(2) { quiet() })
        assertEquals(List(10) { SpeechEndpointer.Decision.CONTINUE }, decisions)
    }

    @Test
    fun `nothing said within the window ends the capture as no speech`() {
        val endpointer = SpeechEndpointer(minSpeechChunks = 2, trailingSilenceChunks = 3, noSpeechTimeoutChunks = 5, calibrationChunks = 0)
        val decisions = endpointer.feed(List(5) { quiet() })
        assertEquals(SpeechEndpointer.Decision.NO_SPEECH, decisions.last())
        assertEquals(List(4) { SpeechEndpointer.Decision.CONTINUE }, decisions.dropLast(1))
    }

    @Test
    fun `a single click is not speech, so silence after it is still the no-speech window`() {
        val endpointer = SpeechEndpointer(minSpeechChunks = 2, trailingSilenceChunks = 3, noSpeechTimeoutChunks = 6, calibrationChunks = 0)
        val decisions = endpointer.feed(listOf(loud()) + List(5) { quiet() })
        assertEquals(SpeechEndpointer.Decision.NO_SPEECH, decisions.last())
    }

    @Test
    fun `speech that started before the timeout is never cut off by it`() {
        val endpointer = SpeechEndpointer(minSpeechChunks = 2, trailingSilenceChunks = 3, noSpeechTimeoutChunks = 4, calibrationChunks = 0)
        val decisions = endpointer.feed(List(3) { quiet() } + List(6) { loud() })
        assertEquals(List(9) { SpeechEndpointer.Decision.CONTINUE }, decisions)
    }

    @Test
    fun `ADR-107 steady cabin noise above the fixed gate is the floor, not speech`() {
        // Noise at 0.018 mean amplitude is above the fixed 0.01 gate: without the floor every chunk
        // would be "speech" and the capture would never end. With it, the floor is learned in the
        // first 300 ms and only the louder speech counts.
        val noise = { pcm(600) }
        val endpointer = SpeechEndpointer(minSpeechChunks = 2, trailingSilenceChunks = 3, noSpeechTimeoutChunks = 50)
        val decisions = endpointer.feed(List(5) { noise() } + List(4) { loud() } + List(3) { noise() })
        assertEquals(SpeechEndpointer.Decision.END_OF_SPEECH, decisions.last())
        assertEquals(List(11) { SpeechEndpointer.Decision.CONTINUE }, decisions.dropLast(1))
    }

    @Test
    fun `ADR-107 noise alone is never speech, so it ends as no speech`() {
        val endpointer = SpeechEndpointer(noSpeechTimeoutChunks = 20)
        val decisions = endpointer.feed(List(20) { pcm(600) })
        assertEquals(SpeechEndpointer.Decision.NO_SPEECH, decisions.last())
    }

    @Test
    fun `the defaults agree with the detector's matching pause bridge`() {
        assertEquals(SpeechEndpointer.DEFAULT_TRAILING_SILENCE_CHUNKS - 1, SpeechEndpointer.MATCHING_PAUSE_CHUNKS)
        assertFailsWith<IllegalArgumentException> { SpeechEndpointer(trailingSilenceChunks = 0) }
    }

    @Test
    fun `the default detector still splits at the first silent chunk`() {
        val segments = EnergyVoiceActivityDetector().splitSpeech(List(2) { loud() } + quiet() + List(2) { loud() })
        assertEquals(listOf(2, 2), segments.map { it.chunks.size })
    }

    @Test
    fun `a bridged pause keeps one utterance, pause included, trailing silence excluded`() {
        val vad = EnergyVoiceActivityDetector(maxPauseChunks = 2)
        val segments = vad.splitSpeech(listOf(quiet()) + List(2) { loud() } + List(2) { quiet() } + List(2) { loud() } + List(3) { quiet() })
        assertEquals(listOf(6), segments.map { it.chunks.size })
    }

    @Test
    fun `a pause longer than the bridge still separates utterances`() {
        val vad = EnergyVoiceActivityDetector(maxPauseChunks = 2)
        val segments = vad.splitSpeech(List(2) { loud() } + List(3) { quiet() } + List(2) { loud() })
        assertEquals(listOf(2, 2), segments.map { it.chunks.size })
    }
}
