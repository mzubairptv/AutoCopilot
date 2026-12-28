package com.aurocopilot.app.engine

import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.OnDeviceAsrInference
import java.nio.file.Files
import java.nio.file.Path

/**
 * ACR-H6 (ADR-140): the IN-PROCESS speech recognizer: whisper.cpp linked into the APK and called over JNI, with a side-loaded
 * model. It gives voice to the devices the platform recognizer cannot serve: Android 10 to 12, and any head unit with no on-device
 * recognizer. No server, no INTERNET permission, and no audio leaves the app.
 *
 * The model is the owner's round 4 fine-tune of whisper small-q5_1 (ADR-160). It is side-loaded beside the language model and never ships in the APK.
 *
 * ## Fail-closed
 *
 * An absent model file, an absent native library, too little free memory, a load failure, audio it cannot interpret, a C++ exception
 * in the engine (the bridge catches them all), and a blank transcript each THROW, and the provider maps that onto a stated ASR
 * failure: "the engine could not hear" and "the driver said nothing" must not be the same outcome. There is no fall-back to any
 * other recognizer. One limit: ggml's own hard aborts (`GGML_ABORT`, `WHISPER_ASSERT`) end the process and no JNI code can catch them.
 *
 * Loading is lazy and happens once. A memory refusal is not recorded as a failed load, because free memory changes.
 */
class InProcessWhisperInference(
    private val modelPath: Path,
    /** The driver's language as a two-letter code, read per utterance, as the server binding is told it (ADR-107). */
    private val language: (() -> String?)? = null,
    private val threads: Int = defaultThreads(),
    private val native: NativeWhisperEngine = NativeWhisperEngine.Jni,
    /** Asked before each load attempt. Null loads without asking, as measurements must. */
    private val memoryProbe: (() -> DeviceMemory)? = null,
) : OnDeviceAsrInference, AutoCloseable {

    @Volatile private var handle: Long = 0
    @Volatile private var loadFailure: String? = null
    @Volatile private var closed = false

    @Synchronized
    override fun transcribe(chunks: List<AudioChunk>): String {
        check(chunks.isNotEmpty()) { "InProcessWhisperInference: no audio was captured to transcribe" }
        // whisper takes 16 kHz only. A resample would have to be a deliberate, measured choice.
        val rates = chunks.map { it.sampleRateHz }.distinct()
        check(rates == listOf(REQUIRED_SAMPLE_RATE_HZ)) { "InProcessWhisperInference: expected 16 kHz audio, got $rates" }
        val samples = pcm16ToFloat(chunks)
        val engine = loadedHandle()
        // ADR-147: the encoder's window fits the utterance (whisper's default is always 30 s of audio).
        val bytes = native.transcribe(engine, samples, language?.invoke(), threads, whisperAudioContext(samples.size))
        // ADR-140 (guardian M1): as the server binding does, so noise is never a turn whose words are "[BLANK_AUDIO]".
        val text = bytes?.toString(Charsets.UTF_8)?.let(::withoutNonSpeechMarkers)
        check(!text.isNullOrBlank()) { "InProcessWhisperInference: the engine produced no transcript" }
        return text
    }

    private fun loadedHandle(): Long {
        check(!closed) { "InProcessWhisperInference used after close()" }
        if (handle != 0L) return handle
        loadFailure?.let { throw IllegalStateException("speech model failed to load earlier: $it") }
        // The file name only: the absolute path names the app's private directory (§22).
        check(Files.isRegularFile(modelPath)) { "speech model file absent: ${modelPath.fileName}" }
        check(native.isAvailable()) { "speech engine library not packaged in this build" }
        check(memoryAllowsLoading()) { "not enough free memory to load ${modelPath.fileName}" }
        val loaded = native.load(modelPath.toString())
        if (loaded == 0L) {
            loadFailure = "speech model could not be loaded (${modelPath.fileName})"
            throw IllegalStateException(loadFailure)
        }
        handle = loaded
        return loaded
    }

    private fun memoryAllowsLoading(): Boolean {
        val probe = memoryProbe ?: return true
        return try {
            ModelMemoryBudget.fits(Files.size(modelPath), probe(), ENGINE_OVERHEAD_BYTES)
        } catch (_: RuntimeException) {
            false
        } catch (_: java.io.IOException) {
            false
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (handle != 0L) runCatching { native.free(handle) }
        handle = 0
    }

    companion object {
        /**
         * ADR-160's choice. A bare name, resolved under the app's models directory. Another file, such as the stock
         * `ggml-small-q5_1.bin`, is used only when the build names it (`-Paaos.asrModelFile`).
         */
        const val MODEL_FILE_NAME: String = "ggml-small-urdu-cs-round4-q5_1.bin"

        const val REQUIRED_SAMPLE_RATE_HZ: Int = 16_000

        /**
         * On top of the file. whisper-server held 423 MiB of RSS over this 181 MiB file on the runner (ADR-138), about 242 MiB,
         * rounded up. That is the server on a runner, not this engine on a head unit, and a device figure should replace it.
         */
        const val ENGINE_OVERHEAD_BYTES: Long = 300L * 1024 * 1024

        private fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

        /**
         * ADR-147: the encoder window, in whisper's 20 ms frames, for an utterance of [sampleCount] 16 kHz samples. Whisper
         * encodes a full 30 s (1500 frames) by default even for a 2 s command; measured on this project's host with the
         * owner's recordings, small-q5_1 took a median 9.4 s at 1500 frames and 1.4 s at 512, with no fewer sentences
         * heard (hand-scored, approximate; one speaker; host x86, not a head unit). Below 512 frames (10 s) whisper began
         * repeating phrases (small: "I put the bike on the bike"), so 512 is the floor. The window is the utterance plus
         * [AUDIO_CTX_MARGIN_FRAMES], never below [AUDIO_CTX_MIN_FRAMES] and never above [AUDIO_CTX_MAX_FRAMES]: it covers the
         * audio up to 30 s (the margin is silence; the mel past the audio is zero-padded), and beyond 30 s it is whisper's
         * own default. The native side falls back to the default for a model whose own window is smaller.
         */
        internal fun whisperAudioContext(sampleCount: Int): Int {
            val frames = (sampleCount + SAMPLES_PER_FRAME - 1) / SAMPLES_PER_FRAME
            return (frames + AUDIO_CTX_MARGIN_FRAMES).coerceIn(AUDIO_CTX_MIN_FRAMES, AUDIO_CTX_MAX_FRAMES)
        }

        /** 16 kHz audio, 50 encoder frames a second. */
        internal const val SAMPLES_PER_FRAME: Int = 320
        internal const val AUDIO_CTX_MARGIN_FRAMES: Int = 64
        internal const val AUDIO_CTX_MIN_FRAMES: Int = 512
        internal const val AUDIO_CTX_MAX_FRAMES: Int = 1500

        /** Signed 16-bit little-endian to [-1, 1), as whisper expects. Half a sample means the audio is not what it claims. */
        internal fun pcm16ToFloat(chunks: List<AudioChunk>): FloatArray {
            val total = chunks.sumOf { it.bytes.size }
            check(total % 2 == 0) { "InProcessWhisperInference: audio is not whole 16-bit samples ($total bytes)" }
            val out = FloatArray(total / 2)
            var index = 0
            var low = 0
            var haveLow = false
            for (chunk in chunks) {
                for (byte in chunk.bytes) {
                    if (!haveLow) {
                        low = byte.toInt() and 0xFF
                        haveLow = true
                    } else {
                        out[index++] = ((byte.toInt() shl 8) or low).toShort() / 32768f
                        haveLow = false
                    }
                }
            }
            return out
        }
    }
}

/** The native seam, an interface so the JVM tests can drive the fail-closed logic. [Jni] is `libaurocopilot_asr.so`. */
interface NativeWhisperEngine {
    fun isAvailable(): Boolean
    fun load(modelPath: String): Long
    /** [audioContext]: the encoder window in 20 ms frames (ADR-147); 0 keeps whisper's 30 s default. */
    fun transcribe(handle: Long, samples: FloatArray, language: String?, threads: Int, audioContext: Int): ByteArray?
    fun free(handle: Long)

    /** The JNI binding. The library is loaded once, lazily; its absence is a state, not a crash. */
    object Jni : NativeWhisperEngine {
        private const val LIBRARY = "aurocopilot_asr"

        private val loaded: Boolean by lazy {
            try {
                System.loadLibrary(LIBRARY)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        override fun isAvailable(): Boolean = loaded

        override fun load(modelPath: String): Long = linked { nativeLoad(modelPath) }

        override fun transcribe(handle: Long, samples: FloatArray, language: String?, threads: Int, audioContext: Int): ByteArray? =
            linked { nativeTranscribe(handle, samples, language, threads, audioContext) }

        override fun free(handle: Long) = linked { nativeFree(handle) }

        // A LinkageError is an Error, which the provider's catch (Exception) would not catch.
        private inline fun <T> linked(call: () -> T): T = try {
            call()
        } catch (e: LinkageError) {
            throw IllegalStateException("speech engine library does not match this build: ${e.javaClass.simpleName}")
        }

        @JvmStatic private external fun nativeLoad(modelPath: String): Long

        @JvmStatic private external fun nativeTranscribe(handle: Long, samples: FloatArray, language: String?, threads: Int, audioContext: Int): ByteArray?

        @JvmStatic private external fun nativeFree(handle: Long)
    }
}
