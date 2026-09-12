package com.aurocopilot.agent.graph

import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.defaultCapabilities
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import com.aurocopilot.memory.InMemoryConversationMemoryStore
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.rag.RAGOrchestratorPort
import com.aurocopilot.rag.RagQuery
import com.aurocopilot.rag.RagResult
import com.aurocopilot.rag.RagRetrievalMode
import com.aurocopilot.rag.RagStatus
import com.aurocopilot.rag.RetrievedEvidence
import com.aurocopilot.rag.TrustLevel
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fallback routing and failure propagation for [MultiSourceAgentGraph].
 */
class MultiSourceAgentGraphFallbackTest {

    private fun registry(): CapabilityRegistry = CapabilityRegistry().apply { refresh(defaultCapabilities()) }

    private class FakeRagPort(private val result: RagResult) : RAGOrchestratorPort {
        override fun retrieve(query: RagQuery): RagResult = result
    }

    private fun evidenceResult(vararg categories: String): RagResult = RagResult(
        status = RagStatus.EVIDENCE,
        evidence = categories.map { category ->
            RetrievedEvidence(
                chunkId = UUID.randomUUID(), documentId = UUID.randomUUID(),
                text = "evidence about $category", score = 0.8f,
                trustLevel = TrustLevel.OEM_DOCS, category = category, vehicleScope = null,
                capabilityCaveat = null, suspectedPromptInjection = false,
            )
        },
        retrievalMode = RagRetrievalMode.HYBRID,
        disclosures = emptyList(),
    )

    @Test
    fun ambiguousUtteranceRoutesToMemoryForConversationalContinuity() {
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
        )
        // "hello there" has no vehicle/knowledge/preference markers -> routes to MEMORY
        val result = graph.execute(AgentGraphRequest("hello there", UUID.randomUUID(), UUID.randomUUID()))
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        // No vehicle context because no vehicle domains were sketched
        assertTrue(result.state.vehicleContext == null || result.state.vehicleContext!!.capabilities.isEmpty())
    }

    @Test
    fun allPortsBoundMixedRoutePopulatesAllContexts() {
        val preferences = InMemoryPreferenceMemoryStore().apply {
            put(
                com.aurocopilot.memory.PreferenceEntry(
                    schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
                    key = "preferred_temp",
                    value = com.aurocopilot.domain.Value.NumberValue(23.0),
                    confidence = 1.0f,
                    provenance = com.aurocopilot.memory.PreferenceProvenance.EXPLICIT_USER_STATEMENT,
                    updatedAt = java.time.Instant.ofEpochMilli(1_700_000_000_000L),
                ),
            )
        }
        val conversation = InMemoryConversationMemoryStore().apply {
            append(
                com.aurocopilot.memory.ConversationRecord(
                    schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
                    turnId = UUID.randomUUID(), sessionId = UUID.randomUUID(),
                    speaker = com.aurocopilot.memory.ConversationSpeaker.USER,
                    text = "earlier turn", intentSummary = null, entities = emptyMap(),
                    language = "EN", timestamp = java.time.Instant.ofEpochMilli(1_700_000_000_000L),
                ),
            )
        }
        val rag = FakeRagPort(evidenceResult("HVAC"))

        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
            rag = rag,
            preferenceStore = preferences,
            conversationStore = conversation,
        )

        // A mixed utterance that touches vehicle and asks a knowledge-style question
        val result = graph.execute(
            AgentGraphRequest("what does eco mode do and set temperature to 22", UUID.randomUUID(), UUID.randomUUID()),
        )

        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertNotNull(result.state.vehicleContext)
        assertNotNull(result.state.knowledge)
        assertNotNull(result.state.preferenceContext)
        assertTrue(result.state.conversationNotes.isNotEmpty())
    }

    @Test
    fun vehicleNodeFailurePropagatesNotCaught() {
        val failingAdapter = object : VehicleAdapter by FakeVehicleAdapter() {
            override fun getVehicleState(): VehicleStateSnapshot {
                throw VehicleAdapterException(
                    VehicleError(
                        schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
                        errorId = UUID.randomUUID(),
                        type = com.aurocopilot.domain.ErrorType.CAPABILITY_ERROR,
                        internalDetail = "simulated failure",
                        userTemplateKey = "error.capability_error",
                        correlationId = null,
                        layer = com.aurocopilot.domain.ErrorLayer.L8,
                        timestamp = java.time.Instant.now(),
                    ),
                )
            }
        }

        val graph = MultiSourceAgentGraph(
            adapter = failingAdapter,
            capabilityRegistry = registry(),
        )

        // ADR-019 D2: a failing snapshot read propagates — the graph never fabricates context.
        assertFailsWith<VehicleAdapterException> {
            graph.execute(AgentGraphRequest("set temperature to 22", UUID.randomUUID(), UUID.randomUUID()))
        }
    }
}
