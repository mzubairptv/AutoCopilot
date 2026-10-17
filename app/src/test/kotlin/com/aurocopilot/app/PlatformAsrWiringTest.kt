package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.RecognitionCallback
import com.aurocopilot.app.engine.SpeechRecognitionEngine
import com.aurocopilot.app.engine.SpeechRecognitionEngineFactory
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.InteractionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/**
 * ADR-088 (ACR-V1): the platform on-device recognizer reached through the composition root's
 * transport seam — the same posture as `TransportWiringTest`'s loopback-ASR cases, with a
 * scripted engine in place of `android.speech`.
 */
class PlatformAsrWiringTest {

    private class Engine(private val answer: String?, private val unavailable: String? = null) : SpeechRecognitionEngine {
        val tags = mutableListOf<String>()
        override fun unavailableReason(): String? = unavailable
        override fun recognize(pcm16Mono: ByteArray, sampleRateHz: Int, languageTag: String, callback: RecognitionCallback) {
            tags += languageTag
            callback.onResult(answer)
        }
        override fun cancel() = Unit
        override fun close() = Unit
    }

    /** Energy-VAD-detectable audio: each "sample" carries a large high byte. */
    private fun speech(text: String): List<AudioChunk> {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return listOf(AudioChunk(bytes))
    }

    private fun graph(engine: Engine, language: () -> Language = { Language.EN }) = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        asrBinding = AsrBinding.PLATFORM_ON_DEVICE,
        platformAsrFactory = SpeechRecognitionEngineFactory { engine },
        asrLanguage = language,
    )

    @Test
    fun `a spoken turn is transcribed by the on-device recognizer and runs the chain`() = runBlocking {
        val engine = Engine("set the temperature to 24")
        val g = graph(engine)

        val speaking = assertIs<InteractionResult.Speaking>(g.voiceSession.interaction(speech("real audio")))
        assertEquals("set the temperature to 24", speaking.transcript.text, "the transcript came from the recognizer, not the fixture")
        assertEquals(listOf("en-US"), engine.tags)
        assertNull(g.voiceSession.lastAsrFailure)
    }

    @Test
    fun `the driver's Urdu choice asks the recognizer for spoken Urdu`() = runBlocking {
        val engine = Engine("درجہ حرارت 22 ڈگری کر دو")
        graph(engine) { Language.UR_SCRIPT }.voiceSession.interaction(speech("real audio"))
        assertEquals(listOf("ur-PK"), engine.tags)
    }

    @Test
    fun `an image with no recognizer is a STATED failure and never the fixture`() = runBlocking {
        val g = graph(Engine(answer = "unused", unavailable = "no on-device recognizer"))

        assertEquals(InteractionResult.NoSpeech, g.voiceSession.interaction(speech("set the temperature to 24")))
        assertEquals("AsrProviderException", g.voiceSession.lastAsrFailure)
    }

    @Test
    fun `a silent press after a failed one does not repeat the old failure`() = runBlocking {
        val g = graph(Engine(answer = "unused", unavailable = "no on-device recognizer"))
        g.voiceSession.interaction(speech("set the temperature to 24"))
        assertEquals("AsrProviderException", g.voiceSession.lastAsrFailure)

        // All-zero audio: the VAD finds no speech, so the recognizer is never asked.
        assertEquals(InteractionResult.NoSpeech, g.voiceSession.interaction(listOf(AudioChunk(ByteArray(3200)))))
        assertNull(g.voiceSession.lastAsrFailure, "the failure slot describes this interaction only")
    }

    @Test
    fun `the binding without a recognizer factory fails at construction, not at the first press`() {
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), asrBinding = AsrBinding.PLATFORM_ON_DEVICE)
        }
    }
}
