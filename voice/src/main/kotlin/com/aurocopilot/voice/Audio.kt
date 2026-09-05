package com.aurocopilot.voice

/**
 * One raw audio buffer. `bytes` are signed 16-bit little-endian PCM samples at
 * [sampleRateHz]. Not a spec §0 wire-boundary object (the provider boundary is L2-internal),
 * so it carries no schemaVersion — its byte layout IS the contract with the (future)
 * capture/codec layer, exactly as real PCM would cross into a sherpa-onnx-class engine.
 */
data class AudioChunk(
    val bytes: ByteArray,
    val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
) {
    init {
        require(sampleRateHz > 0) { "AudioChunk.sampleRateHz must be positive" }
    }

    /**
     * Signed 16-bit little-endian sample values (-32768..32767). The BYTES of a real PCM
     * capture are always whole 16-bit samples; the deterministic fixtures transport text as
     * bytes instead and never touch this accessor. Odd-length buffers therefore fail here,
     * not at construction (a fixture channel is not required to be PCM-shaped).
     */
    val samples: ShortArray
        get() {
            require(bytes.size % 2 == 0) {
                "AudioChunk.samples requires whole 16-bit PCM samples, got ${bytes.size} bytes"
            }
            return ShortArray(bytes.size / 2) { i ->
                ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
            }
        }

    override fun equals(other: Any?): Boolean =
        other is AudioChunk && bytes.contentEquals(other.bytes) && sampleRateHz == other.sampleRateHz

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + sampleRateHz

    override fun toString(): String = "AudioChunk(samples=${bytes.size / 2}, rate=$sampleRateHz)"

    companion object {
        /** AAOS emulator / phone-default capture rate (design constant, not a frozen choice). */
        const val DEFAULT_SAMPLE_RATE_HZ: Int = 16_000
    }
}

/**
 * Opaque handle for one ASR session (contract spec §12 `startSession() : AsrSessionHandle`).
 * The spec pins the shape of the session methods but not the handle's internals — a handle
 * is deliberately opaque so the provider owns its session state (engine-side buffers, etc.).
 */
interface AsrSessionHandle
