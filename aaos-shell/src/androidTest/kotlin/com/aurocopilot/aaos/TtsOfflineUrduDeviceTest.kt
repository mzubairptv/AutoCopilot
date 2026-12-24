package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.engine.AndroidPlatformTts
import com.aurocopilot.app.engine.TextToSpeechEngineFactory
import com.aurocopilot.app.engine.TtsSynthesisException
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.SpeechOutput
import java.io.FileInputStream
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A MEASUREMENT, not a gate (2026-12-24): can the app speak Urdu with the network OFF? With the network on, the emulator
 * spoke Urdu even though its offline Urdu voices are listed as not installed (run 51637627578), so it probably used
 * Google's online voice. The app must work offline, so this test turns Wi-Fi and mobile data off through the shell,
 * checks that the network is really gone, speaks the same replies through [AndroidPlatformTts], logs
 * `DEVICE_PROOF|TTS_OFFLINE|...` lines (SPOKE / TEXT_FALLBACK / TIMEOUT), and turns the network back on.
 *
 * Run it in its own job, before anything else speaks Urdu, so no earlier online synthesis can warm a cache.
 */
@RunWith(AndroidJUnit4::class)
class TtsOfflineUrduDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test(timeout = 240_000)
    fun records_whether_urdu_speaks_with_the_network_off() = runBlocking<Unit> {
        val context = instrumentation.targetContext
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "tts-offline")
        try {
            shell("svc wifi disable"); shell("svc data disable"); shell("cmd connectivity airplane-mode enable")
            Thread.sleep(5_000)
            val ping = shell("ping -c 1 -W 3 8.8.8.8").lineSequence().firstOrNull { "packet" in it } ?: "no ping summary"
            val dns = shell("ping -c 1 -W 3 google.com").lineSequence().firstOrNull { "packet" in it || "unknown" in it } ?: "no dns answer"
            log("NETWORK|ip: $ping|dns: $dns")

            val tts = AndroidPlatformTts(TextToSpeechEngineFactory(context), work)
            for ((label, language, text) in listOf(
                Triple("ur-script", Language.UR_SCRIPT, "درجہ حرارت بائیس کر دوں؟ ہاں یا نہیں کہیے۔"),
                Triple("roman-ur", Language.ROMAN_UR, "Temperature 22 kar doon? Haan ya nahi kahiye."),
                Triple("en", Language.EN, "Set the temperature to 22? Say yes or no."),
            )) {
                val output = SpeechOutput(
                    schemaVersion = CURRENT_SCHEMA_VERSION, turnId = UUID.randomUUID(), text = text, targetLanguage = language,
                )
                val started = System.nanoTime()
                val outcome = try {
                    val chunks = withTimeout(45_000) { tts.synthesize(output).toList() }
                    "SPOKE|chunks=${chunks.size}|samples=${chunks.sumOf { it.samples.size }}|rate=${chunks.firstOrNull()?.sampleRateHz}"
                } catch (failure: TtsSynthesisException) {
                    "TEXT_FALLBACK|${failure.message ?: failure.javaClass.simpleName}"
                } catch (failure: TimeoutCancellationException) {
                    "TIMEOUT|no audio and no error within 45 s"
                }
                log("SYNTH|$label|$outcome|ms=${(System.nanoTime() - started) / 1_000_000}")
            }
        } finally {
            shell("cmd connectivity airplane-mode disable"); shell("svc wifi enable"); shell("svc data enable")
            work.toFile().deleteRecursively()
        }
    }

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return FileInputStream(pfd.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }.also { pfd.close() }
    }

    private fun log(line: String) {
        android.util.Log.i(TAG, "DEVICE_PROOF|TTS_OFFLINE|$line")
    }

    private companion object {
        const val TAG = "AAOS_TTS_OFFLINE"
    }
}
