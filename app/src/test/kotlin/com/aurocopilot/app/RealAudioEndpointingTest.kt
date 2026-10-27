package com.aurocopilot.app

import com.aurocopilot.app.eval.AudioClips
import com.aurocopilot.voice.EnergyVoiceActivityDetector
import com.aurocopilot.voice.SpeechEndpointer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ADR-107: the spoken corpus (English, Urdu, Urdu-English mix; `eval/audio/`) through the two live
 * speech stages a microphone turn runs before recognition — the endpointer that ends the capture and
 * the pause-bridging detector that cuts the utterance — exactly as AuroCopilotGraph binds them for a
 * real microphone. Deterministic (no recognizer, no model), so it runs in every `gradlew test`.
 */
class RealAudioEndpointingTest {

    private val repoRoot: Path = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }

    private val clips = AudioClips.load(repoRoot.resolve("eval/audio")).second
    private val vad = EnergyVoiceActivityDetector(maxPauseChunks = SpeechEndpointer.MATCHING_PAUSE_CHUNKS)

    private data class Run(val decision: SpeechEndpointer.Decision, val endChunk: Int, val captured: Int, val segments: Int, val keptChunks: Int)

    private fun run(clip: AudioClips.Clip, snrDb: Double?): Run {
        val chunks = AudioClips.captured(clip, snrDb = snrDb)
        val endpointer = SpeechEndpointer()
        var decision = SpeechEndpointer.Decision.CONTINUE
        var i = 0
        while (i < chunks.size && decision == SpeechEndpointer.Decision.CONTINUE) decision = endpointer.accept(chunks[i++])
        val captured = chunks.take(i)
        val segments = vad.splitSpeech(captured)
        return Run(decision, i, captured.size, segments.size, segments.firstOrNull()?.chunks?.size ?: 0)
    }

    @Test
    fun `every clean clip ends at its own speech end and reaches recognition whole`() {
        assertEquals(19, clips.size, "the committed corpus")
        val report = StringBuilder()
        clips.forEach { clip ->
            val r = run(clip, snrDb = null)
            // The voice's own trailing silence is not speech: the end is the last voiced chunk.
            val clean = AudioClips.captured(clip)
            val speechEnd = clean.indices.last { EnergyVoiceActivityDetector.isSpeech(clean[it]) } + 1
            report.append("ENDPOINT|clean|${clip.entry.id}|${r.decision}|end=${r.endChunk}|speechEnd=$speechEnd|segments=${r.segments}\n")
            assertEquals(SpeechEndpointer.Decision.END_OF_SPEECH, r.decision, "${clip.entry.id}: the capture must end on the driver's silence")
            // Within 1.5 s of the speech's real end: never before it, never waiting out the bound.
            assertTrue(r.endChunk in speechEnd + SpeechEndpointer.DEFAULT_TRAILING_SILENCE_CHUNKS..speechEnd + 15, "${clip.entry.id}: ended at chunk ${r.endChunk}, speech ended at $speechEnd")
            assertEquals(1, r.segments, "${clip.entry.id}: one utterance, its pauses kept inside it")
        }
        println(report)
    }

    @Test
    fun `in road noise down to 10 dB SNR every capture still ends after the speech, never inside it`() {
        // Before the noise floor (ADR-107) this was 17/19 at 20 dB and 0/19 at 10 dB: the capture ran
        // its 30 s bound. Ending inside the speech would cut the driver's words off; it must not.
        for (snr in listOf(20.0, 10.0)) {
            val lines = clips.map { clip ->
                val clean = AudioClips.captured(clip)
                val speechEnd = clean.indices.last { EnergyVoiceActivityDetector.isSpeech(clean[it]) } + 1
                val r = run(clip, snr)
                assertEquals(SpeechEndpointer.Decision.END_OF_SPEECH, r.decision, "${clip.entry.id} at $snr dB: the capture must end")
                assertTrue(r.endChunk >= speechEnd, "${clip.entry.id} at $snr dB: ended at ${r.endChunk}, inside speech ending at $speechEnd")
                "${clip.entry.id}:+${r.endChunk - speechEnd}"
            }
            println("ENDPOINT|snr=$snr|chunks-after-speech " + lines.joinToString(" "))
        }
    }
}
