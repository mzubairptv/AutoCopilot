package com.aurocopilot.app.engine

import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.WakeWordListener

/**
 * ADR-150: the microphone loop that listens for the wake word while the app is in front and idle.
 *
 * [run] is BLOCKING (call it off the main thread). It opens the microphone, reads 100 ms chunks and feeds them to the
 * [listener] until one of three things happens:
 * - the wake word is heard: the recorder is STOPPED AND RELEASED FIRST, and only then is [Outcome.WOKE] returned, so
 *   the voice turn that follows can open the microphone itself (most devices allow one capture at a time);
 * - [keepListening] turns false (the app left the foreground, the switch was turned off), or [canListen] turns false
 *   (a turn, a reply being answered, a confirmation, a mic press): [Outcome.STOPPED], with the recorder released, so
 *   push-to-talk, the guaranteed path, never has to share the microphone (guardian, ADR-150 F1);
 * - the platform refuses or fails the capture: [Outcome.Failed], stated, never treated as silence.
 *
 * Audio is never stored: each chunk is dropped after the listener has seen it (Phase 0.5 §19, raw audio transient).
 */
class WakeWordLoop(
    private val pcm: PcmCaptureFactory,
    private val listener: WakeWordListener,
    private val chunkSamples: Int = DEFAULT_CHUNK_SAMPLES,
) {
    init {
        require(chunkSamples > 0) { "WakeWordLoop.chunkSamples must be positive, was: $chunkSamples" }
    }

    sealed interface Outcome {
        data object WOKE : Outcome
        data object STOPPED : Outcome
        data class Failed(val reason: String) : Outcome
    }

    fun run(keepListening: () -> Boolean, canListen: () -> Boolean): Outcome {
        // Guardian re-audit: checked BEFORE the microphone opens, so a press that began a capture while the engine was
        // loading is never joined by a second recorder, not even for one chunk.
        if (!keepListening() || !canListen()) return Outcome.STOPPED
        val recorder = pcm.open(AudioChunk.DEFAULT_SAMPLE_RATE_HZ)
        if (!recorder.initialized) {
            runCatching { recorder.release() }
            return Outcome.Failed("the microphone could not be opened for the wake word")
        }
        var stopped = false
        fun close() {
            if (stopped) return
            stopped = true
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        try {
            recorder.start()
            val buffer = ShortArray(chunkSamples)
            while (keepListening()) {
                if (!canListen()) return Outcome.STOPPED
                val read = recorder.read(buffer, 0, chunkSamples)
                if (read < 0) return Outcome.Failed("the microphone reported error $read while listening for the wake word")
                if (read == 0) continue
                val bytes = ByteArray(read * 2)
                for (i in 0 until read) {
                    val s = buffer[i].toInt()
                    bytes[2 * i] = (s and 0xFF).toByte()
                    bytes[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
                }
                // Idle was checked before this read; the next read checks again, so a busy app stops it within one chunk.
                if (listener.feed(AudioChunk(bytes), canListen = true)) {
                    close()
                    return Outcome.WOKE
                }
            }
            return Outcome.STOPPED
        } catch (e: RuntimeException) {
            return Outcome.Failed("the wake-word listener stopped: ${e.javaClass.simpleName}")
        } finally {
            close()
        }
    }

    companion object {
        /** 100 ms at 16 kHz. */
        const val DEFAULT_CHUNK_SAMPLES: Int = 1_600
    }
}

/**
 * ADR-150: the shell's view of a keyword spotter. It lives in `:app` so the shell binds an engine without a new module
 * edge to `:voice`; [WakeWordService] adapts it to the `:voice` listener.
 */
interface KeywordSpotterEngine : AutoCloseable {
    /** 16 kHz mono samples in [-1, 1); the spotted keyword's label, or null. */
    fun accept(samples: FloatArray): String?
    fun reset()
}

/** ADR-150: one engine, its listener and the microphone loop, as the shell uses them. */
class WakeWordService(
    engine: KeywordSpotterEngine,
    pcm: PcmCaptureFactory = AudioRecordPcmFactory(),
) : AutoCloseable {
    private val listener = com.aurocopilot.voice.WakeWordListener(
        object : com.aurocopilot.voice.StreamingWakeWordEngine {
            override fun accept(samples: FloatArray): String? = engine.accept(samples)
            override fun reset() = engine.reset()
            override fun close() = engine.close()
        },
    )
    private val loop = WakeWordLoop(pcm, listener)

    /** Blocking; see [WakeWordLoop.run]. */
    fun run(keepListening: () -> Boolean, canListen: () -> Boolean): WakeWordLoop.Outcome = loop.run(keepListening, canListen)

    override fun close() = listener.close()
}
