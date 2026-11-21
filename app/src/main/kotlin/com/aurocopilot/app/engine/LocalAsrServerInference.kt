package com.aurocopilot.app.engine

import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.OnDeviceAsrInference
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * P14 (ADR-061): the [OnDeviceAsrInference] transport — a LOCALLY-run ASR engine reachable
 * over HTTP, the input-half twin of [LlamaServerInference].
 *
 * ## Why HTTP, and why `HttpURLConnection`
 *
 * The binding lives in `:app` for the same reason the SLM's does: provider selection is the
 * composition root's (freeze principle 10), and a core module must not grow an engine import
 * (`SlmEngineBoundaryTest`). The engine itself stays OUTSIDE the repo — a local process the
 * user starts, exactly as llama-server is — so **no dependency set changes and no native
 * library enters the build**. That is the whole reason this is an HTTP transport rather than
 * a JNI binding: a JNI ASR engine would move a production dependency set, which is an ACR.
 *
 * `HttpURLConnection`, not `java.net.http`: the latter is a Java 11 API the Android runtime
 * does not ship (rung 27's measured `NoClassDefFoundError`). Using the transport the API-35
 * image is known to carry means this binding is device-capable by construction, and the
 * same class runs on the JVM gate.
 *
 * ## Protocol
 *
 * `POST {baseUrl}/v1/audio/transcriptions` — the OpenAI-compatible shape llama.cpp's
 * `whisper-server` also exposes, so the two local engines are addressed the same way. One
 * multipart body: a `model` field and a `file` field carrying a mono 16-bit PCM WAV built
 * from the utterance's [AudioChunk]s. The response is parsed for `text`.
 *
 * Fail-closed: connection refused, timeout, HTTP error, non-JSON, or a blank `text` all
 * throw. There is NO remote fallback and no fixture fallback (ADR-005; the provider maps any
 * throw onto a stated [com.aurocopilot.voice.AsrProviderException]).
 *
 * @param baseUrl the local ASR server base URL (default loopback:8084)
 * @param model the model identifier sent in the `model` field (engine-defined; not a
 *   selection — the ASR cell stays `OPEN — MODEL BENCHMARK`, ADR-058)
 */
class LocalAsrServerInference(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val model: String = DEFAULT_MODEL,
    /**
     * ADR-107: the language the driver speaks, as a two-letter code ("en", "ur"), read per utterance
     * and sent as the OpenAI-compatible `language` field — the same rule the platform recognizer
     * follows (it is told ur-PK or en-US). Left to auto-detection, a multilingual engine transcribes
     * Urdu speech in Hindi (Devanagari) script, which no later stage can read. Null sends none.
     */
    private val language: (() -> String?)? = null,
) : OnDeviceAsrInference {

    private val json = Json { ignoreUnknownKeys = true }

    override fun transcribe(chunks: List<AudioChunk>): String {
        if (chunks.isEmpty()) {
            throw IllegalStateException("LocalAsrServerInference: no audio was captured to transcribe")
        }
        val sampleRate = chunks.first().sampleRateHz
        if (chunks.any { it.sampleRateHz != sampleRate }) {
            // A resample would have to be a deliberate, measured choice; silently mixing rates
            // would send the engine a waveform it cannot interpret and report the garbage as
            // the driver's words.
            throw IllegalStateException(
                "LocalAsrServerInference: the utterance mixes sample rates " +
                    "(${chunks.map { it.sampleRateHz }.distinct()}) — refusing to guess a resample",
            )
        }
        val wav = pcm16MonoWav(chunks, sampleRate)
        val boundary = "----aurocopilot-asr-" + System.nanoTime()
        // ADR-147: the same encoder window the in-app engine uses, so a server measurement (CI's asr_scan, the
        // spoken-corpus eval) measures what the app runs. whisper's window is defined on 16 kHz audio only.
        val audioContext = if (sampleRate == WHISPER_RATE_HZ) {
            InProcessWhisperInference.whisperAudioContext(chunks.sumOf { it.bytes.size } / 2)
        } else {
            null
        }
        val body = multipartBody(boundary, wav, language?.invoke(), audioContext)

        val connection = (URI(baseUrl.trimEnd('/') + TRANSCRIPTIONS_PATH).toURL()
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setFixedLengthStreamingMode(body.size)
        }

        val responseText: String = try {
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalStateException(
                    "LocalAsrServerInference: ASR server responded HTTP $code at $baseUrl",
                )
            }
            connection.inputStream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
        } catch (failure: IllegalStateException) {
            throw failure
        } catch (failure: Exception) {
            throw IllegalStateException(
                "LocalAsrServerInference: ASR engine unreachable at $baseUrl: " +
                    "${failure::class.simpleName}: ${failure.message}",
                failure,
            )
        }

        val decoded = try {
            json.decodeFromString<TranscriptionResponse>(responseText)
        } catch (failure: Exception) {
            throw IllegalStateException(
                "LocalAsrServerInference: ASR response was not a parseable transcription: " +
                    "${failure::class.simpleName}: ${failure.message?.take(200)}",
                failure,
            )
        }
        return decoded.text?.let(::withoutNonSpeechMarkers)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException(
                "LocalAsrServerInference: ASR response carried no non-blank text",
            )
    }

    /**
     * The transcript without the engine's non-speech markers. whisper.cpp writes what it heard that
     * was NOT speech as bracketed upper-case tags ("[BLANK_AUDIO]", "[MUSIC]", "[NOISE]"); passed on,
     * a noise-only capture would become a turn whose "utterance" is the tag. Only that closed shape is
     * removed — ordinary words, brackets around lower-case text and numbers are kept — and a transcript
     * that was nothing but markers is blank, which this transport reports as a stated failure.
     */
    internal fun withoutNonSpeechMarkers(text: String): String =
        com.aurocopilot.app.engine.withoutNonSpeechMarkers(text)

    /** The OpenAI-compatible transcription response subset this transport consumes. */
    @Serializable
    data class TranscriptionResponse(val text: String? = null)

    internal fun multipartBody(boundary: String, wav: ByteArray, language: String? = null, audioContext: Int? = null): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(value: String) = out.write(value.toByteArray(StandardCharsets.UTF_8))
        text("--$boundary\r\n")
        text("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
        text(model)
        if (!language.isNullOrBlank()) {
            text("\r\n--$boundary\r\n")
            text("Content-Disposition: form-data; name=\"language\"\r\n\r\n")
            text(language)
        }
        // ADR-147: whisper-server reads `audio_ctx` per request; absent, it encodes a full 30 s window.
        if (audioContext != null && audioContext > 0) {
            text("\r\n--$boundary\r\n")
            text("Content-Disposition: form-data; name=\"audio_ctx\"\r\n\r\n")
            text(audioContext.toString())
        }
        text("\r\n--$boundary\r\n")
        text("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n")
        text("Content-Type: audio/wav\r\n\r\n")
        out.write(wav)
        text("\r\n--$boundary--\r\n")
        return out.toByteArray()
    }

    /**
     * A canonical mono 16-bit little-endian PCM WAV ([AudioChunk]s already carry signed
     * 16-bit LE samples, so the payload is their bytes verbatim), with a RIFF header the
     * engine can trust rather than one it has to sniff.
     */
    private fun pcm16MonoWav(chunks: List<AudioChunk>, sampleRate: Int): ByteArray {
        val pcm = chunks.flatMap { it.bytes.toList() }.toByteArray()
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val out = ByteArrayOutputStream(44 + pcm.size)
        fun ascii(value: String) = out.write(value.toByteArray(StandardCharsets.US_ASCII))
        fun le32(value: Int) = out.write(
            byteArrayOf(
                (value and 0xFF).toByte(),
                ((value shr 8) and 0xFF).toByte(),
                ((value shr 16) and 0xFF).toByte(),
                ((value shr 24) and 0xFF).toByte(),
            ),
        )
        fun le16(value: Int) = out.write(
            byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte()),
        )
        ascii("RIFF")
        le32(36 + pcm.size)
        ascii("WAVE")
        ascii("fmt ")
        le32(16)
        le16(1) // PCM
        le16(channels)
        le32(sampleRate)
        le32(byteRate)
        le16(blockAlign)
        le16(bitsPerSample)
        ascii("data")
        le32(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    companion object {
        /**
         * Loopback by default. The boundary guard over `:app` main sources permits only
         * loopback / localhost / 0.0.0.0 URLs (ADR-005: the runtime is fully local, with no
         * remote fallback), and this default is the one the guard's regex exists to keep.
         */
        const val DEFAULT_BASE_URL: String = "http://127.0.0.1:8084"

        const val TRANSCRIPTIONS_PATH: String = "/v1/audio/transcriptions"

        /** Engine-defined label; the repo selects no ASR model (ADR-058). */
        const val DEFAULT_MODEL: String = "local-asr"

        const val CONNECT_TIMEOUT_MS: Int = 5_000

        /** whisper's only sample rate; the encoder window (ADR-147) is defined on it. */
        const val WHISPER_RATE_HZ: Int = 16_000

        /** A cabin utterance is short; a bounded read is a fail-closed read. */
        const val READ_TIMEOUT_MS: Int = 60_000

        /** A bracketed upper-case non-speech tag: "[BLANK_AUDIO]", "[MUSIC]", "[ NOISE ]". */
    }
}
