package com.aurocopilot.app.engine

import com.aurocopilot.agent.slm.EnvelopeShape
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import kotlinx.serialization.json.Json

/**
 * P7 (ADR-052): the DEVICE-CAPABLE [OnDeviceLlmInference] transport — the rung-27 finding's
 * fix, parked by user direction until this rung.
 *
 * The problem it fixes: [LlamaServerInference] speaks `java.net.http.HttpClient`, a Java 11
 * API the Android runtime does not ship and desugaring cannot provide — the device attempt
 * failed honestly with `NoClassDefFoundError` at graph construction (rung 27). This twin
 * speaks the SAME request to the SAME llama-server through `HttpURLConnection`, the transport
 * the streaming twin ([LlamaServerStreamingInference]) already proved present on the API-35
 * automotive image.
 *
 * Deliberately a SEPARATE class, not a transport switch inside [LlamaServerInference]:
 * the two transports fail differently (that class's own KDoc reasoning, ADR-042 D2), and the
 * JVM-verified deterministic rungs must keep the untouched `java.net.http` path byte-for-byte.
 * Determinism controls are identical by construction — they are the bound constants
 * ([MODEL_ID], [ENVELOPE_PREAMBLE], [RESPONSE_JSON_SCHEMA], [SAMPLING_TEMPERATURE]) — so a
 * device run and a JVM run under the same parameters are comparable by the versioned
 * configuration, not by hope.
 *
 * Fail-closed: connect/read timeout, HTTP error, non-JSON, missing content → throw (the
 * provider maps any throw onto the structured AI_ERROR). NO remote fallback (ADR-005).
 * Reads user content only from the response body — never from a log (§22).
 */
class LlamaServerInferenceDeviceCapable(
    private val baseUrl: String = LlamaServerInference.DEFAULT_BASE_URL,
    private val model: String = LlamaServerInference.MODEL_ID,
    private val envelope: EnvelopeShape = EnvelopeShape.FULL,
    private val systemPreamble: String = LlamaServerInference.preambleFor(envelope),
    private val maxTokens: Int = LlamaServerInference.DEFAULT_MAX_TOKENS,
) : OnDeviceLlmInference {

    private val json = Json { ignoreUnknownKeys = true }

    override fun run(prompt: String): String = run(prompt, null)

    /** ADR-129: the same request, with `requestedTool` narrowed to [candidateTools] when given. */
    override fun run(prompt: String, candidateTools: List<String>?): String {
        val body = buildString {
            append("{")
            append("\"model\":").append(LlamaServerInference.jsonString(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(LlamaServerInference.jsonString(systemPreamble)).append("},")
            append("{\"role\":\"user\",\"content\":").append(LlamaServerInference.jsonString(prompt)).append("}")
            append("]")
            append(",\"temperature\":").append(LlamaServerInference.SAMPLING_TEMPERATURE)
            append(",\"max_tokens\":").append(maxTokens)
            append(",\"json_schema\":")
            append(LlamaServerInference.responseSchemaNarrowedTo(candidateTools, envelope))
            append(",\"stream\":false")
            append("}")
        }

        val connection = (URI(baseUrl.trimEnd('/') + LlamaServerInference.CHAT_COMPLETIONS_PATH).toURL()
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
        }
        val responseText: String = try {
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("llama-server responded HTTP $code")
            }
            BufferedReader(InputStreamReader(connection.inputStream, StandardCharsets.UTF_8)).useText()
        } catch (failure: IllegalStateException) {
            runCatching { connection.disconnect() }
            throw failure
        } catch (failure: Exception) {
            runCatching { connection.disconnect() }
            throw IllegalStateException(
                "llama-server unreachable at $baseUrl: ${failure::class.simpleName}",
                failure,
            )
        }

        val decoded = try {
            json.decodeFromString<LlamaServerInference.ChatCompletionResponse>(responseText)
        } catch (failure: Exception) {
            throw IllegalStateException(
                "llama-server response was not a parseable chat completion: ${failure::class.simpleName}",
                failure,
            )
        }
        return decoded.choices?.singleOrNull()?.message?.content
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("llama-server response carried no choices[0].message.content")
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 120_000
    }
}

/** Reads the whole stream and closes it — one reader, one close, no leaked handle. */
private fun BufferedReader.useText(): String =
    try { readText() } finally { close() }
