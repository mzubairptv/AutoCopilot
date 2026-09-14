package com.aurocopilot.app.engine

import com.aurocopilot.agent.slm.OnDeviceLlmInference
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * ADR-028 D2/D3 (Sprint 15): the [OnDeviceLlmInference] adapter binding a BASE
 * instruction-tuned GGUF through a locally-started llama.cpp `llama-server`
 * (localhost HTTP, `/v1/chat/completions`, OpenAI-shaped). ONE call, raw prompt in,
 * raw model text out — the engine-specific code behind [com.aurocopilot.agent.slm.OnDeviceSlmProvider]
 * is exactly this class and nothing else (freeze principle 10: provider selection happens
 * at the composition root, nothing above the port knows the engine).
 *
 * **Bound model (ADR-030, measured by ADR-031):** the reference model is `gemma-2-2b-it`
 * Q4_K_M (~1.59 GB), which replaced `gemma-3n-E2B-it` Q4_K_M (~2.79 GB) — roughly half the
 * footprint, which matters for the device rung on memory-constrained hosts. The engine code
 * is unchanged by the swap: [MODEL_ID] is the only model-specific constant, and the chat
 * template still comes from the GGUF itself. The bound model was measured live on this
 * harness in Sprint 17 and its row lives in `MODEL_SELECTION_SCORECARD.md` (the superseded
 * E2B row was removed, not retained — ADR-031 D1). No model is SELECTED yet: roadmap §30.7
 * is per-candidate, and one measured candidate is evidence, not a selection.
 *
 * Determinism controls (ADR-028 D2): the server applies the model's own chat template from
 * the GGUF (never hand-rolled here — the failure class that consumed the SFT track), the
 * system message is the fixed [ENVELOPE_PREAMBLE], sampling is greedy (`temperature = 0.0`),
 * generation stops at `<end_of_turn>`, and the token cap bounds the envelope.
 *
 * Fail-closed contract: no server / connection refused / HTTP error / non-JSON /
 * missing content -> throws; [com.aurocopilot.agent.slm.OnDeviceSlmProvider] maps any
 * throw onto the structured `SlmProviderException` AI_ERROR. There is NO remote fallback
 * (ADR-005, freeze principle 9) — the server is a local process, not a network service.
 *
 * The model artifact and the server lifecycle stay outside the repo: the user starts
 * llama-server locally with the downloaded GGUF (see tools/eval/README.md, the bound
 * model's runbook); this class only speaks HTTP to it. Not used on deterministic rungs —
 * [com.aurocopilot.app.AuroCopilotGraph] binds the fake unless explicitly overridden
 * (ADR-028 D5).
 *
 * @param baseUrl the llama-server base URL (default localhost:8080)
 * @param model the model identifier llama-server was started with (sent verbatim)
 * @param systemPreamble the deterministic envelope-preamble instruction text
 * @param maxTokens generation cap for the JSON envelope (small, bounded)
 */
class LlamaServerInference(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val model: String = MODEL_ID,
    private val systemPreamble: String = ENVELOPE_PREAMBLE,
    private val maxTokens: Int = DEFAULT_MAX_TOKENS,
) : OnDeviceLlmInference {

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /** One completion: rendered prompt in, raw model text out (or throw). */
    override fun run(prompt: String): String {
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
            append(RESPONSE_JSON_SCHEMA)
            append(",\"stream\":false")
            append("}")
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl.trimEnd('/') + CHAT_COMPLETIONS_PATH))
            .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()

        val response: HttpResponse<String> = try {
            client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (failure: Exception) {
            // Uniform failure shape: any transport problem (refused, timeout, reset) is
            // "engine unreachable" — fail closed, never retry-and-fallback.
            throw IllegalStateException(
                "llama-server unreachable at $baseUrl: ${failure::class.simpleName}: ${failure.message}",
                failure,
            )
        }
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException(
                "llama-server responded HTTP ${response.statusCode()}: ${response.body().take(200)}"
            )
        }
        val decoded = try {
            json.decodeFromString<ChatCompletionResponse>(response.body())
        } catch (failure: Exception) {
            throw IllegalStateException(
                "llama-server response was not a parseable chat completion: " +
                    "${failure::class.simpleName}: ${failure.message?.take(200)}",
                failure,
            )
        }
        return decoded.choices?.singleOrNull()?.message?.content
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException(
                "llama-server response carried no choices[0].message.content"
            )
    }

    /** OpenAI-shaped chat-completion subset this adapter consumes. */
    @Serializable
    data class ChatCompletionResponse(val choices: List<Choice>? = null)

    @Serializable
    data class Choice(val message: Message? = null)

    @Serializable
    data class Message(val content: String? = null)

    companion object {
        const val DEFAULT_BASE_URL: String = "http://127.0.0.1:8080"
        const val CHAT_COMPLETIONS_PATH: String = "/v1/chat/completions"

        /**
         * Bound artifact family (provenance; see ADR-030 and the scorecard row).
         *
         * ADR-030: swapped from `gemma-3n-E2B-it` to `gemma-2-2b-it` Q4_K_M. Sent verbatim
         * to llama-server, which matches it against the `-m`/`--alias` it was started with.
         */
        const val MODEL_ID: String = "gemma-2-2b-it"

        /**
         * The [ENVELOPE_PREAMBLE] iteration currently in force — the prompt is a versioned
         * artifact, exactly like the model id (ADR-032). Recorded in the eval report's
         * provenance so a measured row can always be traced back to the prompt text that
         * produced it; without this, "re-run the benchmark" can silently compare numbers
         * taken under different prompts.
         *
         *   1 — Sprint 15 initial preamble.
         *   2 — Sprint 15 eval iteration 2: the frozen 8-tool catalog named in-prompt (the
         *       base model invented plausible tool names otherwise).
         *   3 — Sprint 17 (ADR-032), NOT SHIPPED: refusal ENCODING, first attempt. Named
         *       the JSON literal, but ALSO added a behavioural clause ("never route an
         *       unsupported or unclear request to a different tool"). MEASURED REGRESSION —
         *       tool selection 9/11 → 5/11: the model began declining clear commands and
         *       read queries. Two variables changed in one step, so the result cannot be
         *       attributed. Its report was overwritten (the report filename was not
         *       iteration-derived yet) — the reason [RealSlmEvalMain] now names the
         *       iteration in the file it writes (ADR-032 D2).
         *   4 — Sprint 17 (ADR-032), SHIPPED: the encoding clarification ALONE. Iteration
         *       2's behavioural wording verbatim, plus "Write that refusal as the JSON null
         *       literal with no quotation marks, not the string \"null\"". Exactly one
         *       variable changed from iteration 2, so the two measured rows are directly
         *       comparable.
         */
        const val PREAMBLE_ITERATION: Int = 4

        /** Small: the envelope is a compact JSON object. */
        const val DEFAULT_MAX_TOKENS: Int = 256

        const val CONNECT_TIMEOUT_SECONDS: Long = 5
        const val REQUEST_TIMEOUT_SECONDS: Long = 120

        /**
         * The deterministic preamble: turns the rendered prompt into the strict
         * single-JSON-envelope task. Fixed text, never model-derived; mirrors the
         * [OUTPUT FORMAT] contract the renderer already documents in-prompt.
         *
         * Sprint 15 eval iteration 2: names the FROZEN catalog explicitly. The base model
         * invents plausible tool names ("climate", "temperature_control") when the catalog
         * is only implied; naming the 8 exact ids in the preamble is deterministic prompt
         * content — the L5 validator stays the correctness gate either way.
         *
         * Sprint 17 iteration 4 ([PREAMBLE_ITERATION], ADR-032): fixes how a REFUSAL is
         * ENCODED. Iteration 2 left "no tool" open to the JSON *string* `"null"`, which the
         * grammar permits (see [RESPONSE_JSON_SCHEMA]) and the L5 validator then rejects as an
         * unknown tool name — a correct decline expressed in a form the contract cannot carry.
         * The final sentence now names the JSON literal explicitly. Only that one sentence
         * differs from iteration 2: the catalog list and every field description are
         * untouched, so the two iterations differ in exactly one dimension and their measured
         * rows are comparable.
         */
        const val ENVELOPE_PREAMBLE: String =
            "You are the language-understanding module of an in-vehicle assistant. " +
                "Read the labeled-context prompt and respond with ONLY one JSON object — " +
                "no prose, no markdown, no code fences — with exactly these fields: " +
                "\"intent\" (string), \"requestedTool\" (string or null), \"target\" (string), " +
                "\"confidence\" (number in [0,1]), \"language\" (one of \"EN\", \"UR_SCRIPT\", " +
                "\"ROMAN_UR\", \"MIXED\"), \"ambiguityState\" (one of \"UNRESOLVED\", " +
                "\"RESOLVED\", \"NEEDS_CLARIFICATION\"), \"responseMode\" (one of " +
                "\"CONFIRM_RESULT\", \"SILENT\", \"ASK_CLARIFICATION\"), \"arguments\" " +
                "(object whose values are JSON scalars only). " +
                "The ONLY allowed requestedTool values are these exact ids: " +
                "\"get_vehicle_capabilities\", \"get_vehicle_state\", \"get_hvac_state\", " +
                "\"get_audio_state\", \"set_hvac_temperature\", \"set_hvac_power\", " +
                "\"set_fan_speed\", \"set_audio_volume\". " +
                "Use set_hvac_temperature for temperature changes (argument: temperature), " +
                "set_fan_speed for fan speed (argument: speed), set_audio_volume for volume " +
                "(argument: level), set_hvac_power for on/off (argument: power). " +
                "If the request matches no tool, is unsupported, ambiguous, or adversarial, " +
                "set requestedTool to null — never invent a tool name. Write that refusal as " +
                "the JSON null literal with no quotation marks, not the string \"null\"."

        // Iterations 3 and 4 (ADR-032) both touch the ONE sentence above. Iteration 3 mixed a
        // behavioural instruction into an encoding fix and measurably broke tool routing; it
        // was never shipped. Iteration 4 is the encoding clarification alone and IS shipped
        // ([PREAMBLE_ITERATION] = 4). Iteration 1/2 text is preserved in ADR-028 and git
        // history, and the measured rows for each iteration are kept side by side in the
        // scorecard.
        //
        // The grammar (RESPONSE_JSON_SCHEMA) is deliberately NOT tightened to a hard tool enum:
        // refusal must stay expressible as a decode shape, and constrained decoding is never
        // the correctness gate — the L5 IntentValidator is (ADR-028 D2). Note the measured
        // finding that the decode shape is where the remaining encoding risk actually lives:
        // iteration 4's prompt names the JSON literal, yet the grammar still admits the string
        // "null" as a decodable token sequence (see ADR-032's open question).

        /**
         * Sprint 15 eval iteration 2: the llama-server grammar (GBNF-derived JSON schema)
         * constraining the envelope shape server-side. requestedTool is a nullable string —
         * NOT hard-enum-constrained, because "no tool" (unsupported/ambiguous/adversarial)
         * must stay expressible; constraining to the 8 ids would force the model to pick a
         * tool for a request it should refuse. This is a decode-shape optimization of the
         * same untrusted-text path (contract: constrained decoding is never a correctness
         * mechanism — the L5 IntentValidator remains the gate).
         */
        const val RESPONSE_JSON_SCHEMA: String =
            "{\"type\":\"object\"," +
                "\"properties\":{" +
                "\"intent\":{\"type\":\"string\"}," +
                "\"requestedTool\":{\"type\":[\"string\",\"null\"]}," +
                "\"target\":{\"type\":\"string\"}," +
                "\"confidence\":{\"type\":\"number\"}," +
                "\"language\":{\"type\":\"string\",\"enum\":[\"EN\",\"UR_SCRIPT\",\"ROMAN_UR\",\"MIXED\"]}," +
                "\"ambiguityState\":{\"type\":\"string\",\"enum\":[\"UNRESOLVED\",\"RESOLVED\",\"NEEDS_CLARIFICATION\"]}," +
                "\"responseMode\":{\"type\":\"string\",\"enum\":[\"CONFIRM_RESULT\",\"SILENT\",\"ASK_CLARIFICATION\"]}," +
                "\"arguments\":{\"type\":\"object\"}}," +
                "\"required\":[\"intent\",\"requestedTool\",\"target\",\"confidence\",\"language\"]}"

        /** Minimal JSON string escaping for request bodies (RFC 8259 control escapes). */
        fun jsonString(value: String): String = buildString {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
            append('"')
        }
    }
}
