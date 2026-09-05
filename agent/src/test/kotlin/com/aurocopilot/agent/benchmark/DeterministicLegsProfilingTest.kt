package com.aurocopilot.agent.benchmark

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.graph.AgentGraphRequest
import com.aurocopilot.agent.graph.GraphTerminal
import com.aurocopilot.agent.graph.MultiSourceAgentGraph
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.Language
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sprint 8 deterministic-leg latency scaffold (roadmap §26 "performance profiling"; ADR-021
 * D5): the assembled L3 turn leg (normalize -> turn -> context assembly -> model -> decode ->
 * respond) and the multi-source graph run, measured on the deterministic fixtures so the
 * moment a real model binds, numbers can be captured without building anything (the sibling
 * of the Sprint 4 SLM benchmark scaffold).
 *
 * What this scaffold is NOT: no latency thresholds are asserted (the §20 budgets stay
 * TARGET — NOT MEASURED until the Phase 0.6 on-device evaluation, roadmap §27/Sprint 9);
 * nothing is optimized; no model comparison happens here.
 */
class DeterministicLegsProfilingTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun percentile(sorted: List<Long>, p: Double): Long =
        sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)]

    private fun graph(): MultiSourceAgentGraph = MultiSourceAgentGraph(
        adapter = FakeVehicleAdapter(),
        capabilityRegistry = CapabilityRegistry().apply { refresh(FakeVehicleAdapter().getCapabilities()) },
    )

    private fun processor(): VoiceTurnProcessor {
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val adapter = FakeVehicleAdapter()
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )
        val model = FakeSlmProvider(
            script = FakeSlmProvider.defaultScript(),
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )
        return VoiceTurnProcessor(
            conversationManager = manager,
            assembler = assembler,
            model = model,
            responder = TurnResponder(),
            normalizer = TextNormalizer(),
        )
    }

    @Test
    fun `graph run leg reports latencies across N runs - wiring check only`() {
        val g = graph()
        val n = 200
        val samples = ArrayList<Long>(n)
        repeat(n) {
            val t0 = System.nanoTime()
            val result = g.execute(
                AgentGraphRequest("set the temperature to 21", sessionId = UUID.randomUUID(), turnId = UUID.randomUUID()),
            )
            samples.add(System.nanoTime() - t0)
            assertEquals(GraphTerminal.SUCCESS, result.terminal, "wiring check: the profiled route must succeed")
        }
        report("agent graph run (pure-JVM fixtures)", samples, n)
    }

    @Test
    fun `assembled voice turn leg reports latencies across N runs - wiring check only`() {
        val p = processor()
        val sessionId = p.newSession()
        val n = 200
        val samples = ArrayList<Long>(n)
        repeat(n) {
            val t0 = System.nanoTime()
            val outcome = p.process(sessionId, "set the temperature to 22", 0.98f, Language.EN)
            samples.add(System.nanoTime() - t0)
            assertNotNull(outcome.turnId, "wiring check: every profiled turn must open and complete")
        }
        report("assembled turn leg (pure-JVM fixtures)", samples, n)
    }

    private fun report(label: String, samples: List<Long>, n: Int) {
        val sorted = samples.sorted()
        val meanMicros = samples.average() / 1_000.0
        println(
            "$label (n=$n): mean=${meanMicros.toLong()}us p50=${percentile(sorted, 0.5) / 1_000}us " +
                "p95=${percentile(sorted, 0.95) / 1_000}us",
        )
        assertTrue(percentile(sorted, 0.95) > 0, "wiring check: p95 latency must be measurable")
    }
}
