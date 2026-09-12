package com.aurocopilot.agent.slm

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.ToolSchema
import com.aurocopilot.safety.SecurityAuditLog
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * The REAL on-device SLM provider shell (roadmap §22 "local SLM provider"; ADR-005: fully
 * local — the seam targets on-device inference ONLY; ADR-006: the engine behind the seam
 * is replaceable).
 *
 * Structure (what compiles today, without any native runtime):
 *
 * ```
 *   OnDeviceSlmProvider            (this class — real provider code path)
 *     -> SlmPromptRenderer         (deterministic ContextPack -> labeled prompt)
 *     -> OnDeviceLlmInference      (SWAP POINT: the native engine seam)
 *     -> SlmOutputDecoder          (raw text -> Intent, fail-closed)
 * ```
 *
 * [OnDeviceLlmInference] is the thin seam an actual engine binds to (MediaPipe LLM
 * Inference / ONNX Runtime / llama.cpp — Phase 0 §9's candidate runtimes; model selection
 * is a Phase 0.6 benchmark decision, never made without benchmarking, freeze rule 7).
 * The shell COMPILES with no engine bound: a null [modelHandle] — the "model not
 * present" state (not provisioned, not downloaded, load failed at DI time) — fails CLOSED
 * with a structured [SlmProviderException] (AI_ERROR). Nothing here falls back to a
 * remote endpoint, ever (ADR-005; freeze principle 9).
 *
 * WHAT NEEDS ON-DEVICE VERIFICATION (cannot be exercised on the Windows JVM):
 *  1. binding a concrete engine to [OnDeviceLlmInference] (MediaPipe `.task` / ONNX
 *     session / llama.cpp JNI) and its lifecycle (load on DI, memory pressure, reload);
 *  2. latency + memory envelope of a real model at the Part 25 targets — the benchmark
 *     scaffold (SlmLatencyBenchmarkScaffoldTest) measures THIS seam with a scripted
 *     engine; real numbers require the emulator/device run;
 *  3. grammar/JSON-schema-CONSTRAINED decoding for [generateStructured] (engine-side
 *     grammar support varies; the prompt carries the schema hint deterministically today);
 *  4. streaming semantics (incremental decode, cancellation / barge-in hooks) —
 *     [streamGenerate] deliberately fails closed until the engine seam is verified;
 *  5. model artifact presence/provisioning check (the null-handle condition) against the
 *     real packaging path.
 *
 * @param modelHandle the bound on-device engine, or null when no model is present
 *   (fail-closed state)
 * @param idGenerator injectable UUID source (deterministic tests)
 * @param clock injectable time source (deterministic tests)
 * @param promptRenderer deterministic prompt construction
 * @param audit Sprint 15 (ADR-028, additive default-null — same seam Sprint 8/ADR-021 D2
 *   gave [FakeSlmProvider]): forwarded to the [SlmOutputDecoder] so a REAL model's
 *   malformed output is audited as §23 MALFORMED_TOOL_OUTPUT exactly as a scripted
 *   malformed output is. Null = no-op; decode behavior is unchanged.
 */
class OnDeviceSlmProvider(
    private val modelHandle: OnDeviceLlmInference?,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
    private val promptRenderer: SlmPromptRenderer = SlmPromptRenderer(),
    private val audit: SecurityAuditLog? = null,
) : LocalModelProvider {

    private val decoder = SlmOutputDecoder(idGenerator, clock, audit)

    override fun generate(prompt: ContextPack): Intent = runInference(prompt, schemaHint = null)

    override fun generateStructured(prompt: ContextPack, schema: ToolSchema): Intent =
        runInference(prompt, schemaHint = schema)

    override fun streamGenerate(prompt: ContextPack): Flow<PartialToken> = flow {
        // Fail-closed: incremental streaming is an engine-capability question that needs
        // on-device verification (see class KDoc item 4); until then the shell never
        // pretends to stream. The throw surfaces to the collector as a structured
        // provider failure.
        SlmProviderException.raise(
            "OnDeviceSlmProvider.streamGenerate: streaming requires a verified on-device " +
                "engine seam — failing closed instead of simulating a stream",
            idGenerator,
            clock,
        )
    }

    private fun runInference(prompt: ContextPack, schemaHint: ToolSchema?): Intent {
        val handle = modelHandle
            ?: SlmProviderException.raise(
                "OnDeviceSlmProvider: no on-device model is present (modelHandle == null) — " +
                    "failing closed; there is no remote fallback (ADR-005)",
                idGenerator,
                clock,
            )
        val rawOutput = try {
            handle.run(promptRenderer.render(prompt, schemaHint))
        } catch (failure: Exception) {
            SlmProviderException.raise(
                "OnDeviceSlmProvider: on-device inference failed for turn ${prompt.turnId}: " +
                    "${failure::class.simpleName}: ${failure.message}",
                idGenerator,
                clock,
            )
        }
        return decoder.decode(rawOutput, prompt).intent
    }
}

/**
 * The native-engine seam: one call, raw prompt in, raw model text out. Implementations
 * wrap the actual runtime (MediaPipe LLM / ONNX / llama.cpp) — the ONLY point where
 * engine-specific code exists. Fail-closed: an implementation that cannot run throws;
 * [OnDeviceSlmProvider] maps any throw onto a structured [SlmProviderException].
 */
fun interface OnDeviceLlmInference {
    fun run(prompt: String): String
}
