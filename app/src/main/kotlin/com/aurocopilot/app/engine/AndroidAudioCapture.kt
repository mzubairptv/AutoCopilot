package com.aurocopilot.app.engine

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.aurocopilot.voice.AudioCaptureProvider
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.SpeechEndpointer

/**
 * The slice of `android.media.AudioRecord` this binding actually uses (rung 25, ADR-041).
 *
 * It exists so the capture LOOP can be proved on a plain JVM. Everything interesting about push
 * to talk — when a capture ends, how a short read is handled, how a bound is enforced, what
 * happens when the device reports an error, whether the recorder is always released — is loop
 * logic, and none of it needs a microphone to be wrong. Narrowing the platform surface to this
 * interface is what lets `:app`'s tests drive those paths deterministically, the same way
 * `:vehicle-integration` drives the `CarPropertyManager` path through doubles.
 */
interface PcmCapture {

    /** False when the device refused the configuration; [AndroidAudioCapture] refuses to start on it. */
    val initialized: Boolean

    fun start()

    /**
     * Reads up to [count] 16-bit samples into [target] at [offset].
     *
     * @return samples read (>= 0), or a negative platform error code. A short read means the
     *   stream ended; that is a signal, not a failure.
     */
    fun read(target: ShortArray, offset: Int, count: Int): Int

    fun stop()

    fun release()
}

/**
 * Opens a capture for one push-to-talk interaction. The production implementation
 * ([AudioRecordPcmFactory]) is the only class in this file that names `android.media`.
 */
fun interface PcmCaptureFactory {
    fun open(sampleRateHz: Int): PcmCapture
}

/**
 * Thrown when the platform refuses capture or reports an error mid-read.
 *
 * Distinct from an empty result on purpose: "the driver said nothing" and "the microphone was
 * unavailable" produce the same `List<AudioChunk>` and must not produce the same outcome. A
 * turn that silently treats a failed capture as silence would answer a driver who was never
 * heard, which is the failure class this platform refuses everywhere else.
 */
class AudioCaptureException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Real push-to-talk capture behind the `:voice` `AudioCaptureProvider` port (rung 25, ADR-041 D2).
 *
 * ## What it does
 *
 * Opens the microphone, reads 16-bit mono PCM in fixed-size buffers, and returns the chunks of
 * ONE interaction. The interaction ends when the caller's `keepsCapturing` reports that the
 * control is no longer held, when the device ends the stream (a short read), or when the
 * configured bound is reached.
 *
 * The bound is not optional. Phase 0.5 §19 makes raw audio transient with persistence OFF by
 * default, and a capture that could grow without limit would hold an unbounded amount of the
 * driver's speech in memory — a transient buffer that is large enough stops being transient in
 * any sense that matters.
 *
 * ## Threading, stated rather than assumed
 *
 * [capture] is a BLOCKING call: it must not be invoked on the main thread. The port is not
 * `suspend` because `:voice` pinned it that way (ADR-006) and widening a pinned port to change
 * its dispatch is not this rung's business; `VoiceSession.pushToTalk` is `suspend` and leaves
 * the dispatcher to the caller, which is the composition root's decision, not this class's.
 *
 * ## What is NOT proved here
 *
 * That a real microphone on a real device produces these samples. This class is proved on the
 * JVM through [PcmCapture] doubles — chunking, the stop conditions, the bound, error
 * propagation and release are all covered, and the platform-facing factory is a thin,
 * untested-here adapter whose device behaviour rung 27 must discharge (ADR-036 D3's deferral,
 * unchanged by this rung).
 *
 * @param pcm the capture seam. Required, with no default: the production factory is a separate
 *   class precisely so a test can never reach a stub by omitting an argument.
 * @param keepsCapturing the push-to-talk control's state, sampled once per read. In production
 *   this reads the UI's button state; the lambda is what makes "the driver released the button"
 *   a testable event instead of a thread to join.
 */
class AndroidAudioCapture(
    private val pcm: PcmCaptureFactory,
    private val sampleRateHz: Int = AudioChunk.DEFAULT_SAMPLE_RATE_HZ,
    private val chunkSamples: Int = DEFAULT_CHUNK_SAMPLES,
    private val maxChunks: Int = DEFAULT_MAX_CHUNKS,
    private val keepsCapturing: () -> Boolean = { true },
    /**
     * ADR-105: a fresh [SpeechEndpointer] per capture ends it when the driver stops talking (or
     * never starts) instead of at the 30 s bound. Null keeps the bound-only behaviour.
     */
    private val endpointer: (() -> SpeechEndpointer)? = null,
    /** ADR-105: called once when the recorder stops, so a surface can say "thinking" instead of "listening". */
    private val onCaptureEnded: () -> Unit = {},
) : AudioCaptureProvider {

    init {
        require(sampleRateHz > 0) { "AndroidAudioCapture.sampleRateHz must be positive, was: $sampleRateHz" }
        require(chunkSamples > 0) { "AndroidAudioCapture.chunkSamples must be positive, was: $chunkSamples" }
        require(maxChunks > 0) { "AndroidAudioCapture.maxChunks must be positive, was: $maxChunks" }
    }

    override fun capture(): List<AudioChunk> {
        val recorder = pcm.open(sampleRateHz)
        if (!recorder.initialized) {
            // Release before throwing: an uninitialized recorder still owns platform resources,
            // and leaking them on the error path is how a retry stops working.
            runCatching { recorder.release() }
            throw AudioCaptureException(
                "the device refused an AudioRecord for ${sampleRateHz}Hz mono PCM — capture is unavailable, " +
                    "which is not the same as silence",
            )
        }
        val chunks = ArrayList<AudioChunk>()
        val buffer = ShortArray(chunkSamples)
        val endOfSpeech = endpointer?.invoke()
        try {
            recorder.start()
            while (chunks.size < maxChunks && keepsCapturing()) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read < 0) {
                    throw AudioCaptureException("AudioRecord.read failed with platform error $read mid-interaction")
                }
                if (read == 0) break
                val chunk = AudioChunk(buffer.littleEndianPcm(read), sampleRateHz)
                chunks += chunk
                // A short read is the device saying the stream ended — the interaction is over,
                // and asking again would block until the bound is hit.
                if (read < buffer.size) break
                if (endOfSpeech != null && endOfSpeech.accept(chunk) != SpeechEndpointer.Decision.CONTINUE) break
            }
        } catch (t: Throwable) {
            // Stop is best-effort (a device that errored on read may also error on stop); the
            // original failure is what the caller must see, never a cleanup error replacing it.
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { onCaptureEnded() }
            throw t
        }
        runCatching { recorder.stop() }
        recorder.release()
        runCatching { onCaptureEnded() }
        return chunks
    }

    companion object {
        /** 100 ms at 16 kHz — short enough that the loop checks the button ten times a second. */
        const val DEFAULT_CHUNK_SAMPLES: Int = 1_600

        /** 30 s at 16 kHz in 100 ms chunks: the bound §19's "transient" requires. */
        const val DEFAULT_MAX_CHUNKS: Int = 300
    }
}

/**
 * The production [PcmCaptureFactory]: a real `android.media.AudioRecord`.
 *
 * The only class here that names `android.media`, and deliberately the smallest: it computes a
 * buffer size, constructs the platform recorder, and adapts the four calls the loop makes.
 * Everything that could be *wrong* rather than merely *platform-specific* lives in
 * [AndroidAudioCapture] where it is testable.
 *
 * `VOICE_RECOGNITION` is the default source rather than `MIC`: this audio's only consumer is an
 * ASR engine, and that source is the one the platform tunes for it. `VOICE_COMMUNICATION` is
 * deliberately not used — its echo cancellation is for two-way calls and it attenuates exactly
 * the single-speaker turn this car assistant needs to hear.
 */
class AudioRecordPcmFactory(
    private val audioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION,
    private val bufferBytesFor: (Int) -> Int = { sampleRateHz ->
        AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
    },
) : PcmCaptureFactory {

    override fun open(sampleRateHz: Int): PcmCapture {
        val minBufferBytes = bufferBytesFor(sampleRateHz)
        require(minBufferBytes > 0) {
            "AudioRecord.getMinBufferSize returned $minBufferBytes for ${sampleRateHz}Hz mono PCM — " +
                "a non-positive buffer size means the configuration is unsupported, not that a small buffer will do"
        }
        val record = AudioRecord(
            audioSource,
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            // Double the platform minimum: a buffer that is exactly at the limit underruns on the
            // first scheduling hiccup, and an underrun is a dropped span of the driver's speech.
            minBufferBytes * BUFFER_HEADROOM,
        )
        return object : PcmCapture {
            override val initialized: Boolean = record.state == AudioRecord.STATE_INITIALIZED
            override fun start() = record.startRecording()
            override fun read(target: ShortArray, offset: Int, count: Int): Int =
                record.read(target, offset, count)
            override fun stop() = record.stop()
            override fun release() = record.release()
        }
    }

    private companion object {
        const val BUFFER_HEADROOM = 2
    }
}

/**
 * `count` samples from [this] as signed 16-bit LITTLE-ENDIAN bytes — the byte layout
 * `AudioChunk` documents as its contract with the capture layer, and the one real PCM uses.
 *
 * Only the low byte of each sample is taken from the high half: the buffer is reused across
 * reads, so reading beyond [count] would splice stale samples from the previous read onto the
 * end of this one — audio that was never captured, presented as if it were.
 */
internal fun ShortArray.littleEndianPcm(count: Int): ByteArray {
    require(count <= size) { "littleEndianPcm count $count exceeds buffer size $size" }
    return ByteArray(count * 2) { index ->
        val sample = this[index / 2].toInt()
        if (index % 2 == 0) (sample and 0xFF).toByte() else ((sample shr 8) and 0xFF).toByte()
    }
}
