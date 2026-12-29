package com.aurocopilot.app.engine

import com.aurocopilot.agent.slm.EnvelopeShape
import com.aurocopilot.agent.slm.OnDeviceStreamingInference
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Rung 26 (ADR-042 D2): the [OnDeviceStreamingInference] binding — the streaming mirror of
 * [LlamaServerInference], against the SAME locally-started llama.cpp `llama-server` and the
 * SAME deterministic controls (bound model, fixed preamble, greedy sampling, schema, token
 * cap). The one difference is `"stream": true`, consumed as an SSE line stream.
 *
 * Why a separate class rather than a mode on [LlamaServerInference]: the two transports
 * fail differently. A non-streamed call fails before any output exists; a streamed call can
 * fail AFTER partial output, which is exactly the shape a partial-success wording bug feeds
 * on. Keeping them apart means each class states its own failure contract, and the
 * non-streamed path — the one every deterministic gate runs on — is untouched.
 *
 * Cancellation contract (the seam's, ADR-042 D2): the collector cancels the flow and the
 * engine stops. Two mechanisms make that real on a blocking transport:
 *  - `ensureActive()` between SSE lines — cooperative cancellation stops decode at line
 *    granularity (a barge-in abandons the reply instead of finishing it);
 *  - a bounded `readTimeout` — a stalled transport throws rather than hanging the barge-in
 *    join forever (the same posture as the TTS init wait, ADR-041 D5).
 *
 * Fail-closed: no server / HTTP error / transport failure mid-stream -> [SlmProviderException]
 * via [com.aurocopilot.agent.slm.OnDeviceSlmProvider]'s mapping. NO remote fallback
 * (ADR-005). Not used on deterministic rungs — the composition root binds the streaming
 * engine only when the real SLM is opted in.
 */
class LlamaServerStreamingInference(
    private val baseUrl: String = LlamaServerInference.DEFAULT_BASE_URL,
    private val model: String = LlamaServerInference.MODEL_ID,
    private val envelope: EnvelopeShape = EnvelopeShape.FULL,
    private val systemPreamble: String = LlamaServerInference.preambleFor(envelope),
    private val maxTokens: Int = LlamaServerInference.DEFAULT_MAX_TOKENS,
    private val readTimeout: Duration = DEFAULT_READ_TIMEOUT,
) : OnDeviceStreamingInference {

    override fun stream(prompt: String): Flow<String> = stream(prompt, null)

    /** ADR-129: the same stream, with `requestedTool` narrowed to [candidateTools] when given. */
    override fun stream(prompt: String, candidateTools: List<String>?): Flow<String> = flow {
        val body = buildString {
            append("{")
            append("\"model\":").append(jsonString(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(jsonString(systemPreamble)).append("},")
            append("{\"role\":\"user\",\"content\":").append(jsonString(prompt)).append("}")
            append("]")
            append(",\"temperature\":0.0")
            append(",\"max_tokens\":").append(maxTokens)
            append(",\"json_schema\":")
            append(LlamaServerInference.responseSchemaNarrowedTo(candidateTools, envelope))
            append(",\"stream\":true")
            append("}")
        }

        val connection = (URI(baseUrl.trimEnd('/') + LlamaServerInference.CHAT_COMPLETIONS_PATH).toURL()
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = Math.toIntExact(this@LlamaServerStreamingInference.readTimeout.toMillis())
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }

            val status = connection.responseCode
            if (status !in 200..299) {
                throw java.io.IOException(
                    "llama-server streaming endpoint responded HTTP $status (a non-200 on the " +
                        "streaming path is an engine failure, not a partial answer)",
                )
            }

            connection.inputStream.use { raw ->
                BufferedReader(InputStreamReader(raw, StandardCharsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        currentCoroutineContext().ensureActive() // barge-in stops decode here
                        val trimmed = line.trim()
                        if (trimmed.startsWith(SSE_PREFIX)) {
                            val payload = trimmed.removePrefix(SSE_PREFIX).trim()
                            if (payload != SSE_DONE) {
                                val delta = extractDelta(payload)
                                if (delta.isNotEmpty()) emit(delta)
                            }
                        }
                        line = reader.readLine()
                    }
                }
            }
        } catch (e: java.io.IOException) {
            // Transport failure mid-stream (reset, timeout). Surfaced as IOException so the
            // provider maps it onto §23 MODEL_FAILURE exactly like a failed non-streamed
            // call — a half-read reply never becomes partial-success wording.
            throw java.io.IOException(
                "LlamaServerStreamingInference: transport failure during streaming: " +
                    "${e::class.simpleName}: ${e.message}",
                e,
            )
        } finally {
            connection.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Extracts `choices[0].delta.content` from one SSE data payload — no delta when absent.
     *
     * Deliberately extraction, not parsing: the payload is one field from a well-known
     * envelope shape, the content itself is grammar-constrained JSON, and a thrown parse
     * error mid-stream would turn one odd SSE line into a failed reply. A malformed line
     * yields nothing; the envelope's correctness is the DECODER's verdict on the
     * reassembled text, not this loop's.
     */
    private fun extractDelta(payload: String): String {
        val deltaMarker = "\"delta\":"
        val at = payload.indexOf(deltaMarker)
        if (at < 0) return ""
        val contentMarker = "\"content\":\""
        val from = payload.indexOf(contentMarker, at)
        if (from < 0) return ""
        var i = from + contentMarker.length
        val out = StringBuilder()
        while (i < payload.length) {
            val c = payload[i]
            if (c == '\\' && i + 1 < payload.length) {
                out.append(payload[i + 1])
                i += 2
            } else if (c == '"') {
                break
            } else {
                out.append(c)
                i += 1
            }
        }
        return out.toString()
    }

    private fun jsonString(value: String): String =
        "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

    private companion object {
        val DEFAULT_READ_TIMEOUT: Duration = Duration.ofSeconds(30)
        const val CONNECT_TIMEOUT_MS = 5_000
        const val SSE_PREFIX = "data:"
        const val SSE_DONE = "[DONE]"
    }
}
