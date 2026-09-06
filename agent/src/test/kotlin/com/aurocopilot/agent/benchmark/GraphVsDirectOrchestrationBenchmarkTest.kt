package com.aurocopilot.agent.benchmark

import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.PreferenceRecord
import com.aurocopilot.agent.context.PreferenceSource
import com.aurocopilot.agent.context.RetrievedChunk
import com.aurocopilot.agent.context.UserContext
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.graph.AgentGraphRequest
import com.aurocopilot.agent.graph.GraphTerminal
import com.aurocopilot.agent.graph.MultiSourceAgentGraph
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceProvenance
import com.aurocopilot.rag.RAGOrchestratorPort
import com.aurocopilot.rag.RagQuery
import com.aurocopilot.rag.RagResult
import com.aurocopilot.rag.RagRetrievalMode
import com.aurocopilot.rag.RagStatus
import com.aurocopilot.rag.RetrievedEvidence
import com.aurocopilot.rag.TrustLevel
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sprint 9 (roadmap §27; Phase 0.6 §11 LangGraph Benchmark / §24 matrix row "Agent
 * orchestration: direct vs LangGraph"). The Phase 0.6 question is deliberately not "is the
 * graph better" but "does graph orchestration provide meaningful benefit for THIS product".
 * On this codebase that means comparing the two orchestration styles that exist behind the
 * same ports:
 *
 * ```text
 * DIRECT   -> ContextAssembler.assemble(...)   (single-pass linear assembly, Phase 0.2 Part 10)
 * GRAPH    -> MultiSourceAgentGraph.execute()  (router -> per-source nodes, DeterministicGraphRunner)
 * ```
 *
 * What is measured: per-utterance correctness (both reach the right context coverage),
 * latency (mean/p95), and graph steps. What is REPORTED, not asserted: which style is
 * faster — this is a fixture baseline (real SLM orchestration costs are OPEN-EXPERIMENT,
 * Phase 0.6 §28); on fixtures the graph carries more machinery, and that overhead is
 * exactly what this harness makes visible for the real-model phase.
 *
 * Utterances: vehicle write (routes vehicle-only), knowledge query (routes MIXED — rag is
 * queried), and a generic vehicle request.
 */
class GraphVsDirectOrchestrationBenchmarkTest {

    private data class Sample(val nanos: Long)
    private data class RunStats(val label: String, val meanMicros: Long, val p50Micros: Long, val p95Micros: Long)

    private fun percentile(sorted: List<Long>, p: Double): Long =
        sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)]

    private fun stats(label: String, samples: List<Long>): RunStats {
        val sorted = samples.sorted()
        return RunStats(label, (samples.average() / 1_000.0).toLong(), percentile(sorted, 0.5) / 1_000, percentile(sorted, 0.95) / 1_000)
    }

    private class FakeRagPort(private val result: RagResult) : RAGOrchestratorPort {
        var queries = 0
        override fun retrieve(query: RagQuery): RagResult {
            queries++
            return result
        }
    }

    private fun evidence(): RagResult = RagResult(
        status = RagStatus.EVIDENCE,
        retrievalMode = RagRetrievalMode.HYBRID,
        evidence = listOf(
            RetrievedEvidence(
                chunkId = UUID.randomUUID(),
                documentId = UUID.randomUUID(),
                text = "ECO mode saves fuel by reducing compressor load.",
                score = 0.9f,
                trustLevel = TrustLevel.OEM_DOCS,
                category = "HVAC",
                vehicleScope = null,
                capabilityCaveat = null,
                suspectedPromptInjection = false,
            ),
        ),
        disclosures = emptyList(),
    )

    private inner class Wiring(
        val adapter: FakeVehicleAdapter = FakeVehicleAdapter(),
        val registry: CapabilityRegistry = CapabilityRegistry(),
        val manager: ConversationManager = ConversationManager(),
        val rag: FakeRagPort = FakeRagPort(evidence()),
    ) {
        init {
            registry.refresh(adapter.getCapabilities())
        }

        fun graph(): MultiSourceAgentGraph = MultiSourceAgentGraph(
            adapter = adapter,
            capabilityRegistry = registry,
            rag = rag,
            preferenceStore = InMemoryPreferenceMemoryStore().apply {
                put(
                    PreferenceEntry(
                        CURRENT_SCHEMA_VERSION, "preferred_hvac_temperature", Value.NumberValue(23.0),
                        1.0f, PreferenceProvenance.EXPLICIT_USER_STATEMENT, Instant.parse("2026-09-01T00:00:00Z"),
                    ),
                )
            },
        )

        fun directAssembler(): ContextAssembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            knowledgeSource = { utterance, _ ->
                KnowledgeContext(
                    listOf(RetrievedChunk(UUID.randomUUID(), "evidence about $utterance", "doc-eco", 0.9f)),
                )
            },
            preferenceSource = {
                UserContext(
                    mapOf(
                        "preferred_hvac_temperature" to PreferenceRecord(
                            "preferred_hvac_temperature", Value.NumberValue(23.0), 1.0f, PreferenceSource.EXPLICIT,
                        ),
                    ),
                )
            },
        )
    }

    private val utterances = listOf(
        "set the temperature to 21",
        "what does eco mode do",
        "turn on the fan please",
    )

    @Test
    fun `graph vs direct orchestration over the shared utterance set - correctness and latency`() {
        val wiring = Wiring()
        val graph = wiring.graph()
        val assembler = wiring.directAssembler()
        val n = 100

        val graphSamples = ArrayList<Long>()
        val directSamples = ArrayList<Long>()
        var graphCoverage = 0
        var directCoverage = 0

        repeat(n) { iteration ->
            utterances.forEach { utterance ->
                val turnId = UUID.randomUUID()

                val g0 = System.nanoTime()
                val result = graph.execute(AgentGraphRequest(utterance, sessionId = UUID.randomUUID(), turnId = turnId))
                graphSamples.add(System.nanoTime() - g0)
                assertEquals(GraphTerminal.SUCCESS, result.terminal, "graph must succeed on '$utterance' (wiring)")
                if (iteration == 0 && result.state.vehicleContext?.let { it.capabilities.isNotEmpty() || it.properties.isNotEmpty() } == true) graphCoverage++

                // Direct: open the turn, assemble.
                val session = wiring.manager.createSession()
                val turn = wiring.manager.startTurn(session.sessionId, utterance)
                val d0 = System.nanoTime()
                val pack = assembler.assemble(session.sessionId, turn.turnId, utterance)
                directSamples.add(System.nanoTime() - d0)
                assertNotNull(pack.conversationContext, "direct assembly must always carry conversation context (wiring)")
                if (iteration == 0 && pack.vehicleContext?.let { it.capabilities.isNotEmpty() || it.properties.isNotEmpty() } == true) directCoverage++
            }
        }

        // Correctness (wiring): the vehicle write utterance must carry relevant vehicle
        // context on BOTH orchestrations — the shared floor both styles guarantee.
        val vehicleUtterance = utterances[0]
        val graphResult = graph.execute(AgentGraphRequest(vehicleUtterance, sessionId = UUID.randomUUID(), turnId = UUID.randomUUID()))
        assertTrue(
            graphResult.state.vehicleContext?.capabilities?.isNotEmpty() == true,
            "graph: vehicle write utterance must fetch relevant-domain vehicle context",
        )
        val session = wiring.manager.createSession()
        val turn = wiring.manager.startTurn(session.sessionId, vehicleUtterance)
        val direct = assembler.assemble(session.sessionId, turn.turnId, vehicleUtterance)
        assertTrue(direct.vehicleContext?.properties?.isNotEmpty() == true, "direct: vehicle write utterance must fetch vehicle state")

        val graphStats = stats("graph-orchestrated", graphSamples)
        val directStats = stats("direct-orchestrated", directSamples)
        println("== Agent §11 graph vs direct (fixtures, n=${utterances.size * n}) ==")
        println("graph:  mean=${graphStats.meanMicros}us p50=${graphStats.p50Micros}us p95=${graphStats.p95Micros}us")
        println("direct: mean=${directStats.meanMicros}us p50=${directStats.p50Micros}us p95=${directStats.p95Micros}us")
        println("coverage over 3 utterances (iteration 0): graph=$graphCoverage direct=$directCoverage")

        // Determinism: graph terminal is stable across re-runs (Milestone G).
        val rerun = graph.execute(AgentGraphRequest(vehicleUtterance, sessionId = UUID.randomUUID(), turnId = UUID.randomUUID()))
        assertEquals(GraphTerminal.SUCCESS, rerun.terminal)
        assertTrue(graphStats.p95Micros > 0 && directStats.p95Micros > 0, "wiring: latencies must be measurable")
    }
}
