package com.aurocopilot.agent.benchmark

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.LocalModelProvider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.SlmOutputDecoder
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * SLM benchmark SCAFFOLD (roadmap §22's own instruction: "Benchmark before optimizing";
 * Phase 0.6 owns the full evaluation plan, Sprint 9 executes it).
 *
 * What this scaffold IS:
 *  - a running harness that drives the whole L3 chain (context assembly -> prompt render
 *    -> provider -> decode -> L5 validation) N times and reports mean/p50/p95 latencies
 *    per phase, so the moment a real model binds to the seam, numbers can be captured
 *    without building anything;
 *  - the scripted-engine run below is a WIRING check, not a performance result: it
 *    measures JVM method-call overhead against a deterministic fake, which establishes
 *    the harness baseline only.
 *
 * What this scaffold is NOT (deliberately — nothing is optimized):
 *  - no optimization was performed anywhere in Sprint 4;
 *  - no latency thresholds are asserted (a real model's numbers are an on-device
 *    measurement against the Part 25 targets, see OnDeviceSlmProvider's verification list);
 *  - no model comparison: model selection is a Phase 0.6 benchmark decision (freeze
 *    rule 7: never select a production model without benchmarking).
 *
 * To produce REAL numbers later: bind a native OnDeviceLlmInference (MediaPipe / ONNX /
 * llama.cpp) and run this same harness on the AAOS emulator/device.
 */
class SlmLatencyBenchmarkScaffoldTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    /** Percentile helper: p over the sorted sample (nearest-rank, scaffold-grade). */
    private fun percentile(sorted: List<Long>, p: Double): Long =
        sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)]

    private data class RunResult(val assembleNanos: Long, val generateNanos: Long, val validateNanos: Long)

    /** One full L3 turn through the real wiring, timed per phase. */
    private fun runTurn(provider: LocalModelProvider, parser: StructuredGenerationParser): RunResult {
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val adapter = FakeVehicleAdapter()
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )

        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "set the temperature to 22")

        val t0 = System.nanoTime()
        val pack = assembler.assemble(session.sessionId, turn.turnId, "set the temperature to 22")
        val t1 = System.nanoTime()
        val intent = provider.generate(pack)
        val t2 = System.nanoTime()
        val result = parser.validate(intent)
        val t3 = System.nanoTime()

        assertEquals(
            com.aurocopilot.domain.IntentState.VALID,
            (result as IntentValidationResult.Accepted).intent.state,
        )
        return RunResult(assembleNanos = t1 - t0, generateNanos = t2 - t1, validateNanos = t3 - t2)
    }

    @Test
    fun `scaffold runs the full L3 chain N times and reports latency percentiles`() {
        val iterations = 200
        val provider = FakeSlmProvider(
            script = FakeSlmProvider.defaultScript(),
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )
        val parser = StructuredGenerationParser(
            toolRegistry = ToolRegistry(),
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )

        val assembleTimes = mutableListOf<Long>()
        val generateTimes = mutableListOf<Long>()
        val validateTimes = mutableListOf<Long>()
        repeat(iterations) {
            val run = runTurn(provider, parser)
            assembleTimes += run.assembleNanos
            generateTimes += run.generateNanos
            validateTimes += run.validateNanos
        }

        val report = buildString {
            appendLine("=== SLM latency benchmark scaffold (scripted engine, JVM) ===")
            appendLine("iterations: $iterations — WIRING BASELINE ONLY, not a performance result")
            listOf(
                "context assembly" to assembleTimes,
                "provider.generate" to generateTimes,
                "L5 validation" to validateTimes,
            ).forEach { (label, samples) ->
                val sorted = samples.sorted()
                val mean = sorted.average() / 1_000.0
                appendLine(
                    "%-20s mean=%8.2f us  p50=%6d us  p95=%6d us".format(
                        label,
                        mean,
                        percentile(sorted, 0.50) / 1_000,
                        percentile(sorted, 0.95) / 1_000,
                    ),
                )
            }
        }
        println(report)

        // Sanity only — the harness must have produced complete, valid runs.
        assertEquals(iterations, assembleTimes.size)
        assertEquals(iterations, generateTimes.size)
        assertTrue(generateTimes.all { it >= 0 })
    }

    @Test
    fun `the same harness accepts the real on-device shell with a scripted engine (seam check)`() {
        // Proves the REAL provider shell (not the fake) plugs into the identical harness —
        // the point of the seam. Replace the lambda with a native engine binding to get
        // real on-device numbers.
        val shell = OnDeviceSlmProvider(
            modelHandle = OnDeviceLlmInference { _ ->
                FakeSlmProvider.defaultScript().getValue("set the temperature to 22")
            },
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )
        // SlmOutputDecoder construction parity check (the shell owns one internally; this
        // asserts the decoder type is constructible standalone for the parser path).
        SlmOutputDecoder(idGenerator = { ids.next() }, clock = { clock.tick() })
        val parser = StructuredGenerationParser(
            toolRegistry = ToolRegistry(),
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )

        val run = runTurn(shell, parser)
        assertTrue(run.generateNanos >= 0)
        assertTrue(run.validateNanos >= 0)
    }
}
