package com.aurocopilot.app.engine

import com.aurocopilot.agent.chat.TextGenerationPort
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import kotlinx.serialization.json.Json

/**
 * ADR-104 (ACR-C1): the grounded chat leg's free-text transport to a LOCAL llama-server — the same
 * engine and endpoint the `LLAMA_SERVER_*` binding names for intents, asked for plain text instead
 * of the intent envelope (no `json_schema`). `HttpURLConnection`, so one class serves both the
 * device and the JVM host. Greedy (temperature 0), bounded tokens, fail-closed: any transport or
 * format problem throws, and the leg answers with the extractive quote instead. Loopback only, like
 * every model endpoint here (ADR-005 / ACR-I1); nothing is logged from the response (§22).
 */
class LlamaServerTextGeneration(
    private val baseUrl: String = LlamaServerInference.DEFAULT_BASE_URL,
    private val model: String = LlamaServerInference.MODEL_ID,
) : TextGenerationPort {

    private val json = Json { ignoreUnknownKeys = true }

    override fun generate(system: String, user: String, maxTokens: Int): String {
        val body = buildString {
            append("{")
            append("\"model\":").append(LlamaServerInference.jsonString(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(LlamaServerInference.jsonString(system)).append("},")
            append("{\"role\":\"user\",\"content\":").append(LlamaServerInference.jsonString(user)).append("}")
            append("]")
            append(",\"temperature\":0")
            append(",\"max_tokens\":").append(maxTokens)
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
        val responseText = try {
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val code = connection.responseCode
            check(code in 200..299) { "llama-server responded HTTP $code" }
            BufferedReader(InputStreamReader(connection.inputStream, StandardCharsets.UTF_8)).use { it.readText() }
        } catch (failure: IllegalStateException) {
            runCatching { connection.disconnect() }
            throw failure
        } catch (failure: Exception) {
            runCatching { connection.disconnect() }
            throw IllegalStateException("llama-server unreachable at $baseUrl: ${failure::class.simpleName}", failure)
        }
        val decoded = try {
            json.decodeFromString<LlamaServerInference.ChatCompletionResponse>(responseText)
        } catch (failure: Exception) {
            throw IllegalStateException("llama-server response was not a parseable chat completion: ${failure::class.simpleName}", failure)
        }
        return decoded.choices?.singleOrNull()?.message?.content?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("llama-server response carried no choices[0].message.content")
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 120_000
    }
}
