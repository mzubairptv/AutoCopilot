package com.aurocopilot.aaos

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.engine.AndroidPlatformTts
import com.aurocopilot.app.engine.TextToSpeechEngineFactory
import com.aurocopilot.app.engine.TtsSynthesisException
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.SpeechOutput
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A MEASUREMENT, not a gate (2026-12-24, after ADR-155): which text-to-speech engines and which English and Urdu voices
 * the emulator image has. The app speaks English replies with `en-US` and Urdu-script, Roman-Urdu and mixed replies with
 * `ur-PK` (`defaultLocaleTagFor`); with no voice for a language it shows the reply as text (ADR-041 D5). Whether this
 * image can speak Urdu at all is unknown, and this test records it in logcat as `DEVICE_PROOF|TTS_VOICES|...` lines.
 *
 * It asserts nothing about what is installed: an image with no engine or no Urdu voice is a fact to record, not a
 * failure. It fails only if the platform's own calls misbehave (the probe could not run).
 */
@RunWith(AndroidJUnit4::class)
class TtsVoiceInventoryDeviceTest {

    @Test(timeout = 90_000)
    fun records_the_tts_engines_and_the_english_and_urdu_voices() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ready = CountDownLatch(1)
        var status = TextToSpeech.ERROR
        lateinit var tts: TextToSpeech
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            tts = TextToSpeech(context) { s -> status = s; ready.countDown() }
        }
        if (!ready.await(30, TimeUnit.SECONDS) || status != TextToSpeech.SUCCESS) {
            log("NO_ENGINE|init status=$status (no usable TTS engine on this image)")
            runCatching { tts.shutdown() }
            return
        }
        try {
            log("ENGINES|default=${tts.defaultEngine}|all=" + tts.engines.joinToString(",") { it.name })
            for (tag in listOf("en-US", "en-GB", "ur-PK", "ur-IN", "ur")) {
                val code = tts.isLanguageAvailable(Locale.forLanguageTag(tag))
                log("LANGUAGE|$tag|${availability(code)}")
            }
            val voices: Set<Voice> = runCatching { tts.voices }.getOrNull().orEmpty()
            log("VOICES|total=${voices.size}")
            voices.filter { it.locale.language in setOf("en", "ur") }
                .sortedBy { it.name }
                .forEach { v ->
                    val installed = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features
                    log(
                        "VOICE|${v.locale.toLanguageTag()}|${v.name}|installed=$installed|" +
                            "network=${v.isNetworkConnectionRequired}|quality=${v.quality}",
                    )
                }
        } finally {
            tts.shutdown()
        }
    }

    /**
     * The app's own path, end to end: speak one Urdu-script and one Roman-Urdu reply through [AndroidPlatformTts]
     * (ur-PK) and record whether audio came out or the app fell back to text. The inventory above shows ur-PK
     * "available" while its voices are not installed, so only an actual synthesis answers the question.
     */
    @Test(timeout = 120_000)
    fun records_whether_the_app_can_speak_urdu() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "tts-urdu")
        try {
            val tts = AndroidPlatformTts(TextToSpeechEngineFactory(context), work)
            for ((label, language, text) in listOf(
                Triple("ur-script", Language.UR_SCRIPT, "درجہ حرارت بائیس کر دوں؟ ہاں یا نہیں کہیے۔"),
                Triple("roman-ur", Language.ROMAN_UR, "Temperature 22 kar doon? Haan ya nahi kahiye."),
                Triple("en", Language.EN, "Set the temperature to 22? Say yes or no."),
            )) {
                val output = SpeechOutput(
                    schemaVersion = CURRENT_SCHEMA_VERSION, turnId = UUID.randomUUID(), text = text, targetLanguage = language,
                )
                val outcome = try {
                    val chunks = withTimeout(40_000) { tts.synthesize(output).toList() }
                    "SPOKE|chunks=${chunks.size}|samples=${chunks.sumOf { it.samples.size }}|rate=${chunks.firstOrNull()?.sampleRateHz}"
                } catch (failure: TtsSynthesisException) {
                    "TEXT_FALLBACK|${failure.message ?: failure.javaClass.simpleName}"
                } catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
                    "TIMEOUT|no audio within 40 s"
                }
                log("SYNTH|$label|$outcome")
            }
        } finally {
            work.toFile().deleteRecursively()
        }
    }

    private fun availability(code: Int): String = when (code) {
        TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE -> "AVAILABLE(country+variant)"
        TextToSpeech.LANG_COUNTRY_AVAILABLE -> "AVAILABLE(country)"
        TextToSpeech.LANG_AVAILABLE -> "AVAILABLE(language only)"
        TextToSpeech.LANG_MISSING_DATA -> "MISSING_DATA(voice not downloaded)"
        TextToSpeech.LANG_NOT_SUPPORTED -> "NOT_SUPPORTED"
        else -> "UNKNOWN($code)"
    }

    private fun log(line: String) {
        android.util.Log.i(TAG, "DEVICE_PROOF|TTS_VOICES|$line")
    }

    private companion object {
        const val TAG = "AAOS_TTS_VOICES"
    }
}
