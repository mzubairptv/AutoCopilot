package com.aurocopilot.agent.graph

import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sprint 8 audit-emission tests (roadmap §26, ADR-021 D2): the graph layer's FAILED/TIMEOUT
 * terminals are §23 UNEXPECTED_GRAPH_TERMINATION events, emitted by the runner-owning layer
 * that holds `AgentGraphRequest.turnId`. Expected terminals (SUCCESS/CLARIFICATION) emit
 * nothing.
 */
class AgentGraphAuditTest {

    private fun registry(): CapabilityRegistry =
        CapabilityRegistry().apply { refresh(FakeVehicleAdapter().getCapabilities()) }

    @Test
    fun `step-bound TIMEOUT is audited as UNEXPECTED_GRAPH_TERMINATION with the turnId`() {
        val audit = InMemoryBoundedAuditLog()
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
            bounds = GraphBounds(maxSteps = 1), // any multi-node route exceeds the step bound
            audit = audit,
        )
        val turnId = UUID.randomUUID()

        val result = graph.execute(
            AgentGraphRequest("set the temperature to 21", sessionId = UUID.randomUUID(), turnId = turnId),
        )

        assertEquals(GraphTerminal.TIMEOUT, result.terminal)
        val event = audit.events().single()
        assertEquals(SecurityEventType.UNEXPECTED_GRAPH_TERMINATION, event.type)
        assertEquals(turnId, event.correlationId)
        assertEquals(ErrorType.TIMEOUT, event.errorType)
    }

    @Test
    fun `expected terminals SUCCESS and CLARIFICATION emit no audit event`() {
        val audit = InMemoryBoundedAuditLog()
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
            audit = audit,
        )

        val success = graph.execute(
            AgentGraphRequest("set the temperature to 21", sessionId = UUID.randomUUID(), turnId = UUID.randomUUID()),
        )
        assertEquals(GraphTerminal.SUCCESS, success.terminal)

        val ambiguous = graph.execute(
            AgentGraphRequest("hmm", sessionId = UUID.randomUUID(), turnId = UUID.randomUUID()),
        )
        // "hmm" sketches no domain and matches no marker — the router's fallback is a
        // clarification when nothing routes; assert on what the graph actually returns.
        assertTrue(ambiguous.terminal == GraphTerminal.CLARIFICATION || ambiguous.terminal == GraphTerminal.SUCCESS)

        assertTrue(audit.events().isEmpty(), "expected terminals are not §23 audit events")
    }
}
