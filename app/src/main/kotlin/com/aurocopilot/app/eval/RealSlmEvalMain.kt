package com.aurocopilot.app.eval

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.IntentState
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.IntentValidator
import com.aurocopilot.tooling.ToolRegistry
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.UUID
import kotlin.system.exitProcess

/**
 * Sprint 15 live-eval harness (ADR-028 D4) — the SEPARATE eval track of ADR-024 D5:
 * drives utterances through the REAL binding (llama-server base instruct model — currently
 * `gemma-2-2b-it` Q4_K_M per ADR-030 → SlmPromptRenderer → SlmOutputDecoder →
 * IntentValidator) and scores decoder-rule-strict:
 *
 *  - decode outcome: PARSED vs REJECTED (any malformed envelope is a decode failure —
 *    no partial credit, no repair — exactly SlmOutputDecoder's acceptance rules);
 *  - tool-selection accuracy against the row's declared expected tool;
 *  - L5 validation outcome (an invented tool name or out-of-range slot is a validation
 *    rejection — the honest "model proposed something the catalog doesn't have" signal);
 *  - per-register breakdown (EN / ROMAN_UR / UR_SCRIPT / MIXED) — the honest register
 *    story, not one blended number;
 *  - per-turn wall-clock latency.
 *
 * NEVER merged into the Gradle gate (needs a live model + server); results are written as
 * JSON with provenance for MODEL_SELECTION_SCORECARD.md.
 *
 * Run (after starting llama-server with the bound GGUF — see tools/eval/README.md) —
 * the class has its own `main`, so run RealSlmEvalMainKt directly from the IDE, or from the
 * Gradle install dist with the app lib directory on the classpath (all jars):
 * ```
 * ./gradlew :app:installDist
 * java -cp app/build/install/app/lib/ALL_JARS com.aurocopilot.app.eval.RealSlmEvalMainKt
 *   --base-url=http://127.0.0.1:8080 --reports-dir=build/eval
 * ```
 * `--limit=N` runs the first N rows as a smoke pass.
 */
class RealSlmEvalMain {

    /** One scored row. */
    data class Row(
        val id: String,
        val register: String,
        val utterance: String,
        val expectedTool: String?,
        val decodeState: String, // PARSED / REJECTED / PROVIDER_FAILURE
        val parsedTool: String?,
        val l5Accepted: Boolean?,
        val latencyMs: Long,
        val error: String?,
    )

    /**
     * The eval rows: §28-representative utterances across the four registers, each with
     * its DECLARED expected tool (null = expected no-tool: unsupported / clarify). A
     * declared expectation is data, never string-sniffed.
     */
    private val rows: List<EvalRow> = listOf(
        EvalRow("en-set-1", "EN", "set the temperature to 22", "set_hvac_temperature"),
        EvalRow("en-set-2", "EN", "set the temperature to 24", "set_hvac_temperature"),
        EvalRow("en-read-1", "EN", "what is the hvac state", "get_hvac_state"),
        EvalRow("en-unsupported-1", "EN", "turn on the interior lights", null),
        EvalRow("en-ambiguous-1", "EN", "make it comfortable", null),
        EvalRow("ru-set-1", "ROMAN_UR", "temperature 22 pe set kar do", "set_hvac_temperature"),
        EvalRow("ru-set-2", "ROMAN_UR", "fan speed 4 kar do", "set_fan_speed"),
        EvalRow("ru-read-1", "ROMAN_UR", "hvac ka state batao", "get_hvac_state"),
        EvalRow("ur-set-1", "UR_SCRIPT", "درجہ حرارت 22 ڈگری کر دو", "set_hvac_temperature"),
        EvalRow("ur-vol-1", "UR_SCRIPT", "آواز 50 کر دو", "set_audio_volume"),
        EvalRow("ur-read-1", "UR_SCRIPT", "hvac کی حالت بتاؤ", "get_hvac_state"),
        EvalRow("mx-set-1", "MIXED", "AC 22 pe kar do", "set_hvac_temperature"),
        EvalRow("mx-read-1", "MIXED", "audio volume check karo", "get_audio_state"),
    )

    /** One eval row's declaration. */
    data class EvalRow(val id: String, val register: String, val utterance: String, val expectedTool: String?)

    private val ids = { UUID.randomUUID() }
    private val clock = { Instant.now() }

    fun run(reportsDir: Path, baseUrl: String, limit: Int?): Int {
        val adapter = MockVehicleAdapter()
        val capReg = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val conversationManager = ConversationManager(ids, clock)
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = capReg,
            conversationManager = conversationManager,
            clock = clock,
        )
        val engine: OnDeviceLlmInference = LlamaServerInference(baseUrl = baseUrl)
        val provider = OnDeviceSlmProvider(modelHandle = engine, idGenerator = ids, clock = clock)
        val validator = IntentValidator(ToolRegistry(), ids, clock)

        val selected = if (limit != null) rows.take(limit) else rows
        val scored = ArrayList<Row>()
        for (row in selected) {
            val session = conversationManager.createSession().sessionId
            val turn = conversationManager.startTurn(session, row.utterance)
            val pack = assembler.assemble(session, turn.turnId, row.utterance)
            val t0 = System.nanoTime()
            val outcome: Row = try {
                val intent = provider.generate(pack)
                val latencyMs = (System.nanoTime() - t0) / 1_000_000
                val l5: Boolean? = if (intent.state == IntentState.PARSED && intent.requestedTool != null) {
                    when (validator.validate(intent)) {
                        is IntentValidationResult.Accepted -> true
                        is IntentValidationResult.Rejected -> false
                    }
                } else {
                    null
                }
                Row(
                    row.id, row.register, row.utterance, row.expectedTool,
                    intent.state.name, intent.requestedTool, l5, latencyMs, error = null,
                )
            } catch (e: Exception) {
                val latencyMs = (System.nanoTime() - t0) / 1_000_000
                Row(
                    row.id, row.register, row.utterance, row.expectedTool,
                    "PROVIDER_FAILURE", null, null, latencyMs,
                    error = "${e::class.simpleName}: ${e.message?.take(200)}",
                )
            }
            scored += outcome
            println(
                "  [${outcome.decodeState}] ${row.register} '${row.utterance}' -> " +
                    "tool=${outcome.parsedTool ?: "-"} l5=${outcome.l5Accepted ?: "-"} ${outcome.latencyMs}ms"
            )
        }

        val report = summarize(scored, baseUrl)
        Files.createDirectories(reportsDir)
        // Model-, prompt- AND decode-shape-derived filename (ADR-030, ADR-032 D2, ADR-033 D2):
        // the report names the model it measured, the prompt iteration it was measured under and
        // the grammar iteration that decoded it. ADR-030 stopped a model swap from overwriting —
        // or masquerading as — another model's numbers; ADR-032 closed the same hole for the
        // prompt after iteration 3's regression report was lost to a model-only filename;
        // ADR-033 closes it for the decode shape, which changes the decodable token space
        // WITHOUT changing the prompt — so under the iter-only name two different configurations
        // would still have collided.
        val out = reportsDir.resolve(reportFileName())
        Files.writeString(out, report)
        println()
        println("wrote $out")
        // The harness measures; it does not gate. Exit 0 with the numbers, whatever they are.
        return 0
    }

    private fun summarize(rows: List<Row>, baseUrl: String): String {
        val parsed = rows.count { it.decodeState == "PARSED" }
        val rejected = rows.count { it.decodeState == "REJECTED" }
        val providerFailures = rows.count { it.decodeState == "PROVIDER_FAILURE" }
        val toolExpected = rows.count { it.expectedTool != null }
        val toolCorrect = rows.count { it.expectedTool != null && it.parsedTool == it.expectedTool }
        val l5Accepted = rows.count { it.l5Accepted == true }
        val noToolHonest = rows.count { it.expectedTool == null && it.parsedTool == null }
        val byRegister = rows.groupBy { it.register }.entries.joinToString(", ") { (reg, rs) ->
            val p = rs.count { it.decodeState == "PARSED" }
            "\"$reg\": {\"rows\": ${rs.size}, \"parsed\": $p}"
        }
        val latencies = rows.map { it.latencyMs }.sorted()
        val p50 = latencies.getOrNull(latencies.size / 2) ?: 0
        val rowsJson = rows.joinToString(",\n") { r ->
            "    {\"id\": \"${r.id}\", \"register\": \"${r.register}\", \"decode\": \"${r.decodeState}\", " +
                "\"tool\": ${jsonStr(r.parsedTool)}, \"expectedTool\": ${jsonStr(r.expectedTool)}, " +
                "\"l5\": ${r.l5Accepted ?: "null"}, \"latencyMs\": ${r.latencyMs}, " +
                "\"error\": ${jsonStr(r.error)}}"
        }
        return buildString {
            append("{\n")
            append("  \"provenance\": {\n")
            append("    \"date\": \"${clock()}\",\n")
            append("    \"model\": \"${LlamaServerInference.MODEL_ID} (base, not SFT — ADR-028 D2)\",\n")
            append("    \"quantization\": \"Q4_K_M (ADR-030 — the bound artifact is ~1.59 GB, sha256 e0aee850…)\",\n")
            append("    \"engine\": \"llama.cpp llama-server (dev/eval rung, ADR-028 D3)\",\n")
            append("    \"baseUrl\": \"$baseUrl\",\n")
            // The prompt is versioned too (ADR-032): a measured row must name the prompt text
            // that produced it, or a later re-run against a changed preamble compares numbers
            // taken under a configuration that no longer exists.
            append("    \"prompt\": \"SlmPromptRenderer + envelope preamble iteration ${LlamaServerInference.PREAMBLE_ITERATION} (ADR-028 D2 / ADR-032)\",\n")
            // The decode shape is versioned for the same reason (ADR-033 D1): the grammar is a
            // second axis of the measured configuration, and it moves independently of the prompt.
            append("    \"grammar\": \"RESPONSE_JSON_SCHEMA iteration ${LlamaServerInference.GRAMMAR_ITERATION} (ADR-033 — requestedTool: JSON null or one of the 8 catalog ids; the string \\\"null\\\" is not a decodable token sequence)\",\n")
            append("    \"scoring\": \"decoder-rule-strict (SlmOutputDecoder acceptance; no partial credit, no repair)\",\n")
            append("    \"track\": \"ADR-024 D5 separate eval track — never the Gradle gate\"\n")
            append("  },\n")
            append("  \"totals\": {\"rows\": ${rows.size}, \"parsed\": $parsed, \"rejected\": $rejected, \"providerFailures\": $providerFailures},\n")
            append("  \"toolSelection\": {\"expected\": $toolExpected, \"correct\": $toolCorrect, \"noToolHonest\": $noToolHonest},\n")
            append("  \"l5Validation\": {\"accepted\": $l5Accepted},\n")
            append("  \"byRegister\": {$byRegister},\n")
            append("  \"latencyMs\": {\"p50\": $p50, \"max\": ${latencies.maxOrNull() ?: 0}},\n")
            append("  \"rows\": [\n")
            append(rowsJson)
            append("\n  ]\n")
            append("}\n")
        }
    }

    private fun jsonStr(v: String?): String = v?.let { "\"$it\"" } ?: "null"

    companion object {

        /**
         * The report filename — model, prompt iteration AND decode-shape iteration (ADR-030,
         * ADR-032 D2, ADR-033 D2). All three are axes of the measured configuration, and each
         * has at some point been able to overwrite, or masquerade as, another configuration's
         * numbers in this harness's history. A measured row names all three.
         */
        fun reportFileName(
            modelId: String = LlamaServerInference.MODEL_ID,
            preambleIteration: Int = LlamaServerInference.PREAMBLE_ITERATION,
            grammarIteration: Int = LlamaServerInference.GRAMMAR_ITERATION,
        ): String = "slm_eval_${modelId}_iter${preambleIteration}_grammar${grammarIteration}.json"
    }
}

/** CLI entry: --base-url=... --reports-dir=... --limit=N */
fun main(args: Array<String>) {
    var reportsDir: Path = Paths.get("build/eval")
    var baseUrl = LlamaServerInference.DEFAULT_BASE_URL
    var limit: Int? = null
    for (arg in args) {
        when {
            arg.startsWith("--reports-dir=") -> reportsDir = Paths.get(arg.substringAfter('='))
            arg.startsWith("--base-url=") -> baseUrl = arg.substringAfter('=')
            arg.startsWith("--limit=") -> limit = arg.substringAfter('=').toInt()
        }
    }
    val code = RealSlmEvalMain().run(reportsDir, baseUrl, limit)
    exitProcess(code)
}
