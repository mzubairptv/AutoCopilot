package com.aurocopilot.aaos

import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.ContextGraphTrace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ADR-102: the agent-graph explorer's pure half, and the Graphs destination's place in the rail. */
class AgentGraphExplorerTest {

    private fun trace(vararg nodes: String) = ContextGraphTrace(
        route = "LIVE_STATE", nodes = nodes.toList(), terminal = "SUCCESS", steps = nodes.size,
        vehicleSignals = 3, memoryNotes = 0, knowledgePassages = 0, disclosures = 0,
    )

    @Test
    fun `the path keeps execution order and lists every other node as skipped`() {
        val view = graphPathView(trace("query_router", "vehicle_context_fetch", "context_assemble"))
        assertEquals(listOf("query_router", "vehicle_context_fetch", "context_assemble"), view.visited)
        assertEquals(listOf("memory_lookup", "rag_retrieve", "rerank", "clarification"), view.skipped)
        assertEquals(AuroCopilotGraph.CONTEXT_GRAPH_NODES.toSet(), (view.visited + view.skipped).toSet())
    }

    @Test
    fun `one probe per route, each with its own label and tag`() {
        assertEquals(4, GraphProbe.entries.size)
        assertEquals(GraphProbe.entries.size, GraphProbe.entries.map { graphProbeLabel(it).id }.toSet().size)
        assertEquals(GraphProbe.entries.size, GraphProbe.entries.map(::agentGraphProbeTestTag).toSet().size)
        assertTrue(GraphProbe.entries.all { it.utterance.isNotBlank() })
    }

    @Test
    fun `the explorer states the graph's bounds - no tool calls by construction`() {
        assertEquals(0, AuroCopilotGraph.CONTEXT_GRAPH_MAX_TOOL_CALLS)
        assertTrue(AuroCopilotGraph.CONTEXT_GRAPH_MAX_STEPS > 0)
    }

    @Test
    fun `Graphs sits beside Live in the rail with its own label, glyph and tag`() {
        val order = ShellDestination.entries
        assertEquals(order.indexOf(ShellDestination.LIVE) + 1, order.indexOf(ShellDestination.GRAPHS))
        assertEquals(R.string.shell_nav_graphs, destinationLabel(ShellDestination.GRAPHS).id)
        assertEquals("nav-graphs", navItemTestTag(ShellDestination.GRAPHS))
        assertEquals(order.size, order.map(::destinationIcon).toSet().size, "every destination has its own glyph")
    }

    @Test
    fun `route and terminal names are localised, and an unknown one is stated as unknown`() {
        assertEquals(R.string.shell_agent_graph_route_none, graphRouteLabel(null).id)
        assertEquals(R.string.shell_agent_graph_route_mixed, graphRouteLabel("MIXED").id)
        val routes = listOf("LIVE_STATE", "MEMORY", "KNOWLEDGE", "MIXED").map { graphRouteLabel(it).id }
        assertEquals(4, routes.toSet().size)
        val terminals = listOf("SUCCESS", "CLARIFICATION", "DENIED", "UNSUPPORTED", "FAILED", "TIMEOUT").map { graphTerminalLabel(it).id }
        assertEquals(6, terminals.toSet().size)
        val odd = graphTerminalLabel("SOMETHING_NEW")
        assertEquals(R.string.shell_agent_graph_terminal_unknown, odd.id, "never coerced to a known terminal")
        assertEquals(listOf("SOMETHING_NEW"), odd.args)
    }

    @Test
    fun `suggestions are offered exactly where typing is - never while locked or in flight`() {
        val parked = com.aurocopilot.ui.drivingSurfaceLockFor(com.aurocopilot.domain.UxMode.PARKED)
        assertTrue(suggestionsOffered(parked, submitEnabled = true))
        assertTrue(!suggestionsOffered(parked, submitEnabled = false), "a turn in flight")
        listOf(com.aurocopilot.domain.UxMode.DRIVING, com.aurocopilot.domain.UxMode.UNKNOWN).forEach { mode ->
            assertTrue(!suggestionsOffered(com.aurocopilot.ui.drivingSurfaceLockFor(mode), submitEnabled = true), "$mode offered suggestions")
        }
    }

    @Test
    fun `five suggestions, each its own resource and tag`() {
        // ADR-114 (U2): a fifth chip, an Urdu question (was four).
        assertEquals(5, SUGGESTIONS.toSet().size)
        assertEquals(5, SUGGESTIONS.indices.map(::suggestionTestTag).toSet().size)
    }
}
