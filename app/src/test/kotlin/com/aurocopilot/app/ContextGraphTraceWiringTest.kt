package com.aurocopilot.app

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Redesign rung (ADR-102): the System surface's agent-graph explorer, tested where it is wired — the
 * composition root's [AuroCopilotGraph.traceContextGraph] runs the real multi-source context graph
 * over the real (mock-rung) adapter, registry, memory stores and shipped corpus, and reports the path.
 */
class ContextGraphTraceWiringTest {

    private val graph = AuroCopilotGraph(modelScript = emptyMap(), clock = { Instant.parse("2026-10-26T09:00:00Z") })

    @Test
    fun `a vehicle question routes to live state and reads the vehicle`() {
        val trace = graph.traceContextGraph("set the temperature to 21")
        assertEquals("LIVE_STATE", trace.route)
        assertEquals(listOf("query_router", "vehicle_context_fetch", "context_assemble"), trace.nodes)
        assertEquals("SUCCESS", trace.terminal)
        assertEquals(trace.nodes.size, trace.steps)
        assertTrue(trace.vehicleSignals > 0, "the HVAC domain's live properties are packed")
        assertEquals(0, trace.knowledgePassages)
    }

    @Test
    fun `a knowledge question goes through retrieval`() {
        val trace = graph.traceContextGraph("what does the tire pressure warning mean")
        assertTrue(trace.route == "KNOWLEDGE" || trace.route == "MIXED", "route ${trace.route}")
        assertTrue("rag_retrieve" in trace.nodes, "nodes ${trace.nodes}")
        assertEquals("context_assemble", trace.nodes.last())
    }

    @Test
    fun `every executed node is one the explorer can draw`() {
        listOf("set the temperature to 21", "what does the tire pressure warning mean", "hello there", "i prefer it cool, what does climate do")
            .map(graph::traceContextGraph)
            .forEach { trace ->
                assertTrue(AuroCopilotGraph.CONTEXT_GRAPH_NODES.containsAll(trace.nodes), "unknown node in ${trace.nodes}")
                assertEquals("query_router", trace.nodes.first())
            }
    }
}
