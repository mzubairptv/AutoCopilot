package com.aurocopilot.voice

/**
 * ADR-150: a wake-word engine that listens to a CONTINUOUS stream, the shape of sherpa-onnx's keyword spotter. Phase 0.3
 * §2.1's optional wake-word provider; [WakeWordDetector] stays the batch seam the session's WAKE_WORD trigger uses.
 *
 * Fully offline by contract: an implementation reads only files already on the device and never opens a network
 * connection (the product's offline rule, ADR-005).
 */
interface StreamingWakeWordEngine : AutoCloseable {
    /** Feeds 16 kHz mono samples in [-1, 1). Returns the spotted keyword's label, or null when none was spotted. */
    fun accept(samples: FloatArray): String?

    /** Forgets everything heard so far: after a wake, and whenever listening pauses. */
    fun reset()
}

/**
 * ADR-150: decides when a heard wake word counts. Pure and JVM-tested; the microphone loop and the engine are bound by
 * the composition root.
 *
 * - It listens only while [feed]'s `canListen` is true. The caller passes false during a turn, a pending confirmation,
 *   a hands-free conversation or a press of the mic, so the driver's command is never fed to it; the engine is reset
 *   when listening pauses, so a phrase split across a pause cannot complete. A spoken reply that outlives its turn (a
 *   push-to-talk turn ends before its reply has finished playing) can still be heard; the cooldown and the engine's
 *   own threshold are the guard there, unmeasured (ADR-150).
 * - After a wake it ignores audio for [cooldownMs], so one "Hey Copilot" wakes the app once.
 * - Audio that is not 16 kHz is refused, never resampled silently (the engine's model is 16 kHz).
 *
 * A wake only STARTS listening for a request: the request then runs the same voice turn as the mic button, with the same
 * confirmation, policy and verification. A wake word can never change anything in the car by itself.
 */
class WakeWordListener(
    private val engine: StreamingWakeWordEngine,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {

    init {
        require(cooldownMs >= 0) { "WakeWordListener.cooldownMs must not be negative, was: $cooldownMs" }
    }

    private var listening = false
    private var lastWakeAt: Long? = null

    /** The label of the last wake, for the status line and the log; null before the first. */
    var lastKeyword: String? = null
        private set

    /** Feeds one captured chunk. True exactly when this chunk completed a wake word that counts. */
    fun feed(chunk: AudioChunk, canListen: Boolean): Boolean {
        if (!canListen) {
            if (listening) engine.reset()
            listening = false
            return false
        }
        require(chunk.sampleRateHz == AudioChunk.DEFAULT_SAMPLE_RATE_HZ) {
            "WakeWordListener: expected ${AudioChunk.DEFAULT_SAMPLE_RATE_HZ} Hz audio, got ${chunk.sampleRateHz}"
        }
        listening = true
        val now = clock()
        val since = lastWakeAt?.let { now - it }
        if (since != null && since < cooldownMs) return false
        val keyword = engine.accept(toFloats(chunk.bytes)) ?: return false
        engine.reset()
        lastWakeAt = now
        lastKeyword = keyword
        return true
    }

    override fun close() = engine.close()

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 2_000

        /** Signed 16-bit little-endian PCM to [-1, 1). A half sample means the audio is not what it claims. */
        fun toFloats(bytes: ByteArray): FloatArray {
            require(bytes.size % 2 == 0) { "WakeWordListener: audio is not whole 16-bit samples (${bytes.size} bytes)" }
            return FloatArray(bytes.size / 2) { i ->
                val low = bytes[2 * i].toInt() and 0xFF
                val high = bytes[2 * i + 1].toInt()
                ((high shl 8) or low).toShort() / 32768f
            }
        }
    }
}
