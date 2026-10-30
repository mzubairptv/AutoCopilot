package com.aurocopilot.aaos

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.aurocopilot.app.engine.RecognitionCallback
import com.aurocopilot.app.engine.SpeechRecognitionEngine
import com.aurocopilot.app.engine.SpeechRecognitionEngineFactory
import java.io.IOException

/**
 * ACR-V1 (ADR-086): the platform half of the on-device ASR binding — `android.speech` behind
 * `:app`'s [SpeechRecognitionEngine] seam. Everything that can be decided without a device lives
 * in `PlatformOnDeviceAsrInference` (and is JVM-tested there); this class only translates.
 *
 * - **On-device only:** [SpeechRecognizer.createOnDeviceSpeechRecognizer]. There is no network
 *   recognizer path in this class at all.
 * - **Our audio, not the microphone:** the session's captured PCM is written into a pipe passed
 *   as [RecognizerIntent.EXTRA_AUDIO_SOURCE] (API 33+), so push-to-talk keeps owning capture.
 * - **Main thread:** `SpeechRecognizer` must be created and driven on the main looper; every call
 *   is posted there. [recognize] never blocks — the inference waits, off the main thread.
 */
internal class AndroidSpeechRecognitionEngine(private val context: Context) : SpeechRecognitionEngine {

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var recognizer: SpeechRecognizer? = null

    @Volatile private var pipe: Array<ParcelFileDescriptor>? = null

    // Obsolete on the AAOS build (minSdk 35), needed on the head-unit build (minSdk 31): one source, two minSdks.
    @android.annotation.SuppressLint("ObsoleteSdkInt")
    override fun unavailableReason(): String? = when {
        // ADR-100: a head-unit build runs on Android 12+, but handing the recognizer OUR captured audio
        // (EXTRA_AUDIO_SOURCE) needs Android 13. Below it the extra is ignored and the recognizer would
        // open the microphone itself, outside push-to-talk — so voice is stated unavailable instead.
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ->
            "on-device voice input needs Android 13 or later"
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> null
        else -> "this system image has no on-device speech recognizer"
    }

    // The EXTRA_AUDIO_SOURCE extras are API 33: below it [unavailableReason] answers first, and the
    // inference never reaches this method (PlatformOnDeviceAsrInference checks it before recognize).
    @android.annotation.SuppressLint("InlinedApi")
    override fun recognize(pcm16Mono: ByteArray, sampleRateHz: Int, languageTag: String, callback: RecognitionCallback) {
        main.post {
            try {
                val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe().also { pipe = it }
                // The writer runs off the main thread: a pipe holds far less than one utterance,
                // so a blocking write here would deadlock the recognizer that drains it.
                Thread({
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(pcm16Mono) }
                    } catch (_: IOException) {
                        // The recognizer closed its end (cancel or error); its callback reports why.
                    }
                }, "asr-pcm-writer").start()
                val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { recognizer = it }
                engine.setRecognitionListener(Listener(callback))
                engine.startListening(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRateHz)
                    },
                )
            } catch (e: RuntimeException) {
                // Exception class only: a platform message can carry device detail (ADR-081 rule).
                callback.onError("the recognizer could not start (${e.javaClass.simpleName})", noSpeech = false)
            }
        }
    }

    override fun cancel() {
        main.post { recognizer?.cancel() }
    }

    override fun close() {
        main.post {
            recognizer?.destroy()
            recognizer = null
            pipe?.forEach { runCatching { it.close() } }
            pipe = null
        }
    }

    private class Listener(private val callback: RecognitionCallback) : RecognitionListener {
        override fun onResults(results: Bundle) {
            // ADR-112: the recognizer's confidence for its best hypothesis, when it reports one.
            callback.onScoredResult(
                results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(),
                results.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull(),
            )
        }

        override fun onError(error: Int) {
            callback.onError(errorName(error), noSpeech = error in NO_SPEECH_ERRORS)
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    /** Opens one engine per utterance (each owns its own recognizer and pipe). */
    class Factory(private val context: Context) : SpeechRecognitionEngineFactory {
        override fun open(): SpeechRecognitionEngine = AndroidSpeechRecognitionEngine(context.applicationContext)
    }

    companion object {
        /** The recognizer heard audio but no words — the driver's "said nothing", not a failure. */
        private val NO_SPEECH_ERRORS = setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)

        /** A stable, non-localised name for each platform error code (diagnostic text only). */
        fun errorName(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "LANGUAGE_NOT_SUPPORTED"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "LANGUAGE_UNAVAILABLE"
            SpeechRecognizer.ERROR_AUDIO -> "AUDIO"
            SpeechRecognizer.ERROR_CLIENT -> "CLIENT"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "INSUFFICIENT_PERMISSIONS"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RECOGNIZER_BUSY"
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "SERVER"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK"
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "TOO_MANY_REQUESTS"
            else -> "ERROR_$code"
        }
    }
}
