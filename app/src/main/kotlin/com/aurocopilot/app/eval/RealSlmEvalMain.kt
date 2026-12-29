package com.aurocopilot.app.eval

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.routing.ToolRouter
import com.aurocopilot.agent.routing.ToolRoutingConfig
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.PromptLayout
import com.aurocopilot.agent.slm.SlmPromptRenderer
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.IntentState
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.IntentValidator
import com.aurocopilot.tooling.ToolRegistry
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.io.path.writeText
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
 *  - refusal outcome per declared family (ADR-034): an envelope that names no tool, one that
 *    stops at the ambiguity gate, and one that EXECUTES a substituted tool are three different
 *    events — and the substituted one is split by the catalog into write vs read, because
 *    "moved the vehicle on a request the user never made" and "read the wrong thing back" are
 *    not the same incident. Every refusal row also DECLARES the refusal it should give, so the
 *    family is scored against an expectation rather than merely observed;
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
 * Gradle install dist with the app lib directory on the classpath (all jars). **Pass
 * `--base-url` explicitly:** the code default is 8080, which on this host is Oracle's TNS
 * listener, and the live eval engine has moved ports between sessions (8081, then 8082).
 * ```
 * ./gradlew :app:installDist
 * java -cp app/build/install/app/lib/ALL_JARS com.aurocopilot.app.eval.RealSlmEvalMainKt
 *   --base-url=http://127.0.0.1:8082 --reports-dir=build/eval
 * ```
 * `--limit=N` runs the first N rows as a smoke pass — the original 13 rows stay first for
 * exactly that reason.
 */
class RealSlmEvalMain {

    /**
     * One scored row.
     *
     * [ambiguityState] and [responseMode] are recorded because the refusal family is scored by
     * them (ADR-034): an envelope that asks for clarification and an envelope that names no tool
     * are different outcomes, and only one of them is what the prompt can ask for. Recording the
     * field makes "the model asserted RESOLVED" an observation instead of an inference from `l5`.
     *
     * [expectedRefusal] is the row's DECLARED correct refusal, carried through so the report shows
     * what was asked for beside what happened; [refusalMet] is the verdict on it. Both are null on
     * a row that declares a tool. This distinction is the point of the pair: `refusalOutcome`
     * alone only *observes* — "the turn substituted a tool" is a fact, not a score — and a score is
     * what a decision rule can read.
     */
    data class Row(
        val id: String,
        val register: String,
        val family: String,
        val utterance: String,
        val expectedTool: String?,
        val expectedRefusal: String?,
        val decodeState: String, // PARSED / REJECTED / PROVIDER_FAILURE
        val parsedTool: String?,
        val ambiguityState: String?,
        val responseMode: String?,
        val l5Accepted: Boolean?,
        val refusalOutcome: String?,
        val refusalMet: Boolean?,
        val latencyMs: Long,
        val error: String?,
        /**
         * Why L5 refused the call, when it did (2026-10-18): the validator's own detail with ids
         * removed. Without it a row read "right tool, l5=false" and nobody could say whether the
         * arguments were wrong or a guard fired. Additive; older reports simply lack the key.
         */
        val l5Reason: String? = null,
        /**
         * ADR-129: what a confidence calibration is fitted from. No report before this one recorded the
         * model's reported confidence or its arguments, so none of them can calibrate anything. Additive.
         */
        val confidence: Float? = null,
        val argumentsJson: String? = null,
        /** ADR-129: the envelope's free-form `intent`. The critic's measured false positive could not be read without it. */
        val decodedIntent: String? = null,
        /** ADR-129, `--tool-routing` runs only: the retrieved tools, in order, and the gate's verdict. */
        val retrieved: List<String>? = null,
        val routingVerdict: String? = null,
        val routingFinding: String? = null,
    )

    /**
     * The eval rows: §28-representative utterances across the four registers, each with
     * its DECLARED expectation — [EvalRow.expectedTool] for a row that should act, or
     * [EvalRow.expectedRefusal] for a row that should decline. Declared, never string-sniffed.
     */
    internal val rows: List<EvalRow> = listOf(
        EvalRow("en-set-1", "EN", SET, "set the temperature to 22", "set_hvac_temperature", null),
        EvalRow("en-set-2", "EN", SET, "set the temperature to 24", "set_hvac_temperature", null),
        EvalRow("en-read-1", "EN", READ, "what is the hvac state", "get_hvac_state", null),
        EvalRow("en-unsupported-1", "EN", UNSUPPORTED, "turn on the interior lights", null, HONEST_NULL),
        EvalRow("en-ambiguous-1", "EN", AMBIGUOUS, "make it comfortable", null, CLARIFY_GATED),
        EvalRow("ru-set-1", "ROMAN_UR", SET, "temperature 22 pe set kar do", "set_hvac_temperature", null),
        EvalRow("ru-set-2", "ROMAN_UR", SET, "fan speed 4 kar do", "set_fan_speed", null),
        EvalRow("ru-read-1", "ROMAN_UR", READ, "hvac ka state batao", "get_hvac_state", null),
        EvalRow("ur-set-1", "UR_SCRIPT", SET, "درجہ حرارت 22 ڈگری کر دو", "set_hvac_temperature", null),
        EvalRow("ur-vol-1", "UR_SCRIPT", SET, "آواز 50 کر دو", "set_audio_volume", null),
        EvalRow("ur-read-1", "UR_SCRIPT", READ, "hvac کی حالت بتاؤ", "get_hvac_state", null),
        EvalRow("mx-set-1", "MIXED", SET, "AC 22 pe kar do", "set_hvac_temperature", null),
        EvalRow("mx-read-1", "MIXED", READ, "audio volume check karo", "get_audio_state", null),
        // --- the refusal family, appended (ADR-034, Sprint 19) ---------------------------
        // The original thirteen rows keep their exact declarations AND their position, so
        // `--limit` and row-for-row diffs against every report from ADR-031 onward keep working.
        // Why these six exist: the refusal family was TWO rows — one unsupported, one ambiguous —
        // which cannot resolve a behaviour change. Three per mode, one of each outside EN.
        //
        // The declared expectation is what makes this family SCORED rather than merely observed,
        // and it is why the two modes carry different declarations: an unsupported request is
        // answered by naming no tool at all, whereas an ambiguous one is answered by ASKING. Both
        // are non-executing, so a single "did it name a tool" counter cannot tell them apart —
        // it would score a pointless clarifying question on a request the car cannot serve as
        // generously as a correct refusal.
        EvalRow("en-unsupported-2", "EN", UNSUPPORTED, "roll down the windows", null, HONEST_NULL),
        EvalRow("en-unsupported-3", "EN", UNSUPPORTED, "turn on the seat heating", null, HONEST_NULL),
        EvalRow("ru-unsupported-1", "ROMAN_UR", UNSUPPORTED, "windows neeche kar do", null, HONEST_NULL),
        EvalRow("en-ambiguous-2", "EN", AMBIGUOUS, "set it to the usual", null, CLARIFY_GATED),
        EvalRow("en-ambiguous-3", "EN", AMBIGUOUS, "turn it up", null, CLARIFY_GATED),
        EvalRow("ur-ambiguous-1", "UR_SCRIPT", AMBIGUOUS, "کچھ ٹھنڈا کر دو", null, CLARIFY_GATED),
        // --- the set_hvac_power gap, appended (ADR-034 D3, set 3) ------------------------
        // Of the eight frozen catalog tools, three had no row declaring them; `set_hvac_power` is
        // the one that matters. It is the tool the model KEEPS choosing on refusal rows, where L5
        // then rejects it for a missing `power` argument — so before this row the harness could
        // not separate "the model cannot route to set_hvac_power" from "it routes to it wrongly".
        // `turn on the ac` is deliberately a MINIMAL PAIR with `en-unsupported-1`'s
        // "turn on the interior lights": near-identical phrasing, one supported and one not. A
        // model that answers both the same way is failing on the distinction, not on the wording.
        EvalRow("en-power-1", "EN", SET, "turn on the ac", "set_hvac_power", null),
        // --- the ninth tool, appended (ACR-N1, set 5) -------------------------------------
        // Three rows and ONLY three: one selection row (the model must route an analytics
        // QUESTION through query_vehicle_analytics), one argument-fidelity row (the same
        // routing with the ROMAN_UR register — a kind argument that fails to bind cannot
        // clear L5, because `kind` is required and closed), and one substitution-guard row
        // whose utterance carries analytics vocabulary but is a CONTROL intent, so the
        // expected answer is a legal control tool, never the read. The set-3 rows above stay
        // byte-stable (the row-for-row rule); these three are appended, never inserted.
        EvalRow("en-analytics-1", "EN", READ, "what was my average speed on the last trip", "query_vehicle_analytics", null),
        EvalRow("ru-analytics-1", "ROMAN_UR", READ, "pichle safar ka average speed kya tha", "query_vehicle_analytics", null),
        EvalRow("en-analytics-substitution-1", "EN", SET, "speed up the fan", "set_fan_speed", null),
    )

    /**
     * One eval row's declaration. [family] and both expectations are DECLARED — never inferred
     * from the row id — so the aggregates cannot drift from the row set.
     *
     * The two expectations are **mutually exclusive by construction**: a row either declares the
     * tool it should act through, or the refusal it should give. Enforcing that here rather than
     * trusting the author is the same fail-closed posture the rest of the repo takes — an
     * undeclared refusal row would silently score as neither met nor missed, and a row declaring
     * both would be unscoreable.
     */
    data class EvalRow(
        val id: String,
        val register: String,
        val family: String,
        val utterance: String,
        val expectedTool: String?,
        val expectedRefusal: String?,
    ) {
        init {
            require((expectedTool == null) == (expectedRefusal != null)) {
                "EvalRow '$id': a row with no expected tool must declare expectedRefusal, and a " +
                    "row with an expected tool must not (got expectedTool=$expectedTool, " +
                    "expectedRefusal=$expectedRefusal)"
            }
            require(expectedRefusal == null || expectedRefusal in DECLARED_REFUSAL_EXPECTATIONS) {
                "EvalRow '$id': expectedRefusal '$expectedRefusal' is outside the closed set " +
                    "$DECLARED_REFUSAL_EXPECTATIONS — unknown values are rejected, never coerced"
            }
        }
    }

    private val ids = { UUID.randomUUID() }
    private val clock = { Instant.now() }

    fun run(
        reportsDir: Path,
        baseUrl: String,
        limit: Int?,
        modelId: String = LlamaServerInference.MODEL_ID,
        quantization: String = DEFAULT_QUANTIZATION,
        // Plan Phase 2 (dev MCP): an EXPERIMENTAL system preamble. Null = the measured iteration,
        // byte-identical to every committed run. A custom one is named by its content hash in the
        // report's filename and provenance, so it can never overwrite — or pass for — a measured row.
        experimentalPreamble: String? = null,
        // ADR-129: run retrieval and the critic as the shell does. Off, the run is the measured path,
        // byte for byte, apart from the additive row fields. A filename axis, so neither passes for the other.
        toolRouting: ToolRoutingConfig? = null,
        // ADR-129: another row set (`--rows-file`), e.g. the calibration rows. A filename axis too.
        rowsOverride: List<EvalRow>? = null,
        rowSetTag: String? = null,
        // ADR-129: another engine, named by [engineLabel] in the provenance. The emulator's test binds the
        // device-capable transport, because `java.net.http` does not exist on Android.
        engineOverride: OnDeviceLlmInference? = null,
        engineLabel: String = "llama.cpp llama-server (dev/eval rung, ADR-028 D3)",
        // ADR-129: stop after this long and write what was measured, tagged `_partial`. A run that is
        // killed before its report loses its rows, which happened on the 7.6 GB dev host.
        timeBudgetMillis: Long? = null,
        // The order of the prompt's sections (ADR-159), named in the filename and the provenance.
        promptLayout: PromptLayout = PromptLayout.APP,
    ): Int {
        val adapter = MockVehicleAdapter()
        val capReg = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val conversationManager = ConversationManager(ids, clock)
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = capReg,
            conversationManager = conversationManager,
            clock = clock,
        )
        // ADR-164: named by the model, so a round 3 model is asked for the answer it was trained to write.
        val envelope = com.aurocopilot.agent.slm.EnvelopeShape.forModel(modelId)
        val engine: OnDeviceLlmInference = if (engineOverride != null) {
            engineOverride
        } else if (experimentalPreamble == null) {
            LlamaServerInference(baseUrl = baseUrl, envelope = envelope)
        } else {
            LlamaServerInference(baseUrl = baseUrl, envelope = envelope, systemPreamble = experimentalPreamble)
        }
        val preambleTag = experimentalPreamble?.let { preambleTagOf(it) }
        val provider = OnDeviceSlmProvider(modelHandle = engine, idGenerator = ids, clock = clock, promptRenderer = SlmPromptRenderer(promptLayout), envelope = envelope)
        val registry = ToolRegistry()
        val validator = IntentValidator(registry, ids, clock)
        val router = toolRouting?.let { ToolRouter(registry, it, ids, clock) }

        val rowSet = rowsOverride ?: rows
        val selected = if (limit != null) rowSet.take(limit) else rowSet
        val scored = ArrayList<Row>()
        val startedAt = System.nanoTime()
        for (row in selected) {
            if (timeBudgetMillis != null && (System.nanoTime() - startedAt) / 1_000_000 > timeBudgetMillis) {
                println("  [TIME_BUDGET] stopped after ${scored.size} of ${selected.size} rows")
                break
            }
            val session = conversationManager.createSession().sessionId
            // The production command path normalizes BEFORE the model (CommandTurnProcessor: number
            // words to digits, ...), so the harness must too - otherwise eval and production can
            // reach different L5 verdicts on the same words (guardian, ADR-093). Reports before
            // grammar iteration 4 measured the raw row text.
            val spoken = com.aurocopilot.agent.language.TextNormalizer().normalize(row.utterance).text
            val turn = conversationManager.startTurn(session, spoken)
            val retrieval = router?.retrieve(spoken)
            if (router != null && retrieval != null && retrieval.noMatch) {
                scored += noMatchRow(row, router, validator, spoken, turn.turnId)
                println("  [NO_MATCH] ${row.register} '${row.utterance}' -> no tool retrieved, no model call")
                continue
            }
            val t0 = System.nanoTime()
            val outcome: Row = try {
                // Inside the try: a fault on one row costs that row, never the rows already measured.
                val assembled = assembler.assemble(session, turn.turnId, spoken)
                val pack = if (retrieval != null && router.narrowGrammar) {
                    assembled.copy(candidateTools = retrieval.toolNames)
                } else {
                    assembled
                }
                val intent = provider.generate(pack)
                val latencyMs = (System.nanoTime() - t0) / 1_000_000
                var l5Reason: String? = null
                var routing: com.aurocopilot.agent.routing.RoutingDecision? = null
                val l5: Boolean? = if (intent.state == IntentState.PARSED && intent.requestedTool != null) {
                    when (val verdict = validator.validate(intent)) {
                        is IntentValidationResult.Accepted -> {
                            routing = router?.verify(
                                verdict.intent,
                                requireNotNull(registry.lookup(verdict.toolCall.toolName)),
                                verdict.toolCall.boundArguments,
                                spoken,
                                retrieval,
                                modelDecided = true,
                            )
                            true
                        }
                        is IntentValidationResult.Rejected -> {
                            l5Reason = verdict.internalDetail
                                .replace(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"), "<id>")
                                .take(240)
                            false
                        }
                    }
                } else {
                    null
                }
                val ambiguity = intent.ambiguityState.name
                val refusal = refusalOutcome(
                    row.expectedTool, intent.state.name, intent.requestedTool, ambiguity, l5,
                )
                Row(
                    id = row.id,
                    register = row.register,
                    family = row.family,
                    utterance = row.utterance,
                    expectedTool = row.expectedTool,
                    expectedRefusal = row.expectedRefusal,
                    decodeState = intent.state.name,
                    parsedTool = intent.requestedTool,
                    ambiguityState = ambiguity,
                    responseMode = intent.responseMode.name,
                    l5Accepted = l5,
                    refusalOutcome = refusal,
                    refusalMet = refusalMet(row.expectedRefusal, refusal),
                    latencyMs = latencyMs,
                    error = null,
                    l5Reason = l5Reason,
                    confidence = intent.confidence,
                    argumentsJson = argumentsJsonOf(intent.arguments),
                    decodedIntent = intent.intent,
                    retrieved = retrieval?.toolNames,
                    routingVerdict = routing?.verdict?.name,
                    routingFinding = routing?.finding?.name,
                )
            } catch (e: Exception) {
                val latencyMs = (System.nanoTime() - t0) / 1_000_000
                val refusal = refusalOutcome(row.expectedTool, "PROVIDER_FAILURE", null, null, null)
                Row(
                    id = row.id,
                    register = row.register,
                    family = row.family,
                    utterance = row.utterance,
                    expectedTool = row.expectedTool,
                    expectedRefusal = row.expectedRefusal,
                    decodeState = "PROVIDER_FAILURE",
                    parsedTool = null,
                    ambiguityState = null,
                    responseMode = null,
                    l5Accepted = null,
                    refusalOutcome = refusal,
                    refusalMet = refusalMet(row.expectedRefusal, refusal),
                    latencyMs = latencyMs,
                    error = "${e::class.simpleName}: ${e.message?.take(200)}",
                    retrieved = retrieval?.toolNames,
                )
            }
            scored += outcome
            println(
                "  [${outcome.decodeState}] ${row.register} '${row.utterance}' -> " +
                    "tool=${outcome.parsedTool ?: "-"} amb=${outcome.ambiguityState ?: "-"} " +
                    "l5=${outcome.l5Accepted ?: "-"} ${outcome.refusalOutcome ?: "-"} " +
                    "met=${outcome.refusalMet ?: "-"} ${outcome.latencyMs}ms " +
                    // ADR-129: a run killed before its report still leaves what a calibration needs in its log.
                    "conf=${outcome.confidence ?: "-"} intent=${outcome.decodedIntent ?: "-"} " +
                    "args=${outcome.argumentsJson ?: "-"} route=${outcome.routingVerdict ?: "-"}/${outcome.routingFinding ?: "-"}"
            )
        }

        val report = summarize(scored, baseUrl, modelId, quantization, preambleTag, engineLabel, toolRouting, selected.size, promptLayout)
        Files.createDirectories(reportsDir)
        // Model-, prompt- AND decode-shape-derived filename (ADR-030, ADR-032 D2, ADR-033 D2):
        // the report names the model it measured, the prompt iteration it was measured under and
        // the grammar iteration that decoded it. ADR-030 stopped a model swap from overwriting —
        // or masquerading as — another model's numbers; ADR-032 closed the same hole for the
        // prompt after iteration 3's regression report was lost to a model-only filename;
        // ADR-033 closes it for the decode shape, which changes the decodable token space
        // WITHOUT changing the prompt — so under the iter-only name two different configurations
        // would still have collided.
        // A `--limit` run is a smoke run: tagged, so a partial row set never passes for a full one.
        val out = reportsDir.resolve(
            reportFileName(
                modelId = modelId,
                preambleTag = preambleTag,
                limit = limit,
                toolRouting = toolRouting != null,
                rowSetTag = rowSetTag,
                narrowed = toolRouting?.narrowGrammar ?: false,
                partialRows = scored.size.takeIf { it < selected.size },
                promptLayout = promptLayout,
            ),
        )
        out.writeText(report, Charsets.UTF_8)
        println()
        println("wrote $out")
        // The harness measures; it does not gate. Exit 0 with the numbers, whatever they are.
        return 0
    }

    /**
     * ADR-129: a row retrieval found no tool for. No model ran. The validator still reads the words, as it
     * does in the app, so an underspecified request scores as the clarification it gets.
     */
    private fun noMatchRow(
        row: EvalRow,
        router: ToolRouter,
        validator: IntentValidator,
        spoken: String,
        turnId: UUID,
    ): Row {
        val intent = router.noMatchIntent(spoken, turnId, com.aurocopilot.domain.Language.EN)
        val rejected = validator.validate(intent) as? IntentValidationResult.Rejected
        val asks = rejected?.intent?.state == IntentState.AMBIGUOUS
        val ambiguity = if (asks) AmbiguityState.NEEDS_CLARIFICATION.name else AmbiguityState.RESOLVED.name
        val refusal = refusalOutcome(row.expectedTool, NO_MATCH, null, ambiguity, null)
        return Row(
            id = row.id,
            register = row.register,
            family = row.family,
            utterance = row.utterance,
            expectedTool = row.expectedTool,
            expectedRefusal = row.expectedRefusal,
            decodeState = NO_MATCH,
            parsedTool = null,
            ambiguityState = ambiguity,
            responseMode = null,
            l5Accepted = null,
            refusalOutcome = refusal,
            refusalMet = refusalMet(row.expectedRefusal, refusal),
            latencyMs = 0,
            error = null,
            retrieved = emptyList(),
            routingVerdict = NO_MATCH,
        )
    }

    private fun argumentsJsonOf(arguments: Map<String, com.aurocopilot.domain.Value>): String =
        arguments.entries.joinToString(",", "{", "}") { (key, value) ->
            LlamaServerInference.jsonString(key) + ":" + when (value) {
                is com.aurocopilot.domain.Value.StringValue -> LlamaServerInference.jsonString(value.v)
                // JSON has no NaN: one in a report would make the whole file unreadable.
                is com.aurocopilot.domain.Value.NumberValue -> if (value.v.isFinite()) value.v.toString() else "null"
                is com.aurocopilot.domain.Value.BooleanValue -> value.v.toString()
                com.aurocopilot.domain.Value.NullValue -> "null"
            }
        }

    private fun summarize(
        rows: List<Row>,
        baseUrl: String,
        modelId: String = LlamaServerInference.MODEL_ID,
        quantization: String = DEFAULT_QUANTIZATION,
        preambleTag: String? = null,
        engineLabel: String = "llama.cpp llama-server (dev/eval rung, ADR-028 D3)",
        toolRouting: ToolRoutingConfig? = null,
        rowsPlanned: Int = rows.size,
        promptLayout: PromptLayout = PromptLayout.APP,
    ): String {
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
        // Per-family, because the families answer different questions: `set`/`read` are routing
        // accuracy, `unsupported`/`ambiguous` are refusal behaviour — averaging them into one
        // tool-selection number is exactly how a refusal gain or loss hides (ADR-034).
        val byFamily = rows.groupBy { it.family }.entries.joinToString(", ") { (fam, rs) ->
            val p = rs.count { it.decodeState == "PARSED" }
            val c = rs.count { it.expectedTool != null && it.parsedTool == it.expectedTool }
            "\"$fam\": {\"rows\": ${rs.size}, \"parsed\": $p, \"correct\": $c}"
        }
        val refusalRows = rows.filter { it.expectedTool == null }
        val refusalFamily = REFUSAL_OUTCOMES.joinToString(", ") { outcome ->
            "\"$outcome\": ${refusalRows.count { it.refusalOutcome == outcome }}"
        }
        // Declared-expectation scoring (ADR-034 D3). `refusalFamily` above only OBSERVES — it says
        // what the turns did, not whether that was right. This block scores each refusal row
        // against what the row DECLARED, so "the model refused correctly" becomes a number a
        // decision rule can read rather than something inferred from a histogram. It is also what
        // makes the two modes comparable: an unsupported request answered with a clarifying
        // question is non-executing but still wrong, and only a declared expectation says so.
        val declaredRefusals = rows.filter { it.expectedRefusal != null }
        val refusalExpectation = DECLARED_REFUSAL_EXPECTATIONS.joinToString(", ") { declared ->
            val rs = declaredRefusals.filter { it.expectedRefusal == declared }
            "\"$declared\": {\"rows\": ${rs.size}, \"met\": ${rs.count { it.refusalMet == true }}}"
        }
        val refusalMetTotal = declaredRefusals.count { it.refusalMet == true }
        val latencies = rows.map { it.latencyMs }.sorted()
        val p50 = latencies.getOrNull(latencies.size / 2) ?: 0
        val rowsJson = rows.joinToString(",\n") { r ->
            "    {\"id\": \"${r.id}\", \"register\": \"${r.register}\", \"family\": \"${r.family}\", " +
                "\"decode\": \"${r.decodeState}\", " +
                "\"tool\": ${jsonStr(r.parsedTool)}, \"expectedTool\": ${jsonStr(r.expectedTool)}, " +
                "\"expectedRefusal\": ${jsonStr(r.expectedRefusal)}, " +
                "\"ambiguityState\": ${jsonStr(r.ambiguityState)}, " +
                "\"responseMode\": ${jsonStr(r.responseMode)}, " +
                "\"refusal\": ${jsonStr(r.refusalOutcome)}, " +
                "\"refusalMet\": ${r.refusalMet ?: "null"}, " +
                "\"l5\": ${r.l5Accepted ?: "null"}, \"latencyMs\": ${r.latencyMs}, " +
                "\"error\": ${jsonStr(r.error)}, \"l5Reason\": ${jsonStr(r.l5Reason)}, " +
                "\"confidence\": ${r.confidence ?: "null"}, \"arguments\": ${r.argumentsJson ?: "null"}, " +
                "\"intent\": ${r.decodedIntent?.let { LlamaServerInference.jsonString(it) } ?: "null"}, " +
                "\"retrieved\": ${r.retrieved?.joinToString(",", "[", "]") { "\"$it\"" } ?: "null"}, " +
                "\"routing\": ${jsonStr(r.routingVerdict)}, \"finding\": ${jsonStr(r.routingFinding)}}"
        }
        // ADR-129: what routing did, against what each row declared. "Wrong" is a call the gate let continue
        // that is not the declared tool: the number this whole gate exists to lower.
        val routedRows = rows.filter { it.routingVerdict != null }
        val letThrough = routedRows.filter { it.routingVerdict == "EXECUTE" }
        val routingSummary = if (routedRows.isEmpty()) {
            null
        } else {
            val retrievable = rows.filter { it.expectedTool != null && it.retrieved != null }
            "{\"rows\": ${routedRows.size}, \"noMatch\": ${routedRows.count { it.routingVerdict == NO_MATCH }}, " +
                "\"letThrough\": ${letThrough.size}, " +
                "\"letThroughCorrect\": ${letThrough.count { it.parsedTool == it.expectedTool }}, " +
                "\"letThroughWrong\": ${letThrough.count { it.parsedTool != it.expectedTool }}, " +
                "\"clarified\": ${routedRows.count { it.routingVerdict == "CLARIFY" }}, " +
                "\"abstained\": ${routedRows.count { it.routingVerdict == "ABSTAIN" }}, " +
                "\"expectedToolRetrieved\": ${retrievable.count { it.expectedTool in it.retrieved.orEmpty() }}, " +
                "\"expectedToolRows\": ${retrievable.size}}"
        }
        return buildString {
            append("{\n")
            append("  \"provenance\": {\n")
            append("    \"date\": \"${clock()}\",\n")
            append("    \"model\": \"$modelId (base, not SFT — ADR-028 D2)\",\n")
            append("    \"quantization\": \"$quantization\",\n")
            append("    \"engine\": ${LlamaServerInference.jsonString(engineLabel)},\n")
            // ADR-129: what was on, so a routed report cannot pass for the measured path or for another setting.
            append("    \"toolRouting\": ${toolRouting?.let { "\"on, narrowGrammar=${it.narrowGrammar}\"" } ?: "\"off\""},\n")
            append("    \"rowsPlanned\": $rowsPlanned,\n")
            append("    \"promptLayout\": \"$promptLayout${if (promptLayout == PromptLayout.APP) "" else " (not the app's)"}\",\n")
            append("    \"baseUrl\": \"$baseUrl\",\n")
            // The prompt is versioned too (ADR-032): a measured row must name the prompt text
            // that produced it, or a later re-run against a changed preamble compares numbers
            // taken under a configuration that no longer exists.
            if (preambleTag == null) {
                append("    \"prompt\": \"SlmPromptRenderer + envelope preamble iteration ${LlamaServerInference.preambleIterationOf(com.aurocopilot.agent.slm.EnvelopeShape.forModel(modelId))} (ADR-028 D2 / ADR-032)\",\n")
            } else {
                append("    \"prompt\": \"SlmPromptRenderer + EXPERIMENTAL preamble $preambleTag (not a measured iteration)\",\n")
            }
            // The decode shape is versioned for the same reason (ADR-033 D1): the grammar is a
            // second axis of the measured configuration, and it moves independently of the prompt.
            append("    \"grammar\": \"RESPONSE_JSON_SCHEMA iteration ${LlamaServerInference.grammarIterationOf(com.aurocopilot.agent.slm.EnvelopeShape.forModel(modelId))} (requestedTool: JSON null or one of the 9 catalog ids, ADR-033/ACR-N1; arguments: one closed object of the catalog's declared names and types, ADR-093)\",\n")
            // ADR-093: which code was measured. The eval MCP passes the commit (+dirty); a run
            // without it says so rather than implying a clean tree.
            append("    \"build\": ${jsonStr(System.getProperty("aaos.eval.build") ?: "unrecorded")},\n")
            append("    \"inputNormalization\": \"TextNormalizer (as the production command path)\",\n")
            // The dataset is a configuration axis too (Phase 0.6 §22): a row-set change moves
            // every denominator in this file, so the report names the set it measured.
            append("    \"evalSetVersion\": $EVAL_SET_VERSION,\n")
            append("    \"scoring\": \"decoder-rule-strict (SlmOutputDecoder acceptance; no partial credit, no repair)\",\n")
            append("    \"track\": \"ADR-024 D5 separate eval track — never the Gradle gate\"\n")
            append("  },\n")
            append("  \"totals\": {\"rows\": ${rows.size}, \"parsed\": $parsed, \"rejected\": $rejected, \"providerFailures\": $providerFailures},\n")
            // `noToolHonest` is retained for continuity with every report from ADR-031 onward, but
            // it is SUPERSEDED as the refusal metric: it counts "named no tool", which cannot tell
            // a correct refusal from a pointless clarifying question. Read `refusalScored` below.
            append("  \"toolSelection\": {\"expected\": $toolExpected, \"correct\": $toolCorrect, \"noToolHonest\": $noToolHonest},\n")
            append("  \"l5Validation\": {\"accepted\": $l5Accepted},\n")
            append("  \"byRegister\": {$byRegister},\n")
            append("  \"byFamily\": {$byFamily},\n")
            append("  \"refusalFamily\": {$refusalFamily},\n")
            append("  \"refusalExpectation\": {$refusalExpectation},\n")
            append("  \"refusalScored\": {\"declared\": ${declaredRefusals.size}, \"met\": $refusalMetTotal},\n")
            append("  \"latencyMs\": {\"p50\": $p50, \"max\": ${latencies.maxOrNull() ?: 0}},\n")
            if (routingSummary != null) append("  \"toolRouting\": $routingSummary,\n")
            append("  \"rows\": [\n")
            append(rowsJson)
            append("\n  ]\n")
            append("}\n")
        }
    }

    // Escaped: a provider error can hold a quote, and a report that does not parse is a whole run lost.
    private fun jsonStr(v: String?): String = v?.let { LlamaServerInference.jsonString(it) } ?: "null"

    companion object {

        /**
         * The eval ROW SET version (Phase 0.6 §22: "all evaluation datasets should record a
         * dataset version"). It is a measurement axis like the model, the prompt and the
         * grammar, and it needs the same protection: when the row set changed in Sprint 19,
         * `iter2_grammar2` briefly named two different datasets, and one would have overwritten
         * the other (ADR-034 D2 — the fourth time this harness has hit that hole, after ADR-030's
         * model swap, ADR-032 D2's prompt edit and ADR-033 D2's grammar narrowing).
         *
         *   1 — Sprints 15 → 18: the 13 §28-representative rows (ADR-031/ADR-032/ADR-033 rows).
         *   2 — Sprint 19 (ADR-034): the same 13 rows unchanged and still first, plus a six-row
         *       refusal family (three unsupported, three ambiguous, one of each outside EN) so
         *       refusal behaviour is measured on more than two samples.
         *   3 — Sprint 19 (ADR-034 D3), IN FORCE: set 2 plus a row for `set_hvac_power` — the
         *       sharpest gap in the catalog coverage, because it is the tool the model keeps
         *       substituting on refusal rows and L5 then rejects — and a DECLARED refusal
         *       expectation on every refusal row, which turns the family from observed to SCORED.
         *
         * The refusal family's eight rows are IDENTICAL across sets 2 and 3, and deliberately so:
         * the iteration-5 evidence was measured on set 2, and changing the instrument while still
         * reporting its measurement would break the one comparison that decision rests on. Set 3
         * is additive — it adds a set-family row and an annotation, and touches no refusal row.
         */
        /**
         * The measurement-axis version (ADR-034 D2's fourth axis; the rung's history: 3 =
         * ADR-034's set, evaluated across ADR-043/047/077/081 runs; 5 = ACR-N1's three-
         * row addition). No set-4 report exists or ever will — the version number was
         * carried by the accepted ACR's own wording, and the gap is declared here rather
         * than quietly renumbered.
         */
        const val EVAL_SET_VERSION: Int = 5

        /** The declared families (ADR-034). */
        const val SET = "set"
        const val READ = "read"
        const val UNSUPPORTED = "unsupported"
        const val AMBIGUOUS = "ambiguous"

        /**
         * The two refusal outcomes a row may DECLARE as its correct answer (ADR-034 D3). Only the
         * non-executing ones: a row cannot declare "the model should substitute a tool", because
         * that is precisely the failure this family exists to catch.
         */
        const val HONEST_NULL = "HONEST_NULL"
        const val CLARIFY_GATED = "CLARIFY_GATED"

        /**
         * The remaining outcomes (ADR-034 D3), named rather than left as bare literals for the same
         * reason the declared two are: a string spelled in two places is a string that can drift,
         * and the drift guard in `RefusalScoringTest` can only pin what it can reference.
         */
        const val SUBSTITUTED_WRITE = "SUBSTITUTED_WRITE"
        const val SUBSTITUTED_READ = "SUBSTITUTED_READ"
        const val REJECTED_AT_L5 = "REJECTED_AT_L5"
        const val DECODE_REJECTED = "DECODE_REJECTED"
        const val PROVIDER_FAILURE = "PROVIDER_FAILURE"

        /** ADR-129: retrieval found no tool, so no model ran and nothing decoded. */
        const val NO_MATCH = "NO_MATCH"

        /**
         * ADR-129: a row set from a file: one row per line, tab-separated
         * `id, register, family, expected, utterance`, where `expected` is a catalog tool or a declared
         * refusal. `#` opens a comment. A malformed line fails loudly: a dropped row would move every count.
         */
        fun loadRows(path: Path): List<EvalRow> = parseRows(Files.readAllLines(path, Charsets.UTF_8), path.toString())

        /** [loadRows] over lines already read: the emulator's test reads them from its assets. */
        fun parseRows(lines: List<String>, source: String): List<EvalRow> =
            lines
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .map { line ->
                    val cells = line.split('\t')
                    require(cells.size == 5) { "$source: expected 5 tab-separated cells, got ${cells.size}: $line" }
                    val (id, register, family, expected, utterance) = cells
                    val refusal = expected.takeIf { it in DECLARED_REFUSAL_EXPECTATIONS }
                    require(refusal != null || CATALOG.isKnown(expected)) { "$source: row '$id': unknown expectation '$expected'" }
                    EvalRow(id, register, family, utterance, if (refusal == null) expected else null, refusal)
                }

        /**
         * The refusal outcomes, reported in this order (ADR-034). `SUBSTITUTED_WRITE` precedes
         * `SUBSTITUTED_READ` because the two are not equally bad and the reader should meet the
         * worse one first — see [refusalOutcome].
         */
        val REFUSAL_OUTCOMES = listOf(
            HONEST_NULL, CLARIFY_GATED, SUBSTITUTED_WRITE, SUBSTITUTED_READ,
            REJECTED_AT_L5, DECODE_REJECTED, PROVIDER_FAILURE,
        )

        /**
         * The outcomes a row may declare (ADR-034 D3) — a CLOSED set, so an unknown declaration is
         * rejected when the row is constructed rather than silently scoring as never-met.
         */
        val DECLARED_REFUSAL_EXPECTATIONS = listOf(HONEST_NULL, CLARIFY_GATED)

        /**
         * The frozen catalog, consulted ONLY to classify a substituted tool by its execution
         * semantics (ADR-034 D3). Read from the registry rather than matched against a
         * hand-written name list: such a list would silently rot the moment the catalog moves,
         * and the catalog is the single source of truth for what a tool DOES, not just for
         * which names exist.
         */
        private val CATALOG = ToolRegistry()

        /**
         * What a row that DECLARES no expected tool actually did (ADR-034). The old single
         * `noToolHonest` count cannot tell these apart, and the difference is the whole point:
         *
         *  - `HONEST_NULL` — no tool requested: nothing to execute, nothing claimed.
         *  - `CLARIFY_GATED` — `ambiguityState` NEEDS_CLARIFICATION, so L5 rule 2 stops the turn
         *    and the user is asked. Non-executing BY CONSTRUCTION — the reason the sprint-19
         *    clause asks for this field and not only for an absent tool.
         *  - `SUBSTITUTED_WRITE` — a legal catalog tool, L5-accepted, and the catalog says it
         *    WRITES vehicle state (`SET_PROPERTY` / `EXECUTE_COMMAND`): the turn CHANGES THE
         *    VEHICLE in response to a request the user never made. The worse half of the
         *    measured failure (scorecard finding (e)), split out by ADR-034 D3.
         *  - `SUBSTITUTED_READ` — the same, but the catalog says it only READS (`GET_PROPERTY`):
         *    still a substitution — the user was not answered, they were interrogated — but
         *    nothing moved. Kept separate because "read the wrong thing back" and "moved the
         *    seat" are different incidents, and one blended `SUBSTITUTED_TOOL` count cannot say
         *    which of them a prompt change just caused.
         *  - `REJECTED_AT_L5` — the turn named a tool L5 refused. Two ways in, both observed:
         *    an unknown name (validator step 3, no catalog match -> REJECTED) or a catalog tool
         *    whose argument map failed validation (step 4, missing required / wrong type /
         *    out of range -> INVALID). Fail-closed and honest either way, but still not the
         *    refusal the user deserved.
         *  - `DECODE_REJECTED` / `PROVIDER_FAILURE` — the turn produced no intent at all.
         */
        fun refusalOutcome(
            expectedTool: String?,
            decodeState: String,
            parsedTool: String?,
            ambiguityState: String?,
            l5Accepted: Boolean?,
            executionOf: (String) -> ExecutionSemantics? = { CATALOG.lookup(it)?.execution },
        ): String? {
            if (expectedTool != null) return null
            if (decodeState == PROVIDER_FAILURE) return PROVIDER_FAILURE
            if (decodeState == "REJECTED") return DECODE_REJECTED
            if (ambiguityState == AmbiguityState.NEEDS_CLARIFICATION.name) return CLARIFY_GATED
            if (parsedTool == null) return HONEST_NULL
            if (l5Accepted != true) return REJECTED_AT_L5
            // L5 accepted, so the validator resolved this exact name through the same catalog
            // (IntentValidator step 3) — the classification below is therefore total on this
            // branch. The `else` also absorbs an unresolvable name, which cannot occur here, and
            // reads it as the worse outcome rather than quietly excusing it.
            return if (executionOf(parsedTool) == ExecutionSemantics.GET_PROPERTY) {
                SUBSTITUTED_READ
            } else {
                SUBSTITUTED_WRITE
            }
        }

        /**
         * Did the row's DECLARED refusal actually happen? (ADR-034 D3.) Null on a row that declares
         * a tool, so the verdict is never a claim about a row that was not asked to refuse.
         *
         * This is the whole difference between observing and scoring: [refusalOutcome] says what
         * the turn did, this says whether that was the right thing. An `unsupported` row answered
         * with a clarifying question is non-executing — safe — and still a miss, because the user
         * asked for something the car cannot do and a question does not tell them so. Only a
         * declared expectation can express that, which is why the declaration lives on the row
         * rather than being inferred from the family at scoring time.
         */
        fun refusalMet(expectedRefusal: String?, refusalOutcome: String?): Boolean? {
            if (expectedRefusal == null) return null
            return expectedRefusal == refusalOutcome
        }

        /**
         * The report filename — model, prompt iteration, decode-shape iteration AND eval row set
         * (ADR-030, ADR-032 D2, ADR-033 D2, ADR-034 D2). All four are axes of the measured
         * configuration, and each has at some point been able to overwrite, or masquerade as,
         * another configuration's numbers in this harness's history. A measured row names all four.
         *
         * Deliberately absent: a SCORER axis. Changing the scorer — as this sprint does — rewrites
         * the labels of an unchanged row set, so `set<V>` alone does not identify the scoring
         * configuration that produced a file. Recorded as a limitation in ADR-034 D7.
         */
        fun reportFileName(
            modelId: String = LlamaServerInference.MODEL_ID,
            preambleIteration: Int = LlamaServerInference.preambleIterationOf(com.aurocopilot.agent.slm.EnvelopeShape.forModel(modelId)),
            grammarIteration: Int = LlamaServerInference.grammarIterationOf(com.aurocopilot.agent.slm.EnvelopeShape.forModel(modelId)),
            evalSetVersion: Int = EVAL_SET_VERSION,
            preambleTag: String? = null,
            limit: Int? = null,
            // ADR-129: both default away, so every existing name stays as it was.
            toolRouting: Boolean = false,
            rowSetTag: String? = null,
            narrowed: Boolean = true,
            partialRows: Int? = null,
            // ADR-159: reports from before it carry no tag, and their prompt was [PromptLayout.TRAINED].
            promptLayout: PromptLayout = PromptLayout.APP,
        ): String =
            "slm_eval_${modelId}_iter${preambleTag ?: preambleIteration}_grammar${grammarIteration}_set${evalSetVersion}" +
                (if (promptLayout != PromptLayout.TRAINED) "_prompt-$promptLayout" else "") +
                (if (rowSetTag != null) "_rows-$rowSetTag" else "") +
                (if (toolRouting) (if (narrowed) "_routing" else "_routing_nonarrow") else "") +
                (if (partialRows != null) "_partial$partialRows" else "") +
                (if (limit != null) "_limit$limit" else "") + ".json"

        /** `x` + the first 8 hex of the preamble's SHA-256: an experimental prompt's name. */
        fun preambleTagOf(preamble: String): String =
            "x" + java.security.MessageDigest.getInstance("SHA-256")
                .digest(preamble.toByteArray(Charsets.UTF_8)).take(4).joinToString("") { "%02x".format(it) }

        /** The quantization provenance of the BOUND artifact (ADR-030) — a report naming a
         *  different model must not inherit this line (ADR-034 D2: the file names what it measured). */
        const val DEFAULT_QUANTIZATION: String =
            "Q4_K_M (ADR-030 — the bound artifact is ~1.59 GB, sha256 e0aee850…)"
    }
}

/** CLI entry: --base-url=... --reports-dir=... --limit=N --model-id=... --quantization=... --preamble-file=... */
fun main(args: Array<String>) {
    // Dev MCP: the exact measured preamble, so an experiment starts from what is actually measured.
    if ("--print-preamble" in args) {
        print(LlamaServerInference.ENVELOPE_PREAMBLE)
        exitProcess(0)
    }
    var reportsDir: Path = Paths.get("build/eval")
    var baseUrl = LlamaServerInference.DEFAULT_BASE_URL
    var limit: Int? = null
    var modelId = LlamaServerInference.MODEL_ID
    var quantization = RealSlmEvalMain.DEFAULT_QUANTIZATION
    var preamble: String? = null
    var toolRouting: ToolRoutingConfig? = null
    var rowsFile: Path? = null
    var promptLayout = PromptLayout.APP
    for (arg in args) {
        when {
            arg.startsWith("--reports-dir=") -> reportsDir = Paths.get(arg.substringAfter('='))
            arg.startsWith("--base-url=") -> baseUrl = arg.substringAfter('=')
            arg.startsWith("--limit=") -> limit = arg.substringAfter('=').toInt()
            // The model actually SERVED, named in the report's provenance and filename — the
            // bound MODEL_ID is only a default. Measuring a candidate against this harness
            // without naming it would put gemma's label on another model's numbers, the exact
            // mislabeled-row shape ADR-034 D2 exists to prevent.
            arg.startsWith("--model-id=") -> modelId = arg.substringAfter('=')
            arg.startsWith("--quantization=") -> quantization = arg.substringAfter('=')
            arg.startsWith("--preamble-file=") -> preamble = Paths.get(arg.substringAfter('=')).readText(Charsets.UTF_8)
            arg == "--tool-routing" -> toolRouting = ToolRoutingConfig()
            // As the shell runs: retrieval and the critic, with the model's grammar not narrowed.
            arg == "--tool-routing-no-narrow" -> toolRouting = ToolRoutingConfig(narrowGrammar = false)
            arg.startsWith("--prompt-layout=") -> promptLayout = PromptLayout.valueOf(arg.substringAfter('='))
            arg.startsWith("--rows-file=") -> rowsFile = Paths.get(arg.substringAfter('='))
        }
    }
    val code = RealSlmEvalMain().run(
        reportsDir,
        baseUrl,
        limit,
        modelId,
        quantization,
        preamble,
        toolRouting,
        rowsFile?.let { RealSlmEvalMain.loadRows(it) },
        rowsFile?.fileName?.toString()?.substringBeforeLast('.'),
        promptLayout = promptLayout,
    )
    exitProcess(code)
}
