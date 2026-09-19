package com.aurocopilot.app

import com.aurocopilot.app.engine.AndroidAudioCapture
import com.aurocopilot.app.engine.AndroidAudioTrackSpeaker
import com.aurocopilot.app.engine.AudioCaptureException
import com.aurocopilot.app.engine.AudioPlaybackException
import com.aurocopilot.app.engine.FanOutSpeaker
import com.aurocopilot.app.engine.PcmCapture
import com.aurocopilot.app.engine.PcmCaptureFactory
import com.aurocopilot.app.engine.PcmPlayback
import com.aurocopilot.app.engine.PcmPlaybackFactory
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.Speaker
import com.aurocopilot.voice.VoiceSessionException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Rung 25 (ADR-041): the real Android audio binding, proved on a plain JVM.
 *
 * ## What is proved, and what deliberately is not
 *
 * These tests drive [AndroidAudioCapture] and [AndroidAudioTrackSpeaker] through [PcmCapture] /
 * [PcmPlayback] doubles, so everything that can be *wrong* is covered: when a capture ends, how
 * a partial or failed platform call is handled, whether a bound is enforced, whether resources
 * are released on every path, and whether a chunk survives the PCM round trip.
 *
 * What is NOT covered, and is not claimed: that a real microphone or speaker on a real device
 * behaves this way. The platform-facing factories ([AudioRecordPcmFactory] and
 * [AudioTrackPcmFactory]) construct real `android.media` objects and cannot run here — the
 * stubs throw by design. That device proof stays deferred to rung 27 under ADR-036 D3, exactly
 * as the ladder plans.
 *
 * The last test is the one that guards the OTHER direction: the default rung must bind none of
 * this, and the only way to know is to assert the behaviour rather than read the code.
 */
class AndroidAudioBindingTest {

    private val rate = 16_000
    private val base = 1_000

    // ---------------------------------------------------------------- capture

    /**
     * A `PcmCapture` that produces a fixed number of samples and can be told to fail.
     *
     * The samples it writes are predictable (`base + index`) so the little-endian conversion is
     * checked against known values rather than against itself — a byte-order bug that both the
     * capture and the assertion share would otherwise pass.
     */
    private class FakeCapture(
        private val available: Int,
        override val initialized: Boolean = true,
        private val errorOnReadNumber: Int = -1,
        private val base: Int = 0,
    ) : PcmCapture {
        var started = false
        var stopped = false
        var released = false
        var reads = 0
            private set

        private var produced = 0

        override fun start() {
            started = true
        }

        override fun read(target: ShortArray, offset: Int, count: Int): Int {
            if (errorOnReadNumber >= 0 && reads == errorOnReadNumber) {
                reads++
                return PLATFORM_ERROR
            }
            reads++
            if (produced >= available) return 0
            val n = minOf(count, available - produced)
            for (i in 0 until n) target[offset + i] = (base + produced + i).toShort()
            produced += n
            return n
        }

        override fun stop() {
            stopped = true
        }

        override fun release() {
            released = true
        }

        companion object {
            const val PLATFORM_ERROR = -3
        }
    }

    private fun factoryFor(capture: PcmCapture) = PcmCaptureFactory { capture }

    @Test
    fun `capture returns the interaction's audio as little-endian PCM at the requested rate`() {
        val fake = FakeCapture(available = 6, base = base)
        val provider = AndroidAudioCapture(
            pcm = factoryFor(fake),
            sampleRateHz = rate,
            chunkSamples = 4,
            maxChunks = 10,
        )

        val chunks = provider.capture()

        assertEquals(2, chunks.size, "one full buffer then a short read is two chunks: $chunks")
        assertEquals(rate, chunks[0].sampleRateHz)
        assertContentEquals(shortArrayOf(1000, 1001, 1002, 1003), chunks[0].samples)
        assertContentEquals(shortArrayOf(1004, 1005), chunks[1].samples)
        assertTrue(fake.started, "the recorder must be started")
        assertTrue(fake.stopped && fake.released, "stop and release must both happen")
    }

    @Test
    fun `capture ends when the push-to-talk control is released`() {
        // Ten buffers available, but the driver lets go after the second.
        val fake = FakeCapture(available = 40, base = base)
        var held = 2
        val provider = AndroidAudioCapture(
            pcm = factoryFor(fake),
            sampleRateHz = rate,
            chunkSamples = 4,
            maxChunks = 10,
            keepsCapturing = { held-- > 0 },
        )

        val chunks = provider.capture()

        assertEquals(2, chunks.size, "the release must end the interaction: $chunks")
        assertTrue(fake.released, "a released button must still release the recorder")
    }

    @Test
    fun `capture is bounded even while the control is held`() {
        // §19: raw audio is transient. A capture that ignored its bound would hold unbounded
        // speech in memory, so the bound is asserted rather than assumed from a constant.
        val fake = FakeCapture(available = 100_000, base = base)
        val provider = AndroidAudioCapture(
            pcm = factoryFor(fake),
            sampleRateHz = rate,
            chunkSamples = 4,
            maxChunks = 3,
            keepsCapturing = { true },
        )

        val chunks = provider.capture()

        assertEquals(3, chunks.size, "maxChunks must stop the loop: $chunks")
        assertTrue(fake.released)
    }

    @Test
    fun `a zero read ends the interaction instead of spinning`() {
        val fake = FakeCapture(available = 0)
        val provider = AndroidAudioCapture(pcm = factoryFor(fake), sampleRateHz = rate, chunkSamples = 4)

        assertTrue(provider.capture().isEmpty())
        assertEquals(1, fake.reads, "a zero-length read cannot make progress, so it must not be retried")
    }

    @Test
    fun `a refused device fails closed, releases, and never starts`() {
        val fake = FakeCapture(available = 8, initialized = false)
        val provider = AndroidAudioCapture(pcm = factoryFor(fake), sampleRateHz = rate, chunkSamples = 4)

        val failure = assertFailsWith<AudioCaptureException> { provider.capture() }

        assertTrue(failure.message!!.contains("unavailable"), failure.message!!)
        assertFalse(fake.started, "an uninitialized recorder must not be started")
        assertTrue(fake.released, "an uninitialized recorder still owns resources and must be released")
    }

    @Test
    fun `a platform read error surfaces with its code, and the recorder is still released`() {
        val fake = FakeCapture(available = 40, errorOnReadNumber = 1, base = base)
        val provider = AndroidAudioCapture(
            pcm = factoryFor(fake),
            sampleRateHz = rate,
            chunkSamples = 4,
            maxChunks = 10,
        )

        val failure = assertFailsWith<AudioCaptureException> { provider.capture() }

        // Naming the code is the difference between a diagnosable field report and "capture
        // sometimes fails". -3 is ERROR_INVALID_OPERATION on the real platform.
        assertTrue(
            failure.message!!.contains(FakeCapture.PLATFORM_ERROR.toString()),
            "the platform error code must survive into the message: ${failure.message}",
        )
        assertTrue(fake.stopped && fake.released, "the error path must still stop and release")
    }

    @Test
    fun `constructor arguments are validated`() {
        val fake = FakeCapture(available = 4)
        assertFailsWith<IllegalArgumentException> {
            AndroidAudioCapture(pcm = factoryFor(fake), sampleRateHz = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            AndroidAudioCapture(pcm = factoryFor(fake), chunkSamples = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            AndroidAudioCapture(pcm = factoryFor(fake), maxChunks = 0)
        }
    }

    // --------------------------------------------------------------- playback

    private class FakePlayback(
        override val initialized: Boolean = true,
        private val acceptAtMost: Int = Int.MAX_VALUE,
    ) : PcmPlayback {
        val written = mutableListOf<Short>()
        var played = false
        var stopped = false
        var released = false

        override fun play() {
            played = true
        }

        override fun write(samples: ShortArray, offset: Int, count: Int): Int {
            val accepted = minOf(count, acceptAtMost)
            for (i in 0 until accepted) written += samples[offset + i]
            return accepted
        }

        override fun stop() {
            stopped = true
        }

        override fun release() {
            released = true
        }
    }

    private class PlaybackFactory : PcmPlaybackFactory {
        val opened = mutableListOf<Int>()
        var next: FakePlayback = FakePlayback()

        override fun open(sampleRateHz: Int): PcmPlayback {
            opened += sampleRateHz
            return next
        }
    }

    private fun pcmChunk(samples: ShortArray, rateHz: Int = 16_000): AudioChunk =
        AudioChunk(littleEndian(samples), rateHz)

    private fun littleEndian(samples: ShortArray): ByteArray = ByteArray(samples.size * 2) { index ->
        val sample = samples[index / 2].toInt()
        if (index % 2 == 0) (sample and 0xFF).toByte() else ((sample shr 8) and 0xFF).toByte()
    }

    @Test
    fun `playback resumes a partial write rather than truncating speech`() = runBlocking {
        val factory = PlaybackFactory().apply { next = FakePlayback(acceptAtMost = 2) }
        val speaker = AndroidAudioTrackSpeaker(factory)

        speaker.play(pcmChunk(shortArrayOf(7, 8, 9, 10, 11)))

        assertEquals(listOf<Short>(7, 8, 9, 10, 11), factory.next.written, "a partial write must be resumed")
        assertTrue(factory.next.played)
    }

    @Test
    fun `one track is reused across chunks and reopened only when the rate changes`() = runBlocking {
        val factory = PlaybackFactory()
        val speaker = AndroidAudioTrackSpeaker(factory)

        speaker.play(pcmChunk(shortArrayOf(1, 2)))
        speaker.play(pcmChunk(shortArrayOf(3, 4)))
        assertEquals(1, factory.opened.size, "a track per chunk would chop a continuous reply: ${factory.opened}")

        speaker.play(pcmChunk(shortArrayOf(5, 6), rateHz = 24_000))

        assertEquals(listOf(16_000, 24_000), factory.opened, "a rate change must reopen the track")
    }

    @Test
    fun `a refused playback device fails closed instead of reporting speech that was never audible`() = runBlocking {
        val factory = PlaybackFactory().apply { next = FakePlayback(initialized = false) }
        val speaker = AndroidAudioTrackSpeaker(factory)

        val failure = assertFailsWith<AudioPlaybackException> { speaker.play(pcmChunk(shortArrayOf(1, 2))) }

        assertTrue(failure.message!!.contains("cannot be played"), failure.message!!)
        assertFalse(factory.next.played)
        assertTrue(factory.next.released)
    }

    @Test
    fun `stop is the barge-in hook and is idempotent`() = runBlocking {
        val factory = PlaybackFactory()
        val speaker = AndroidAudioTrackSpeaker(factory)
        speaker.play(pcmChunk(shortArrayOf(1, 2)))

        speaker.stop()
        speaker.stop()

        assertTrue(factory.next.stopped && factory.next.released)
        // Idempotent on purpose: barge-in can arrive before the first chunk was ever played.
        assertEquals(1, factory.opened.size)
    }

    @Test
    fun `a fixture chunk that is not PCM is refused rather than played as noise`() = runBlocking {
        val speaker = AndroidAudioTrackSpeaker(PlaybackFactory())
        // The deterministic fixtures transport TEXT as bytes; those bytes are not samples, and a
        // real speaker must not reinterpret them. `AudioChunk.samples` is the contract that says so.
        val failure = assertFailsWith<IllegalArgumentException> {
            speaker.play(AudioChunk("hello".encodeToByteArray()))
        }

        assertTrue(
            failure.message!!.contains("16-bit PCM"),
            "the refusal must name the actual problem: ${failure.message}",
        )
    }

    // -------------------------------------------------------------- the fan-out

    private class CollectingSpeaker : Speaker {
        val chunks = mutableListOf<AudioChunk>()
        override suspend fun play(chunk: AudioChunk) {
            chunks += chunk
        }
    }

    @Test
    fun `the fan-out plays through every sink, and collapses to one when a sink is absent`() = runBlocking {
        val a = CollectingSpeaker()
        val b = CollectingSpeaker()

        FanOutSpeaker.of(a, b).play(pcmChunk(shortArrayOf(1, 2)))

        assertEquals(1, a.chunks.size)
        assertEquals(1, b.chunks.size, "the real sink must receive the reply too")

        // With no real sink bound, the recording sink is passed through AS ITSELF rather than
        // wrapped: an identity wrapper would change nothing observable but would hide the sink
        // from any caller gating on its type (which the §28 demo does).
        val passthrough = FanOutSpeaker.of(a, null)
        assertTrue(passthrough === a, "an absent real sink must not wrap the recording sink")
    }

    // ------------------------------------------------------- the default rung

    @Test
    fun `the default rung loads no Android audio class and refuses push-to-talk`() = runBlocking {
        val graph = AuroCopilotGraph(
            modelScript = emptyMap(),
            clock = { Instant.parse("2026-09-19T00:00:00Z") },
        )

        // This assertion is load-bearing twice over. It proves push-to-talk fails closed when no
        // capture is bound — and, by RUNNING on a JVM whose classpath has no android.media (the
        // stubs are compile-only), it proves the default rung never touches the Android binding:
        // a `NoClassDefFoundError` here would mean the opt-in had leaked into the default path.
        val failure = assertFailsWith<VoiceSessionException> { graph.voiceSession.pushToTalk() }
        assertTrue(failure.message!!.contains("no capture provider"), failure.message!!)
    }
}
