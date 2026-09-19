package com.aurocopilot.app.engine

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.CancellableSpeaker
import com.aurocopilot.voice.Speaker

/**
 * The slice of `android.media.AudioTrack` this binding uses — the playback mirror of
 * [PcmCapture], and there for the same reason: the part that can be *wrong* (how a chunk is
 * written, whether a partial write is resumed, whether a refused device is reported, whether
 * the track is ever released) is proved on the JVM, and only the platform construction is not.
 */
interface PcmPlayback {

    /** False when the device refused the configuration; the speaker refuses to play on it. */
    val initialized: Boolean

    fun play()

    /**
     * Writes up to [count] samples from [samples] at [offset].
     *
     * @return samples accepted (>= 0), or a negative platform error code.
     */
    fun write(samples: ShortArray, offset: Int, count: Int): Int

    fun stop()

    fun release()
}

/** Opens a playback track for one sample rate. The production implementation is [AudioTrackPcmFactory]. */
fun interface PcmPlaybackFactory {
    fun open(sampleRateHz: Int): PcmPlayback
}

/**
 * Thrown when the device refuses a playback track or reports a write error.
 *
 * Loud on purpose. A `Speaker` that swallowed a failed write would leave the voice session
 * believing it had spoken: `VoiceSession` transitions through SPEAKING and settles on a
 * delivered reply that was never audible, and a driver who heard nothing would be told the car
 * had answered — the response-side twin of claiming success without verification.
 */
class AudioPlaybackException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Real speaker playback behind the `:voice` `[Speaker]` port (rung 25, ADR-041 D2).
 *
 * ## Why one track is reused rather than opened per chunk
 *
 * The `[Speaker]` port is `suspend fun play(chunk: AudioChunk)` — one call per chunk, with no
 * session begin/end. Opening an `AudioTrack` per chunk would put a device open/close between
 * every 100 ms of speech, which is audible as chopping and would make a continuous reply sound
 * like a stutter. So a single streaming track is opened on first use, reused while the sample
 * rate is unchanged, and re-opened only when it changes.
 *
 * That reuse is also what makes rung 26's barge-in possible: cancellation is "stop writing and
 * [stop] the track", not "interrupt a device call", which is why [stop] is public and exists
 * before there is a caller for it. Rung 26 wires it; naming it here keeps the seam from having
 * to be retrofitted into a class that already holds a live track.
 *
 * ## Writes are resumed, not assumed complete
 *
 * A platform `write` may accept fewer samples than it was given. The loop resumes at the offset
 * the device stopped at, because dropping the remainder would truncate speech in a way nothing
 * downstream could detect — the reply would simply be shorter than the one that was synthesized,
 * with every component reporting success.
 *
 * ## What is NOT proved here
 *
 * Audibility on a real device, and the platform's own buffering behaviour. This class is proved
 * on the JVM through [PcmPlayback] doubles; the device rung is rung 27's (ADR-036 D3).
 *
 * @param pcm the playback seam. Required, with no default — see [AndroidAudioCapture]'s note on
 *   why the production factory is a separate class rather than a default argument.
 */
class AndroidAudioTrackSpeaker(
    private val pcm: PcmPlaybackFactory,
) : CancellableSpeaker {

    private var track: PcmPlayback? = null
    private var trackSampleRateHz: Int = -1

    @Synchronized
    private fun trackFor(sampleRateHz: Int): PcmPlayback {
        val existing = track
        if (existing != null && trackSampleRateHz == sampleRateHz) return existing
        // A rate change invalidates the open track: reusing it would resample speech by playing
        // 24kHz audio at 16kHz, which sounds like a different person and is unrecoverable.
        existing?.let {
            runCatching { it.stop() }
            it.release()
            track = null
        }
        val opened = pcm.open(sampleRateHz)
        if (!opened.initialized) {
            runCatching { opened.release() }
            throw AudioPlaybackException(
                "the device refused an AudioTrack for ${sampleRateHz}Hz mono PCM — speech cannot be played " +
                    "on this rung, which must not be reported as speech that was",
            )
        }
        opened.play()
        track = opened
        trackSampleRateHz = sampleRateHz
        return opened
    }

    override suspend fun play(chunk: AudioChunk) {
        // `samples` requires whole 16-bit samples and says so; a fixture chunk that transports
        // text as bytes is deliberately not PCM and must fail here rather than be played as noise.
        val samples = chunk.samples
        if (samples.isEmpty()) return
        val sink = trackFor(chunk.sampleRateHz)
        var written = 0
        while (written < samples.size) {
            val accepted = sink.write(samples, written, samples.size - written)
            if (accepted < 0) {
                throw AudioPlaybackException("AudioTrack.write failed with platform error $accepted")
            }
            // A zero-length accept cannot make progress; looping would spin forever holding the
            // audio path open, so it ends the chunk and the next call resumes.
            if (accepted == 0) break
            written += accepted
        }
    }

    /**
     * Ends playback now and releases the device (rung 26's barge-in hook).
     *
     * Idempotent: calling it with no open track is not an error, because barge-in may arrive at
     * any point in the speech lifecycle including before the first chunk.
     */
    @Synchronized
    fun stop() {
        val open = track ?: return
        track = null
        trackSampleRateHz = -1
        runCatching { open.stop() }
        open.release()
    }

    /**
     * The port-visible barge-in cut (rung 26, ADR-042 D5): [stop] under the port's name, so
     * the session can reach it through [CancellableSpeaker] and a fan-out can cut every sink.
     */
    override fun cancelActive() = stop()
}

/**
 * The production [PcmPlaybackFactory]: a real streaming `android.media.AudioTrack`.
 *
 * `STREAM_MUSIC` is the stream rather than `STREAM_VOICE_CALL` or `STREAM_ACCESSIBILITY`: this
 * is assistant speech in a car, and it should obey the volume the driver already reaches for.
 * An automotive build may later want `USAGE_ASSISTANT` through `AudioAttributes`, which is a
 * routing decision for the device rung, not a correctness one here.
 */
class AudioTrackPcmFactory(
    private val streamType: Int = AudioManager.STREAM_MUSIC,
    private val bufferBytesFor: (Int) -> Int = { sampleRateHz ->
        AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
    },
) : PcmPlaybackFactory {

    override fun open(sampleRateHz: Int): PcmPlayback {
        val minBufferBytes = bufferBytesFor(sampleRateHz)
        require(minBufferBytes > 0) {
            "AudioTrack.getMinBufferSize returned $minBufferBytes for ${sampleRateHz}Hz mono PCM — " +
                "a non-positive buffer size means the configuration is unsupported"
        }
        val audioTrack = AudioTrack(
            streamType,
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBufferBytes * BUFFER_HEADROOM,
            AudioTrack.MODE_STREAM,
        )
        return object : PcmPlayback {
            override val initialized: Boolean = audioTrack.state == AudioTrack.STATE_INITIALIZED
            override fun play() = audioTrack.play()
            override fun write(samples: ShortArray, offset: Int, count: Int): Int =
                audioTrack.write(samples, offset, count)
            override fun stop() = audioTrack.stop()
            override fun release() = audioTrack.release()
        }
    }

    private companion object {
        const val BUFFER_HEADROOM = 2
    }
}

/**
 * Plays through every sink (rung 25, ADR-041 D3).
 *
 * The composition root needed this rather than a substitution: `AudioTrackSpeaker` must play the
 * reply on the device, while `RecordingSpeaker` is what the demo and the voice tests inspect and
 * gate on. Replacing one with the other would either silence the device or break every
 * deterministic test that asserts what was spoken — so both are wired, and the observable
 * behaviour of the deterministic rung is unchanged when no real sink is bound.
 */
class FanOutSpeaker(private val sinks: List<Speaker>) : CancellableSpeaker {

    override suspend fun play(chunk: AudioChunk) {
        sinks.forEach { it.play(chunk) }
    }

    /**
     * Cuts EVERY sink (rung 26, ADR-042 D5): a fan-out that only cancelled the real sink
     * would leave the recording sink's in-flight write running, and one that only
     * "cancelled" the recorder would silently leave the device playing. Sinks that are not
     * cancellable (the fixture) have nothing in flight to cut.
     */
    override fun cancelActive() {
        sinks.forEach { (it as? CancellableSpeaker)?.cancelActive() }
    }

    companion object {
        /** Null-tolerant: a call site with no real sink gets the recording sink alone. */
        fun of(vararg sinks: Speaker?): Speaker {
            val present = sinks.filterNotNull()
            return if (present.size == 1) present.single() else FanOutSpeaker(present)
        }
    }
}
