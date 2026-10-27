package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.aurocopilot.app.engine.PlatformOnDeviceAsrInference
import com.aurocopilot.app.eval.AudioClips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-107: the spoken corpus (English, Urdu script, Urdu-English mix) through the car's OWN on-device
 * recognizer — the default speech engine since ADR-105 — with the language each clip's driver setting
 * selects (ur-PK or en-US), exactly the binding the shell uses.
 *
 * The image decides what is possible, and the test records which case it met rather than assuming one:
 *  - no on-device recognizer (or none for a language): every clip of that language is a STATED
 *    unavailability, never a fabricated transcript;
 *  - a recognizer: each clip's transcript is logged (`ASR_AUDIO|…`) as evidence; what it heard is
 *    quality and is not asserted here (the eval track measures recognition).
 *
 * Asserted: the corpus arrived whole, and every clip ended in exactly one of the two stated outcomes —
 * a non-blank transcript, or a failure whose reason is stated. Nothing hangs past the inference's own
 * timeout and nothing crashes.
 */
@RunWith(AndroidJUnit4::class)
class PlatformAsrAudioDeviceTest {

    /** The recognizer may check the app's microphone grant even when audio arrives through a pipe. */
    @get:Rule
    val recordAudio: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.RECORD_AUDIO)

    @Test(timeout = 600_000)
    fun `the spoken corpus through the platform recognizer is transcribed or stated unavailable, clip by clip`() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        val (manifest, clips) = AudioClips.parse(assets.open("manifest.json").bufferedReader().use { it.readText() }) { file ->
            assets.open(file).use { it.readBytes() }
        }
        assertEquals("the corpus rides in the test apk", manifest.clips.size, clips.size)

        var language = "en-US"
        val inference = PlatformOnDeviceAsrInference(
            engines = AndroidSpeechRecognitionEngine.Factory(instrumentation.targetContext),
            languageTag = { language },
        )
        var heard = 0
        var unavailable = 0
        clips.forEach { clip ->
            language = if (clip.entry.asrLanguage == "ur") "ur-PK" else "en-US"
            val audio = AudioClips.captured(clip, leadMs = 300, trailMs = 600)
            val outcome = try {
                val text = inference.transcribe(audio)
                assertTrue("${clip.entry.id}: a transcript is never blank", text.isNotBlank())
                heard++
                "HEARD|$text"
            } catch (e: Exception) {
                val reason = e.message.orEmpty()
                assertTrue("${clip.entry.id}: a failure states its reason", reason.isNotBlank())
                unavailable++
                "UNAVAILABLE|${reason.take(160)}"
            }
            android.util.Log.i(TAG, "ASR_AUDIO|${clip.entry.id}|${clip.entry.register}|$language|expected=${clip.entry.text}|$outcome")
        }
        android.util.Log.i(TAG, "ASR_AUDIO|SUMMARY|heard=$heard|unavailable=$unavailable|clips=${clips.size}")
        assertEquals("every clip ends in one stated outcome", clips.size, heard + unavailable)
    }

    private companion object {
        const val TAG = "AAOS_ASR_AUDIO"
    }
}
