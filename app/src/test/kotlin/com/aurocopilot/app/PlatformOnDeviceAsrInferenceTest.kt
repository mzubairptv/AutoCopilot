package com.aurocopilot.app

import com.aurocopilot.app.engine.PlatformOnDeviceAsrInference
import com.aurocopilot.app.engine.RecognitionCallback
import com.aurocopilot.app.engine.SpeechRecognitionEngine
import com.aurocopilot.app.engine.SpeechRecognitionEngineFactory
import com.aurocopilot.app.engine.asrLocaleTagFor
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AsrProviderException
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.OnDeviceAsrProvider
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-V1 (ADR-086, ADR-088): the platform on-device ASR binding, driven through a scripted
 * [SpeechRecognitionEngine]. The Android half (`AndroidSpeechRecognitionEngine` in `:aaos-shell`)
 * only translates platform callbacks; every decision — what is a failure, what is "heard
 * nothing", what times out, which language is asked for — is made here and pinned here.
 */
class PlatformOnDeviceAsrInferenceTest {

    /** A scripted engine: answers [respond] on a background thread (as the platform does). */
    private class ScriptedEngine(
        private val unavailable: String? = null,
        private val respond: ((RecognitionCallback) -> Unit)? = null,
    ) : SpeechRecognitionEngine {
        var heardPcm: ByteArray? = null
        var heardRate: Int? = null
        var heardTag: String? = null
        var cancelled = false
        var closed = false

        override fun unavailableReason(): String? = unavailable

        override fun recognize(pcm16Mono: ByteArray, sampleRateHz: Int, languageTag: String, callback: RecognitionCallback) {
            heardPcm = pcm16Mono
            heardRate = sampleRateHz
            heardTag = languageTag
            respond?.let { r -> thread { r(callback) } }
        }

        override fun cancel() {
            cancelled = true
        }

        override fun close() {
            closed = true
        }
    }

    private fun factory(engine: ScriptedEngine) = SpeechRecognitionEngineFactory { engine }

    private fun pcm(vararg bytes: Int) = AudioChunk(ByteArray(bytes.size) { bytes[it].toByte() })

    @Test
    fun `the captured PCM, its rate and the driver's language reach the recognizer, and its text is returned trimmed`() {
        val engine = ScriptedEngine(respond = { it.onResult("  set the temperature to 22 ") })
        val inference = PlatformOnDeviceAsrInference(factory(engine), languageTag = { "en-US" })

        val text = inference.transcribe(listOf(pcm(1, 2), pcm(3, 4)))

        assertEquals("set the temperature to 22", text)
        assertContentEquals(byteArrayOf(1, 2, 3, 4), engine.heardPcm, "chunks are concatenated in order")
        assertEquals(AudioChunk.DEFAULT_SAMPLE_RATE_HZ, engine.heardRate)
        assertEquals("en-US", engine.heardTag)
        assertTrue(engine.closed, "every utterance releases its engine")
    }

    @Test
    fun `no on-device recognizer is a stated failure, never an empty transcript`() {
        val engine = ScriptedEngine(unavailable = "this system image has no on-device speech recognizer")
        val failure = assertFailsWith<IllegalStateException> {
            PlatformOnDeviceAsrInference(factory(engine), { "en-US" }).transcribe(listOf(pcm(1, 2)))
        }
        assertTrue(failure.message!!.contains("unavailable"), failure.message)
        assertNull(engine.heardPcm, "nothing is sent to a recognizer that is not there")
        assertTrue(engine.closed)
    }

    @Test
    fun `an engine error is a stated failure`() {
        val engine = ScriptedEngine(respond = { it.onError("LANGUAGE_UNAVAILABLE", noSpeech = false) })
        val failure = assertFailsWith<IllegalStateException> {
            PlatformOnDeviceAsrInference(factory(engine), { "ur-PK" }).transcribe(listOf(pcm(1, 2)))
        }
        assertTrue(failure.message!!.contains("LANGUAGE_UNAVAILABLE"), failure.message)
        assertTrue(failure.message!!.contains("ur-PK"), "the language that failed is named")
    }

    @Test
    fun `heard-nothing is the no-speech outcome, not a failure`() {
        val engine = ScriptedEngine(respond = { it.onError("NO_MATCH", noSpeech = true) })
        assertEquals("", PlatformOnDeviceAsrInference(factory(engine), { "en-US" }).transcribe(listOf(pcm(1, 2))))
    }

    @Test
    fun `a recognizer that never answers times out, is cancelled, and fails`() {
        val engine = ScriptedEngine(respond = null)
        assertFailsWith<IllegalStateException> {
            PlatformOnDeviceAsrInference(factory(engine), { "en-US" }, timeoutMs = 50).transcribe(listOf(pcm(1, 2)))
        }
        assertTrue(engine.cancelled)
        assertTrue(engine.closed)
    }

    @Test
    fun `only the first answer counts`() {
        val engine = ScriptedEngine(respond = { cb ->
            cb.onResult("first")
            cb.onError("CLIENT", noSpeech = false)
        })
        assertEquals("first", PlatformOnDeviceAsrInference(factory(engine), { "en-US" }).transcribe(listOf(pcm(1, 2))))
    }

    @Test
    fun `mixed sample rates are refused rather than resampled by guess`() {
        val engine = ScriptedEngine(respond = { it.onResult("x") })
        assertFailsWith<IllegalStateException> {
            PlatformOnDeviceAsrInference(factory(engine), { "en-US" })
                .transcribe(listOf(AudioChunk(byteArrayOf(1, 2), 16_000), AudioChunk(byteArrayOf(3, 4), 8_000)))
        }
        assertNull(engine.heardPcm)
    }

    @Test
    fun `the language is asked per utterance, so a change applies to the next press`() {
        var language = Language.EN
        val engine = ScriptedEngine(respond = { it.onResult("ok") })
        val inference = PlatformOnDeviceAsrInference(factory(engine), { asrLocaleTagFor(language) })

        inference.transcribe(listOf(pcm(1, 2)))
        assertEquals("en-US", engine.heardTag)
        language = Language.UR_SCRIPT
        inference.transcribe(listOf(pcm(1, 2)))
        assertEquals("ur-PK", engine.heardTag)
    }

    @Test
    fun `every Urdu register is recognized as spoken Urdu`() {
        assertEquals("en-US", asrLocaleTagFor(Language.EN))
        listOf(Language.UR_SCRIPT, Language.ROMAN_UR, Language.MIXED).forEach {
            assertEquals("ur-PK", asrLocaleTagFor(it))
        }
    }

    @Test
    fun `through the provider, a failure is an ASR failure and silence is no transcription`() {
        val failing = OnDeviceAsrProvider(PlatformOnDeviceAsrInference(factory(ScriptedEngine(unavailable = "none")), { "en-US" }))
        val handle = failing.startSession()
        failing.pushAudio(handle, pcm(1, 2))
        assertFailsWith<AsrProviderException> { failing.endSession(handle) }

        val silent = OnDeviceAsrProvider(
            PlatformOnDeviceAsrInference(factory(ScriptedEngine(respond = { it.onError("SPEECH_TIMEOUT", noSpeech = true) })), { "en-US" }),
        )
        val quiet = silent.startSession()
        silent.pushAudio(quiet, pcm(1, 2))
        silent.endSession(quiet)
        assertTrue(kotlinx.coroutines.runBlocking { silent.transcriptions(quiet).toList() }.isEmpty())
    }

    /**
     * ADR-112: the recognizer's own CONFIDENCE_SCORES reach the transcription when it reports one;
     * a missing, zero, negative, NaN or > 1 score is NO confidence (null) — never a guess — and the
     * provider then carries its named placeholder, which no write decision trusts.
     */
    @Test
    fun `the recognizer's confidence reaches the transcription, and an unreported score is none`() {
        val scored = PlatformOnDeviceAsrInference(
            factory(ScriptedEngine(respond = { it.onScoredResult("set the temperature to 20", 0.42f) })),
            languageTag = { "en-US" },
        )
        // ACR-S1: the result also names the recognizer and language a calibration is recorded under.
        assertEquals(
            com.aurocopilot.voice.ScoredTranscript("set the temperature to 20", 0.42f, PlatformOnDeviceAsrInference.RECOGNIZER_ID, "en-US"),
            scored.transcribeScored(listOf(pcm(1, 2))),
        )

        val provider = OnDeviceAsrProvider(scored)
        val handle = provider.startSession()
        provider.pushAudio(handle, pcm(1, 2))
        provider.endSession(handle)
        assertEquals(0.42f, kotlinx.coroutines.runBlocking { provider.transcriptions(handle).toList() }.single().confidence)

        for (unusable in listOf(null, 0.0f, -1.0f, Float.NaN, 1.5f)) {
            assertNull(PlatformOnDeviceAsrInference.usableConfidence(unusable), "$unusable")
            val unscored = PlatformOnDeviceAsrInference(
                factory(ScriptedEngine(respond = { it.onScoredResult("hello", unusable) })),
                languageTag = { "en-US" },
            )
            assertNull(unscored.transcribeScored(listOf(pcm(1))).confidence, "$unusable")
        }
        // ACR-S1 (ADR-117): an unscored result reaches the Transcription as null — not 1.0.
        val unscoredProvider = OnDeviceAsrProvider(
            PlatformOnDeviceAsrInference(factory(ScriptedEngine(respond = { it.onScoredResult("hello", null) })), { "en-US" }),
        )
        val h2 = unscoredProvider.startSession()
        unscoredProvider.pushAudio(h2, pcm(1, 2))
        unscoredProvider.endSession(h2)
        val unscoredTranscription = kotlinx.coroutines.runBlocking { unscoredProvider.transcriptions(h2).toList() }.single()
        assertNull(unscoredTranscription.confidence)
        assertNull(unscoredTranscription.calibratedWriteGate, "the shipped calibration table is empty")

        // A recorded calibration for THIS recognizer and language reaches the Transcription as its gate.
        val calibrated = OnDeviceAsrProvider(
            scored,
            calibrations = listOf(
                com.aurocopilot.voice.AsrCalibration(
                    PlatformOnDeviceAsrInference.RECOGNIZER_ID, "en-US", writeGate = 0.4f, corpus = "test", evidence = "unit test",
                ),
            ),
        )
        val h3 = calibrated.startSession()
        calibrated.pushAudio(h3, pcm(1, 2))
        calibrated.endSession(h3)
        val calibratedTranscription = kotlinx.coroutines.runBlocking { calibrated.transcriptions(h3).toList() }.single()
        assertEquals(0.4f, calibratedTranscription.calibratedWriteGate)
        assertTrue(calibratedTranscription.clearsCalibratedWriteGate)

        // An engine that only knows the one-argument callback reports no confidence either.
        val legacy = PlatformOnDeviceAsrInference(factory(ScriptedEngine(respond = { it.onResult("hello") })), { "en-US" })
        assertNull(legacy.transcribeScored(listOf(pcm(1))).confidence)
    }
}
