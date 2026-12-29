package com.aurocopilot.app.engine

import com.aurocopilot.agent.slm.EnvelopeShape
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
    /** ADR-164: the answer the served model was trained to write. */
    private val envelope: EnvelopeShape = EnvelopeShape.FULL,
    private val systemPreamble: String = preambleFor(envelope),
    private val maxTokens: Int = DEFAULT_MAX_TOKENS,
) : OnDeviceLlmInference {

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /** One completion: rendered prompt in, raw model text out (or throw). */
    override fun run(prompt: String): String = run(prompt, null)

    /** ADR-129: the same completion, with `requestedTool` narrowed to [candidateTools] when given. */
    override fun run(prompt: String, candidateTools: List<String>?): String {
        val body = buildString {
            append("{")
            append("\"model\":").append(jsonString(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(jsonString(systemPreamble)).append("},")
            append("{\"role\":\"user\",\"content\":").append(jsonString(prompt)).append("}")
            append("]")
            append(",\"temperature\":").append(SAMPLING_TEMPERATURE)
            append(",\"max_tokens\":").append(maxTokens)
            append(",\"json_schema\":")
            append(responseSchemaNarrowedTo(candidateTools, envelope))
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
         *
         * **[PREAMBLE_ITERATION] is back to 2** (Sprint 18, ADR-033 D3) — the move ADR-032 D4
         * pre-committed to: "if that fix lands in the grammar instead, iteration 2 is the
         * baseline to return to". The fix DID land in the grammar ([GRAMMAR_ITERATION] = 2),
         * and iteration 4's extra sentence then measured INERT on top of it — iteration 4 and
         * iteration 2 produced row-for-row identical routing across four live runs under
         * grammar 2. Retiring a sentence the measurement cannot distinguish from its absence
         * is the point; the return was measured, not assumed. Iteration 4's text stays on
         * record in ADR-032 and git history, and the rows measured under it stay committed.
         *
         *   5 — Sprint 19 (ADR-034), NOT SHIPPED: the BEHAVIOURAL clause ALONE — the cell
         *       iteration 3 never isolated (it mixed behaviour with encoding and collapsed to
         *       5/11). Appended to iteration 2's text, so exactly one variable changed, and
         *       measured against eval row set 2 (eight refusal rows, not two).
         *
         *       The ship rule was stated BEFORE the runs, so the result could not be
         *       rationalised afterwards: ship only if the refusal family's non-executing share
         *       RISES and routing does not fall. **It failed the first clause in every measured
         *       arm** — the non-executing share (HONEST_NULL + CLARIFY_GATED) stayed 0/8 in all
         *       four arms, including iteration 2's own re-runs, so not one refusal moved into a
         *       non-executing outcome, which was the whole purpose of the clause. The second
         *       clause PASSED — routing held. An earlier draft of this KDoc claimed the clause
         *       also raised executing substitutions; that reading is **withdrawn** (ADR-034 D4):
         *       the write/read split shows executing WRITES were flat at 4 in both set-2 arms,
         *       and iteration 2's own re-runs on set 3 produce 5. The clause was INERT, not
         *       harmful. It does not ship on the first clause alone, and the prompt returns to
         *       iteration 2's text; its rows stay committed and its exact text stays on record
         *       in ADR-034 and git history (the ADR-032 iteration-3 precedent).
         */
        const val PREAMBLE_ITERATION: Int = 2

        /** Small: the envelope is a compact JSON object. */
        const val DEFAULT_MAX_TOKENS: Int = 256

        /**
         * Greedy sampling, and a NAMED constant rather than a literal in the request body for
         * one reason: the SFT/eval contract artifact (`tools/notebooks/contract/slm_contract.json`)
         * declares the sampling temperature, and ADR-047 D1's ship rule is pre-stated on
         * "greedy sampling" being a precondition of the comparison. As a literal it was a value
         * two sides could silently disagree about with every test still green; named, the drift
         * pin in `SlmContractArtifactTest` asserts the artifact equals it (tester finding, rung 28).
         */
        const val SAMPLING_TEMPERATURE: Double = 0.0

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
         * The refusal-encoding sentence trialled here in Sprint 17 (iteration 4, ADR-032) —
         * "Write that refusal as the JSON null literal with no quotation marks, not the string
         * `"null"`" — has been RETIRED (Sprint 18, ADR-033 D3). It was aimed at a real defect:
         * iteration 2 left "no tool" open to the JSON *string* `"null"`, which the free string
         * branch of the grammar admitted and the L5 validator then rejected as an unknown tool
         * name — a correct decline expressed in a form the contract cannot carry. But prompt
         * text cannot dislodge a token sequence the grammar admits (ADR-032 D4 measured that),
         * so the defect was closed in the decode shape instead, and once it was, the sentence
         * measured inert — see [PREAMBLE_ITERATION]. The text above is iteration 2's.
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
                "set requestedTool to null — never invent a tool name."

        // Iterations 3, 4 and 5 all touched the ONE sentence that no longer appears above.
        // Iteration 3 mixed a behavioural instruction into an encoding fix and measurably broke
        // tool routing; iteration 5 (ADR-034) then isolated that behavioural instruction on its
        // own and it failed its own pre-stated rule. Neither was shipped. Iteration 4 (the
        // encoding clarification alone) was shipped for one sprint and then retired once the fix
        // landed in the grammar (ADR-033 D3). The prompt text in force is iteration 2's, and the
        // measured rows for every iteration stay side by side in the scorecard.
        //
        // ADR-032 D5 left one question open and named where its fix belonged: iteration 4's
        // prompt names the JSON literal, yet the grammar still admitted the string "null" as a
        // decodable token sequence. Sprint 18 (ADR-033) answered it in the decode shape — see
        // [GRAMMAR_ITERATION] and [REQUESTED_TOOL_SCHEMA] below. Constrained decoding stays a
        // decode-shape optimization and never the correctness gate: the L5 IntentValidator is
        // (ADR-028 D2) — and ADR-033's probes are the direct evidence for why that must remain
        // true, because this converter DROPS constraints it does not recognize rather than
        // refusing them.

        /**
         * The decode shape in force — versioned for the same reason the prompt is
         * ([PREAMBLE_ITERATION], ADR-032 D1): a measured row must name the configuration that
         * produced it. This harness has already lost a row to an unversioned configuration once
         * (ADR-032 D3), and that hole reopens the moment the grammar changes while
         * [PREAMBLE_ITERATION] does not — why the report filename and provenance carry both
         * (ADR-033 D2).
         *
         *   1 — Sprint 15, [RESPONSE_JSON_SCHEMA]'s original form:
         *       `requestedTool: {"type":["string","null"]}`. The FREE string branch admitted
         *       the four-character string `"null"` as a decodable token sequence, which the L5
         *       validator then rejected as an unknown tool name — a correct refusal expressed in
         *       a form the contract cannot carry (ADR-031 D4 → ADR-032 D4/D5).
         *   2 — Sprint 18 (ADR-033), SHIPPED: the string branch is pinned to the frozen catalog
         *       ids and refusal rides the JSON null literal alone.
         *   3 — ACR-N1 (the accepted ninth tool), SHIPPED: the string branch widened from the
         *       eight frozen ids to NINE (query_vehicle_analytics joins) — the same enum
         *       mechanism ADR-033 verified, widened exactly one id, null branch untouched so
         *       refusal stays expressible. The prompt preamble is unchanged (ITER 2 stands:
         *       prompt text is a REFUTED routing mechanism, ADR-034 D6 — the new tool reaches
         *       the model through the schema enum, not through a behavioural clause).
         *   4 — ADR-093, SHIPPED: `arguments` is no longer a free object but one closed object of
         *       the catalog's declared argument names and types (see [responseSchemaFor]); the
         *       rest of the envelope is iteration 3's unchanged.
         *       Measured on set 5 before this change, with gemma-2-2b-it and LFM2.5-1.2B alike: a
         *       right tool with invented keys (`get_hvac_state` + `current_temperature`) or a
         *       wrong type (`power: "ON"`) was refused at L5. Falsification-probed live before
         *       shipping (llama-server, 2026-10-18): asked for invented keys the model emitted
         *       `{}`; asked for the string "ON" it emitted `true`. Ranges (min/max) are NOT in the
         *       grammar — not probed — and stay L5's alone.
         */
        const val GRAMMAR_ITERATION: Int = 4

        /**
         * The `requestedTool` decode shape ([GRAMMAR_ITERATION] = 3, ACR-N1; mechanism from
         * ADR-033's iteration 2).
         *
         * Refusal must stay EXPRESSIBLE — the null-literal branch is what carries an honest
         * "no tool" for an unsupported / ambiguous / adversarial request, and removing it would
         * force a tool choice where a refusal is correct (ADR-032 D5). The string branch is
         * pinned to the nine accepted catalog ids (spec §3.1 after ACR-N1,
         * [com.aurocopilot.tooling.MvpToolCatalog]), which removes the string `"null"` from
         * the decodable token space while leaving every LEGAL routing decision decodable.
         *
         * Why an enum and not the narrower "any string except the null spellings": this
         * converter SILENTLY DROPS the constraints that would express it. Probed live before
         * this change (ADR-033 D1, llama.cpp build 10930): `not:{enum:[…]}` and `pattern` were
         * both accepted with HTTP 200 and then IGNORED — with the null branch removed, the model
         * still emitted the string `"null"` under both. `enum` is the only narrowing observed to
         * bite (the same probe forced `get_audio_state` where the model's preferred token was the
         * string `"null"`). An unconvertible *schema*, by contrast, fails CLOSED with a hard
         * HTTP 400 — the silent drop is per-KEYWORD, never per-request. So: the gate stays L5,
         * and any future narrowing must be verified by a falsification probe rather than by
         * reading the schema text.
         */
        const val REQUESTED_TOOL_SCHEMA: String =
            "{\"anyOf\":[{\"type\":\"null\"},{\"type\":\"string\",\"enum\":[" +
                "\"get_vehicle_capabilities\",\"get_vehicle_state\",\"get_hvac_state\"," +
                "\"get_audio_state\",\"set_hvac_temperature\",\"set_hvac_power\"," +
                "\"set_fan_speed\",\"set_audio_volume\",\"query_vehicle_analytics\"]}]}"

        /**
         * The llama-server grammar (GBNF-derived JSON schema) constraining the envelope shape
         * server-side — iterations documented on [GRAMMAR_ITERATION], the `requestedTool` branch
         * on [REQUESTED_TOOL_SCHEMA]. A decode-shape optimization of the same untrusted-text path;
         * constrained decoding is never a correctness mechanism — the L5 IntentValidator is.
         */
        val RESPONSE_JSON_SCHEMA: String = responseSchemaFor(com.aurocopilot.tooling.MvpToolCatalog.ALL)

        /**
         * ADR-129: this turn's decode shape. Null is [RESPONSE_JSON_SCHEMA], byte for byte. Otherwise only the
         * `requestedTool` enum narrows, to the catalog ids retrieval offered: the mechanism ADR-033 probed
         * and the only narrowing observed to bite. The null branch stays, so refusal stays expressible, and
         * `arguments` keeps its one flat object (ADR-093's stall came from grammar alternatives). A decode-shape
         * optimization like the rest: L5 remains the gate. A name outside the catalog is dropped here.
         */
        fun responseSchemaNarrowedTo(candidateTools: List<String>?, envelope: EnvelopeShape = EnvelopeShape.FULL): String {
            if (candidateTools == null) return schemaFor(envelope)
            val catalog = com.aurocopilot.tooling.MvpToolCatalog.ALL
            val offered = catalog.map { it.name }.filter { it in candidateTools }
            require(offered.isNotEmpty()) { "no catalog tool among the candidates: refusal is the no-match route's job" }
            val requestedTool = "{\"anyOf\":[{\"type\":\"null\"},{\"type\":\"string\",\"enum\":[" +
                offered.joinToString(",") { jsonString(it) } + "]}]}"
            return responseSchemaFor(catalog, requestedTool, envelope)
        }

        /**
         * Grammar iteration 4 (ADR-093): iteration 3's envelope, byte for byte, except `arguments`.
         * That was a free object; it is now ONE closed object listing every argument the catalog
         * declares, each with its declared type, all optional, no other key (`additionalProperties`
         * false). So a read tool cannot carry an invented `current_temperature`, and `power` can
         * only be a boolean — the two failures measured on set 5. Which arguments belong to WHICH
         * tool stays L5's check.
         *
         * Not `anyOf` per tool: a first draft did that, and gemma-2-2b-it (a ~256k-token
         * vocabulary, so every grammar alternative is checked against far more candidates) stalled
         * — one turn took 383 s and a full run never finished. LFM2.5-1.2B was unaffected. A single
         * flat object has no alternatives to carry.
         *
         * Built from the catalog; two tools declaring the same argument name with different specs
         * fail here, at class load, rather than producing a grammar that admits one tool's type
         * for another's argument.
         */
        internal fun responseSchemaFor(
            tools: List<com.aurocopilot.domain.Tool>,
            requestedToolSchema: String = REQUESTED_TOOL_SCHEMA,
            envelope: EnvelopeShape = EnvelopeShape.FULL,
        ): String {
            val merged = LinkedHashMap<String, com.aurocopilot.domain.ParameterSpec>()
            for (tool in tools) {
                for ((name, spec) in tool.schema.parameters) {
                    val earlier = merged.putIfAbsent(name, spec)
                    check(earlier == null || earlier.type == spec.type && earlier.enumValues == spec.enumValues) {
                        "argument '$name' is declared with two different specs; the merged grammar cannot express both"
                    }
                }
            }
            val arguments = "{\"type\":\"object\",\"properties\":{" +
                merged.entries.joinToString(",") { (name, spec) -> jsonString(name) + ":" + parameterSchema(spec) } +
                "},\"additionalProperties\":false}"
            if (envelope == EnvelopeShape.COMPACT) {
                return "{\"type\":\"object\",\"properties\":{" +
                    "\"requestedTool\":" + requestedToolSchema + "," +
                    "\"arguments\":" + arguments + "," +
                    "\"ambiguityState\":{\"type\":\"string\",\"enum\":[\"UNRESOLVED\",\"RESOLVED\",\"NEEDS_CLARIFICATION\"]}," +
                    "\"confidence\":{\"type\":\"number\"}," +
                    "\"language\":{\"type\":\"string\",\"enum\":[\"EN\",\"UR_SCRIPT\",\"ROMAN_UR\",\"MIXED\"]}}," +
                    "\"required\":[\"requestedTool\",\"arguments\",\"ambiguityState\",\"confidence\",\"language\"]," +
                    "\"additionalProperties\":false}"
            }
            return "{\"type\":\"object\"," +
                "\"properties\":{" +
                "\"intent\":{\"type\":\"string\"}," +
                "\"requestedTool\":" + requestedToolSchema + "," +
                "\"target\":{\"type\":\"string\"}," +
                "\"confidence\":{\"type\":\"number\"}," +
                "\"language\":{\"type\":\"string\",\"enum\":[\"EN\",\"UR_SCRIPT\",\"ROMAN_UR\",\"MIXED\"]}," +
                "\"ambiguityState\":{\"type\":\"string\",\"enum\":[\"UNRESOLVED\",\"RESOLVED\",\"NEEDS_CLARIFICATION\"]}," +
                "\"responseMode\":{\"type\":\"string\",\"enum\":[\"CONFIRM_RESULT\",\"SILENT\",\"ASK_CLARIFICATION\"]}," +
                "\"arguments\":" + arguments + "}," +
                "\"required\":[\"intent\",\"requestedTool\",\"target\",\"confidence\",\"language\"]}"
        }

        private fun parameterSchema(spec: com.aurocopilot.domain.ParameterSpec): String = when (spec.type) {
            com.aurocopilot.domain.ParameterType.NUMBER -> "{\"type\":\"number\"}"
            com.aurocopilot.domain.ParameterType.BOOLEAN -> "{\"type\":\"boolean\"}"
            com.aurocopilot.domain.ParameterType.STRING -> "{\"type\":\"string\"}"
            com.aurocopilot.domain.ParameterType.ENUM ->
                "{\"type\":\"string\",\"enum\":[" + spec.enumValues.orEmpty().joinToString(",") { jsonString(it) } + "]}"
        }

        /**
         * One envelope per catalog tool and one refusal, in the field order of [RESPONSE_JSON_SCHEMA]: what the in-app
         * decoder guesses from before it has answers of its own. The model checks every guess against its own choice,
         * so nothing here can put a tool or a value into an answer.
         */
        fun envelopeDrafts(shape: EnvelopeShape = EnvelopeShape.FULL): List<String> {
            fun envelope(tool: String?, target: String, ambiguity: String, mode: String, arguments: String): String {
                val requested = tool?.let { jsonString(it) } ?: "null"
                if (shape == EnvelopeShape.COMPACT) {
                    return "{\"requestedTool\":$requested,\"arguments\":$arguments,\"ambiguityState\":${jsonString(ambiguity)}," +
                        "\"confidence\":0.9,\"language\":\"ROMAN_UR\"}"
                }
                return "{\"intent\":${jsonString(tool ?: "unsupported_request")},\"requestedTool\":$requested,\"target\":${jsonString(target)}," +
                    "\"confidence\":0.9,\"language\":\"ROMAN_UR\",\"ambiguityState\":${jsonString(ambiguity)}," +
                    "\"responseMode\":${jsonString(mode)},\"arguments\":$arguments}"
            }
            val tools = com.aurocopilot.tooling.MvpToolCatalog.ALL.map { tool ->
                val argument = tool.schema.parameters.entries.firstOrNull { it.value.required }
                val value = when (argument?.value?.type) {
                    null -> null
                    com.aurocopilot.domain.ParameterType.NUMBER -> "20"
                    com.aurocopilot.domain.ParameterType.BOOLEAN -> "true"
                    com.aurocopilot.domain.ParameterType.STRING -> jsonString("")
                    com.aurocopilot.domain.ParameterType.ENUM -> jsonString(argument.value.enumValues.orEmpty().first())
                }
                val target = if ("audio" in tool.name) "AUDIO" else if ("vehicle" in tool.name) "VEHICLE" else "HVAC"
                envelope(tool.name, target, "RESOLVED", "CONFIRM_RESULT", if (value == null) "{}" else "{${jsonString(argument!!.key)}:$value}")
            }
            // The compact shape was trained with a state per kind of refusal; the full one keeps the guess it was measured with.
            if (shape == EnvelopeShape.COMPACT) {
                return tools + envelope(null, "", "UNRESOLVED", "", "{}") + envelope(null, "", "NEEDS_CLARIFICATION", "", "{}")
            }
            return tools + envelope(null, "NONE", "RESOLVED", "CONFIRM_RESULT", "{}")
        }

        /** ADR-164: the system text of [EnvelopeShape.COMPACT]. New text, so it has its own iteration number. */
        const val COMPACT_PREAMBLE: String =
            "You understand a driver's request to the car. Answer with one JSON object and nothing else: " +
                "\"requestedTool\" (a tool id or null), \"arguments\" (only values the driver said), " +
                "\"ambiguityState\" (RESOLVED when a tool is chosen, NEEDS_CLARIFICATION when the driver must say more, " +
                "UNRESOLVED when no tool can do it), \"confidence\" (0 to 1), " +
                "\"language\" (EN, UR_SCRIPT, ROMAN_UR or MIXED). " +
                "Tools: set_hvac_temperature (temperature), set_fan_speed (speed), set_hvac_power (power), " +
                "set_audio_volume (level), get_hvac_state, get_audio_state, get_vehicle_state, " +
                "get_vehicle_capabilities, query_vehicle_analytics (kind)."
        const val COMPACT_PREAMBLE_ITERATION: Int = 6
        const val COMPACT_GRAMMAR_ITERATION: Int = 5

        fun preambleFor(envelope: EnvelopeShape): String =
            if (envelope == EnvelopeShape.COMPACT) COMPACT_PREAMBLE else ENVELOPE_PREAMBLE

        fun preambleIterationOf(envelope: EnvelopeShape): Int =
            if (envelope == EnvelopeShape.COMPACT) COMPACT_PREAMBLE_ITERATION else PREAMBLE_ITERATION

        fun grammarIterationOf(envelope: EnvelopeShape): Int =
            if (envelope == EnvelopeShape.COMPACT) COMPACT_GRAMMAR_ITERATION else GRAMMAR_ITERATION

        val COMPACT_RESPONSE_JSON_SCHEMA: String =
            responseSchemaFor(com.aurocopilot.tooling.MvpToolCatalog.ALL, envelope = EnvelopeShape.COMPACT)

        fun schemaFor(envelope: EnvelopeShape): String =
            if (envelope == EnvelopeShape.COMPACT) COMPACT_RESPONSE_JSON_SCHEMA else RESPONSE_JSON_SCHEMA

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
