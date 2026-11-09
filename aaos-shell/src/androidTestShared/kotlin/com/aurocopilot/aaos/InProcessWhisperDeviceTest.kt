package com.aurocopilot.aaos

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.engine.InProcessWhisperInference
import com.aurocopilot.voice.AudioChunk
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ACR-H6 (ADR-140): the real whisper.cpp library, with the real model, in the app on an Android 10 emulator, hearing clips from the
 * spoken corpus. Asserted: the engine loads and returns text, an English clip reads as Latin words and an Urdu clip in Urdu script.
 * What it heard is logged and judged by ADR-138's scan, not here. Without `inProcessWhisper=1` it logs a skip and asserts nothing, so
 * its green elsewhere never means the engine ran.
 */
@RunWith(AndroidJUnit4::class)
class InProcessWhisperDeviceTest {

    @Test(timeout = 1_500_000)
    fun real_whisper_hears_the_corpus_inside_the_app() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (InstrumentationRegistry.getArguments().getString("inProcessWhisper") != "1") {
            Log.i(TAG, "WHISPER|SKIPPED|reason=inProcessWhisper=1 not set")
            return
        }
        val context = instrumentation.targetContext
        val model = File(File(context.filesDir, "models").apply { mkdirs() }, InProcessWhisperInference.MODEL_FILE_NAME)
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/${InProcessWhisperInference.MODEL_FILE_NAME}")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> model.outputStream().use { input.copyTo(it, 1 shl 20) } }
        assertTrue("the model file did not arrive: ${model.length()} bytes", model.length() > 100_000_000L)

        var language = "en"
        val engine = InProcessWhisperInference(model.toPath(), language = { language })
        try {
            language = "en"
            val english = hear(engine, "en-cmd-fan.wav")
            assertTrue("no Latin letters in '$english'", english.any { it in 'a'..'z' || it in 'A'..'Z' })
            language = "ur"
            val urdu = hear(engine, "ur-cmd-fan.wav")
            assertTrue("no Urdu script in '$urdu'", urdu.any { it in '؀'..'ۿ' })
        } finally {
            engine.close()
        }
    }

    private fun hear(engine: InProcessWhisperInference, asset: String): String {
        val started = System.nanoTime()
        val text = engine.transcribe(listOf(AudioChunk(pcmOf(asset))))
        Log.i(TAG, "WHISPER|HEARD|clip=$asset|ms=${(System.nanoTime() - started) / 1_000_000}|text=$text")
        return text
    }

    /** The PCM of a RIFF file's data chunk. The corpus is mono 16-bit 16 kHz. */
    private fun pcmOf(asset: String): ByteArray {
        val wav = InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { it.readBytes() }
        val buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (offset + 8 <= wav.size) {
            val id = String(wav, offset, 4, Charsets.US_ASCII)
            val size = buffer.getInt(offset + 4)
            if (id == "data") return wav.copyOfRange(offset + 8, offset + 8 + size)
            offset += 8 + size + (size and 1)
        }
        error("no data chunk in $asset")
    }

    private companion object {
        const val TAG = "AAOS_WHISPER"
    }
}
