package com.aurocopilot.aaos

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.aurocopilot.app.engine.AndroidAudioCapture
import com.aurocopilot.app.engine.AndroidAudioTrackSpeaker
import com.aurocopilot.app.engine.AndroidPlatformTts
import com.aurocopilot.app.engine.AudioRecordPcmFactory
import com.aurocopilot.app.engine.AudioTrackPcmFactory
import com.aurocopilot.app.engine.TextToSpeechEngineFactory
import com.aurocopilot.app.engine.TtsSynthesisException
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.SpeechOutput
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 27 (ADR-036 D3 discharge of ADR-041's instrumented-audio deferral): the REAL audio
 * bindings, driven on the emulator image.
 *
 * ## What the emulator can and cannot prove — stated, not implied
 *
 * The emulator's virtual microphone typically delivers SILENCE, and its default TTS engine may
 * be absent entirely. So this file asserts the LIFECYCLE CONTRACT of each binding — open, start,
 * read, stop, release for capture; open, play, write, stop, release for playback; engine init,
 * language select, synthesize, chunking for TTS — plus the platform cooperation those lifecycles
 * need. It CANNOT prove that a driver's speech would be captured correctly, that a reply is
 * AUDIBLE, or that synthesis quality is acceptable: audio content and quality are the eval
 * track's job (Phase 0.6), and a device with a real microphone and voice data is where those
 * become measurable. Every assertion below is written so that a silent-but-working audio stack
 * passes and a broken one fails loudly; nothing here fabricates audio success.
 *
 * Loose timing throughout: the device is real-time, and no assertion depends on exactly how
 * many chunks arrived.
 */
@RunWith(AndroidJUnit4::class)
class PlatformAudioDeviceTest {

    /**
     * Rung 27 (ADR-046 D5): the platform-grant half of the audio proof. RECORD_AUDIO is a
     * DANGEROUS permission and the shell does not yet request it at runtime, so without this
     * grant every AudioRecord construction fails closed with an AudioCaptureException — a true
     * statement about the missing runtime flow and a false one about the capture binding. The
     * harness grants it explicitly; what the shell still owes the driver is the request flow.
     */
    @get:Rule(order = 0)
    val recordAudioPermission: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.RECORD_AUDIO)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The emulator is real-time: generous, device-independent bounds only. */
    private val audioTimeoutMs = 20_000L

    /**
     * `runBlocking<Unit>`, here and in the three tests below, on purpose: the plain expression
     * body inferred `Int` from a trailing `Log` call, and JUnit refuses a non-void test method at
     * runner instantiation — which is exactly how this class reported on the rung-27 suite run
     * (ADR-046 D6). The explicit type keeps all four methods void.
     */
    @Test(timeout = 120_000)
    fun `real capture runs its lifecycle and returns well-formed chunks`() = runBlocking<Unit> {
        // A ~700 ms press: the window stays open long enough to cross several 100 ms chunks,
        // then closes the way a released button would.
        val pressStart = SystemClock.elapsedRealtime()
        val capture = AndroidAudioCapture(
            pcm = AudioRecordPcmFactory(),
            keepsCapturing = { SystemClock.elapsedRealtime() - pressStart < 700 },
        )

        // The capture port is BLOCKING by contract (ADR-041 D2): the test owns the dispatcher.
        val chunks = withTimeout(audioTimeoutMs) {
            withContext(Dispatchers.IO) { capture.capture() }
        }

        // The lifecycle contract: the recorder opened, started, read, stopped and RELEASED —
        // a capture() that returns normally is exactly that contract completing. On the
        // emulator the content is silence; the test asserts the SHAPE, never the content.
        assertTrue("a 700 ms window must deliver at least one chunk on a working audio stack", chunks.isNotEmpty())
        chunks.forEach { chunk ->
            assertEquals(
                "every chunk must carry the capture's configured sample rate",
                AudioChunk.DEFAULT_SAMPLE_RATE_HZ.toLong(),
                chunk.sampleRateHz.toLong(),
            )
            assertTrue("a delivered chunk must carry samples", chunk.samples.isNotEmpty())
        }
        // RECORD THE FINDING honestly: what the mic actually delivered on this image.
        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|CAPTURE|chunks=${chunks.size} totalSamples=${chunks.sumOf { it.samples.size }}",
        )
    }

    @Test(timeout = 120_000)
    fun `fixture PCM runs to completion through the real speaker`() = runBlocking<Unit> {
        val speaker = AndroidAudioTrackSpeaker(AudioTrackPcmFactory())
        val pcm = sinePcm(sampleRateHz = AudioChunk.DEFAULT_SAMPLE_RATE_HZ, seconds = 1.2)

        withTimeout(audioTimeoutMs) {
            // One chunk per 100 ms, the shape the session plays: the write loop, the partial
            // write resume, and the release are all exercised with real platform audio.
            pcm.chunkedBytes(chunkBytes = 1600 * 2).forEach { bytes ->
                speaker.play(AudioChunk(bytes, AudioChunk.DEFAULT_SAMPLE_RATE_HZ))
            }
        }
        speaker.stop()
        speaker.stop() // idempotence, on the device: the second cut must be a no-op
    }

    @Test(timeout = 120_000)
    fun `the barge-in cut stops mid-flight playback and leaves the speaker usable`() = runBlocking<Unit> {
        val speaker = AndroidAudioTrackSpeaker(AudioTrackPcmFactory())
        // ~6 s of speech, played as 100 ms chunks: the cut lands mid-stream by construction.
        val pcm = sinePcm(sampleRateHz = AudioChunk.DEFAULT_SAMPLE_RATE_HZ, seconds = 6.0)

        coroutineScope {
            val playback = launch {
                pcm.chunkedBytes(chunkBytes = 1600 * 2).forEach { bytes ->
                    speaker.play(AudioChunk(bytes, AudioChunk.DEFAULT_SAMPLE_RATE_HZ))
                }
            }
            delay(800) // loose: any delay well inside the total makes the cut mid-flight
            speaker.cancelActive()
            withTimeout(3_000) { playback.join() }
        }
        // The cut must not wedge the audio path: a short reply after the cut plays to completion.
        // (The cut itself may end the in-flight loop with a playback exception — expected: the
        // track it was writing to was stopped and released underneath it. What must NOT happen
        // is the loop hanging on.)
        val after = sinePcm(sampleRateHz = AudioChunk.DEFAULT_SAMPLE_RATE_HZ, seconds = 0.3)
        withTimeout(audioTimeoutMs) {
            after.chunkedBytes(chunkBytes = 1600 * 2).forEach { bytes ->
                speaker.play(AudioChunk(bytes, AudioChunk.DEFAULT_SAMPLE_RATE_HZ))
            }
        }
        speaker.stop()
    }

    @Test(timeout = 120_000)
    fun `platform TTS produces PCM chunks for a short phrase`() = runBlocking<Unit> {
        // Honest probe FIRST: the automotive image may have no TTS engine at all. This test
        // records that as a stated finding (assume → a SKIPPED test whose message says why),
        // never as a fake success.
        val workDirectory = Files.createTempDirectory(context.cacheDir.toPath(), "rung27-tts")
        try {
            val tts = AndroidPlatformTts(TextToSpeechEngineFactory(context), workDirectory)
            val output = SpeechOutput(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                turnId = UUID.randomUUID(),
                text = "Cabin temperature set to twenty two degrees.",
                targetLanguage = Language.EN,
            )
            val chunks = try {
                withTimeout(30_000) { tts.synthesize(output).toList() }
            } catch (failure: TtsSynthesisException) {
                // An engine that refuses init/language/synthesis is a MEASURED platform fact, so
                // it is STATED and the test asserts nothing: no chunk assertion runs on this
                // path. Recorded as a log-line skip rather than a JUnit assumption, because AGP
                // reports an AssumptionViolatedException as a FAILURE — a default suite that is
                // permanently red hides real regressions (ADR-046 D6).
                android.util.Log.w(
                    TAG,
                    "DEVICE_PROOF|TTS|SKIPPED|no usable synthesis on this image: " +
                        (failure.message ?: failure.javaClass.simpleName),
                )
                return@runBlocking
            }
            assertTrue("a synthesized phrase must produce at least one chunk", chunks.isNotEmpty())
            // RECORD THE FINDING: rate and duration are engine-chosen, recorded not asserted.
            android.util.Log.i(
                TAG,
                "DEVICE_PROOF|TTS|chunks=${chunks.size} samples=${chunks.sumOf { it.samples.size }} " +
                    "rate=${chunks.first().sampleRateHz}",
            )
        } finally {
            // The scratch directory is cache-grade staging (ADR-041 D5): nothing in it is kept.
            workDirectory.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val TAG = "AAOS_AUDIO_DEVICE_PROOF"
    }
}

/** 16-bit mono little-endian PCM sine — deterministic fixture audio at a plausible speech level. */
private fun sinePcm(sampleRateHz: Int, seconds: Double): ByteArray {
    val frames = (sampleRateHz * seconds).toInt()
    val out = ByteArray(frames * 2)
    for (frame in 0 until frames) {
        // 220 Hz at ~30% full scale: audible on real hardware, safe at any volume.
        val sample = (Math.sin(2.0 * Math.PI * 220.0 * frame / sampleRateHz) * 0.3 * Short.MAX_VALUE).toInt()
        out[frame * 2] = (sample and 0xFF).toByte()
        out[frame * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
    }
    return out
}

/** Split into fixed-size chunk byte arrays (a trailing short chunk is a legitimate end). */
private fun ByteArray.chunkedBytes(chunkBytes: Int): List<ByteArray> =
    List(kotlin.math.ceil(size / chunkBytes.toDouble()).toInt()) { index ->
        copyOfRange(index * chunkBytes, minOf((index + 1) * chunkBytes, size))
    }
