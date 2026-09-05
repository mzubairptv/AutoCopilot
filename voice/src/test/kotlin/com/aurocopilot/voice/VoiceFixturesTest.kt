package com.aurocopilot.voice

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Deterministic fixture tests: VAD segmentation, streaming-ASR partial/final, scoped TTS cancel. */
class VoiceFixturesTest {

    // ------------------------------------------------------------- fixture PCM

    /**
     * Fixture transport: each 16-bit sample carries one character in its HIGH byte (low
     * byte zero), so ASCII text reads as speech-level amplitude through the energy VAD.
     */
    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    private fun silenceChunk(samples: Int = 32): AudioChunk = AudioChunk(ByteArray(samples * 2))

    private fun AudioChunk.decodeText(): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < bytes.size) {
            val hi = bytes[i + 1].toInt() and 0xFF
            if (hi == 0) break
            sb.append(hi.toChar())
            i += 2
        }
        return sb.toString()
    }

    // --------------------------------------------------------------------- VAD

    @Test
    fun `energy vad groups contiguous speech and drops silence`() {
        val vad = EnergyVoiceActivityDetector()
        val audio = listOf(
            silenceChunk(),
            textChunk("set the temperature"),
            textChunk("to 22"),
            silenceChunk(),
            textChunk("AC chala do"),
        )

        val segments = vad.splitSpeech(audio)

        assertEquals(2, segments.size)
        val first = segments[0].chunks.map { it.decodeText() }.joinToString("")
        val second = segments[1].chunks.map { it.decodeText() }.joinToString("")
        assertEquals("set the temperatureto 22", first)
        assertEquals("AC chala do", second)
    }

    @Test
    fun `energy vad reports no speech for all-silence audio`() {
        val vad = EnergyVoiceActivityDetector()

        assertTrue(vad.splitSpeech(listOf(silenceChunk(), silenceChunk())).isEmpty())
    }

    // --------------------------------------------------------------------- ASR

    @Test
    fun `streaming asr emits partials then a final with per-text confidence`() = runBlocking {
        val asr = FakeStreamingAsrProvider(
            confidenceOverrides = mapOf("set the temperature to 22" to 0.77f),
        )
        val handle = asr.startSession()
        asr.pushAudio(handle, textChunk("set the tem"))
        asr.pushAudio(handle, textChunk("perature to 22"))
        asr.endSession(handle)

        val events = asr.transcriptions(handle).toList()

        assertEquals(3, events.size) // two partials + final
        assertEquals("set the tem", events[0].text)
        assertEquals("set the temperature to 22", events[2].text)
        assertEquals(0.77f, events[2].confidence)
        assertTrue(events.all { it.schemaVersion == CURRENT_SCHEMA_VERSION })
    }

    @Test
    fun `streaming asr rejects pushes after endSession`() {
        val asr = FakeStreamingAsrProvider()
        val handle = asr.startSession()
        asr.pushAudio(handle, textChunk("hi"))
        asr.endSession(handle)

        assertFailsWith<IllegalStateException> { asr.pushAudio(handle, textChunk("late")) }
    }

    // --------------------------------------------------------------------- TTS

    @Test
    fun `tts synthesizes one chunk per word and can be scoped-cancelled by turn`() = runBlocking {
        val tts = FakeTtsProvider()
        val speech = SpeechOutput(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = UUID.randomUUID(),
            text = "Understood: request received",
            targetLanguage = Language.EN,
        )

        val chunks = tts.synthesize(speech).toList()

        assertEquals(3, chunks.size)
        assertEquals(
            "Understood:requestreceived",
            chunks.map { String(it.bytes, Charsets.UTF_8) }.joinToString(""),
        )
        assertEquals(1, tts.synthesizeCount)
    }

    @Test
    fun `cancel is scoped to the turn - it cancels that synthesis only`() = runBlocking {
        val tts = FakeTtsProvider()
        val first = SpeechOutput(CURRENT_SCHEMA_VERSION, UUID.randomUUID(), "alpha beta gamma", Language.EN)
        val second = SpeechOutput(CURRENT_SCHEMA_VERSION, UUID.randomUUID(), "delta", Language.EN)
        // Rendezvous channel: the collector suspends on the second word, guaranteeing the
        // flow is mid-synthesis (and therefore registered) when cancel fires.
        val gate = Channel<AudioChunk>()

        val firstJob = launch { tts.synthesize(first).collect { gate.send(it) } }
        gate.receive() // first word delivered; flow now suspended on the second word
        val secondJob = launch { tts.synthesize(second).toList() }
        secondJob.join()

        tts.cancel(first.turnId)
        firstJob.join()

        assertTrue(firstJob.isCancelled, "cancel(turnId) must cancel that turn's synthesis")
        assertFalse(secondJob.isCancelled, "a different turn's synthesis is untouched")
    }
}
