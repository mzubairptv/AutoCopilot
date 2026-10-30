package com.aurocopilot.app.engine

import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.OnDeviceAsrInference
import com.aurocopilot.voice.ScoredTranscript
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ACR-V1 (ADR-086): the slice of the platform's on-device speech recognizer this binding uses —
 * the ASR mirror of [TtsEngine], and narrowed for the same reason: every interesting failure of a
 * platform recognizer binding (no recognizer on the image, a language it has no model for, a
 * callback that never arrives, an answer with no text) is a branch in [PlatformOnDeviceAsrInference]
 * that a JVM test can reach through a fake engine.
 *
 * The production implementation lives in `:aaos-shell` (`AndroidSpeechRecognitionEngine`), which
 * compiles against the real SDK; `:app` never loads an Android class for it.
 */
interface SpeechRecognitionEngine : AutoCloseable {

    /**
     * Null when on-device recognition can be attempted on this device; otherwise the stated
     * reason it cannot (e.g. the image ships no on-device recognizer). Asked before every
     * utterance, because a recognizer can be installed or removed while the app runs.
     */
    fun unavailableReason(): String?

    /**
     * Starts recognizing [pcm16Mono] (16-bit little-endian mono at [sampleRateHz]) in
     * [languageTag]. Exactly one of [RecognitionCallback]'s methods is called, once, on any
     * thread. Must not block.
     */
    fun recognize(pcm16Mono: ByteArray, sampleRateHz: Int, languageTag: String, callback: RecognitionCallback)

    /** Abandons an in-flight recognition; no callback is required after this. */
    fun cancel()
}

/** The single outcome of one [SpeechRecognitionEngine.recognize] call. */
interface RecognitionCallback {
    /** The engine's best hypothesis, or null/blank when it heard no words it could recognize. */
    fun onResult(text: String?)

    /**
     * ADR-112: the best hypothesis with the recognizer's confidence for it
     * (`SpeechRecognizer.CONFIDENCE_SCORES`), or null when it reported none. Defaults to [onResult].
     */
    fun onScoredResult(text: String?, confidence: Float?) = onResult(text)

    /** The engine heard nothing it could use ([noSpeech] = true) or failed for [reason]. */
    fun onError(reason: String, noSpeech: Boolean)
}

/** Opens one recognition engine per utterance. Production: `AndroidSpeechRecognitionEngine.Factory`. */
fun interface SpeechRecognitionEngineFactory {
    fun open(): SpeechRecognitionEngine
}

/**
 * ACR-V1 (ADR-086): the [OnDeviceAsrInference] transport over the platform's **on-device**
 * speech recognizer — the third ASR binding beside the scripted fixture and the loopback server.
 *
 * ## What it guarantees
 *
 * - **On-device only.** The engine is opened in on-device mode; there is no path to a network
 *   recognizer, so the offline guarantee holds by construction rather than by configuration.
 * - **The session's own audio.** The captured PCM is handed to the recognizer as its audio
 *   source; the recognizer never opens the microphone itself, so the push-to-talk window, the
 *   VAD and barge-in keep the meaning they have for every other binding.
 * - **Fail-closed, three ways apart.** No recognizer, an unsupported language, or an engine
 *   error THROWS (the provider states it as an ASR failure); "heard nothing" returns blank text
 *   (the provider's no-speech path); a recognizer that never answers times out and throws. The
 *   three are never folded into one, because "the car cannot hear you" and "you said nothing"
 *   need different words in front of the driver.
 *
 * @param languageTag the BCP-47 tag to recognize in, asked per utterance so a language change
 *   applies to the next press without rebuilding the graph (see [asrLocaleTagFor]).
 */
class PlatformOnDeviceAsrInference(
    private val engines: SpeechRecognitionEngineFactory,
    private val languageTag: () -> String,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : OnDeviceAsrInference {

    override fun transcribe(chunks: List<AudioChunk>): String = transcribeScored(chunks).text

    override fun transcribeScored(chunks: List<AudioChunk>): ScoredTranscript {
        check(chunks.isNotEmpty()) { "PlatformOnDeviceAsrInference: no audio was captured to recognize" }
        val sampleRate = chunks.first().sampleRateHz
        check(chunks.all { it.sampleRateHz == sampleRate }) {
            // Same refusal as the loopback transport: a silent resample would be a guess.
            "PlatformOnDeviceAsrInference: the utterance mixes sample rates " +
                "(${chunks.map { it.sampleRateHz }.distinct()}) — refusing to guess a resample"
        }
        val pcm = ByteArray(chunks.sumOf { it.bytes.size })
        var offset = 0
        chunks.forEach { chunk ->
            chunk.bytes.copyInto(pcm, offset)
            offset += chunk.bytes.size
        }
        val tag = languageTag()
        engines.open().use { engine ->
            engine.unavailableReason()?.let { reason ->
                throw IllegalStateException("on-device speech recognition is unavailable: $reason")
            }
            val outcome = Outcome()
            engine.recognize(pcm, sampleRate, tag, outcome)
            if (!outcome.done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                engine.cancel()
                throw IllegalStateException("the on-device recognizer did not answer within $timeoutMs ms")
            }
            outcome.error?.let { (reason, noSpeech) ->
                if (noSpeech) return ScoredTranscript("", null, RECOGNIZER_ID, tag)
                throw IllegalStateException("the on-device recognizer failed for $tag: $reason")
            }
            return ScoredTranscript(outcome.text?.trim().orEmpty(), outcome.confidence, RECOGNIZER_ID, tag)
        }
    }

    /** First callback wins; a second one (an engine that answers twice) is ignored. */
    private class Outcome : RecognitionCallback {
        val done = CountDownLatch(1)

        @Volatile var text: String? = null

        @Volatile var error: Pair<String, Boolean>? = null

        @Volatile var confidence: Float? = null

        override fun onResult(text: String?) = onScoredResult(text, null)

        override fun onScoredResult(text: String?, confidence: Float?) {
            if (done.count == 0L) return
            this.text = text
            this.confidence = usableConfidence(confidence)
            done.countDown()
        }

        override fun onError(reason: String, noSpeech: Boolean) {
            if (done.count == 0L) return
            error = reason to noSpeech
            done.countDown()
        }
    }

    companion object {
        /** ACR-S1: the id a calibration of the platform's on-device recognizer is recorded under. */
        const val RECOGNIZER_ID: String = "android.speech.on-device"

        /**
         * ADR-112: a recognizer score is used only when it is a real value in (0, 1]. Android
         * documents 0.0 and negative values as "not available", and NaN or > 1 is not a score at all:
         * every one of those is NO confidence (null), never a guess.
         */
        fun usableConfidence(score: Float?): Float? = score?.takeIf { !it.isNaN() && it > 0.0f && it <= 1.0f }

        /** Long enough for a full in-car utterance on a slow head unit; short enough to state a hang. */
        const val DEFAULT_TIMEOUT_MS: Long = 15_000
    }
}

/**
 * The recognition locale for the language the driver chose to SPEAK in. Unlike TTS (one reply,
 * one voice), recognition has to commit to a language before hearing a word, so the driver's
 * choice is the input: English is `en-US`; Urdu — whether the driver thinks of it as script,
 * Roman Urdu or code-switch — is SPOKEN Urdu, so `ur-PK`. Whether a given image has an on-device
 * model for `ur-PK` is an AAOS-dependent fact; when it does not, the engine says so and the turn
 * is a stated failure rather than English recognition of Urdu speech.
 */
fun asrLocaleTagFor(language: Language): String = when (language) {
    Language.EN -> "en-US"
    Language.UR_SCRIPT, Language.ROMAN_UR, Language.MIXED -> "ur-PK"
}
