package com.aurocopilot.agent.graph

import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.defaultCapabilities
import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.RetrievedChunk
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.memory.AgenticCheckpoint
import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.InMemoryAgenticMemoryStore
import com.aurocopilot.memory.InMemoryConversationMemoryStore
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.memory.InMemoryVehicleMemoryStore
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceProvenance
import com.aurocopilot.memory.VehicleMemoryEntry
import com.aurocopilot.memory.VehicleMemoryRecord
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
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 5 graph tests (roadmap §23, Phase 0.4 §10/§17/§22–§24). INDEPENDENCE: every
 * test here builds its own graph with INJECTED fakes only — no real RAG corpus, no
 * requirement on any other subsystem's store (a graph is constructible with every
 * optional port null). Part 26 Agent-Tests rung: deterministic, no device.
 */
class DeterministicGraphRunnerTest {

    private val runner = DeterministicGraphRunner()

    private fun endNode(terminal: GraphTerminal): GraphNode =
        GraphNode { state -> GraphTransition(state, GraphNext.End(terminal)) }

    @Test
    fun `run ends with the node's terminal state and counts steps`() {
        val graph = AgentGraph.Builder(GraphNodeName.CONTEXT_ASSEMBLE)
            .node(GraphNodeName.CONTEXT_ASSEMBLE, endNode(GraphTerminal.SUCCESS)).build()
        val result = runner.run(graph, GraphState("hello"))
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertEquals(1, result.stepsTaken)
        assertEquals("hello", result.finalState.utterance)
    }

    @Test
    fun `multi-node path executes in routing order`() {
        val visited = ArrayList<GraphNodeName>()
        val graph = AgentGraph.Builder(GraphNodeName.QUERY_ROUTER)
            .node(GraphNodeName.QUERY_ROUTER) { state ->
                visited.add(GraphNodeName.QUERY_ROUTER)
                GraphTransition(state, GraphNext.To(GraphNodeName.VEHICLE_CONTEXT_FETCH))
            }
            .node(GraphNodeName.VEHICLE_CONTEXT_FETCH) { state ->
                visited.add(GraphNodeName.VEHICLE_CONTEXT_FETCH)
                GraphTransition(state, GraphNext.To(GraphNodeName.CONTEXT_ASSEMBLE))
            }
            .node(GraphNodeName.CONTEXT_ASSEMBLE, endNode(GraphTerminal.SUCCESS)).build()
        val result = runner.run(graph, GraphState("set temperature"))
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertEquals(listOf(GraphNodeName.QUERY_ROUTER, GraphNodeName.VEHICLE_CONTEXT_FETCH), visited)
        assertEquals(3, result.stepsTaken)
        // ADR-102: the run reports its own execution path, terminal node included.
        assertEquals(
            listOf(GraphNodeName.QUERY_ROUTER, GraphNodeName.VEHICLE_CONTEXT_FETCH, GraphNodeName.CONTEXT_ASSEMBLE),
            result.trace,
        )
    }

    @Test
    fun `exceeding max_steps terminates with TIMEOUT - a run can never loop forever (section 23)`() {
        // Alternating cycle A -> B -> A -> ... (no CONSECUTIVE repeat, so the retry guard
        // does not fire): only the step bound can stop it.
        val graph = AgentGraph.Builder(GraphNodeName.QUERY_ROUTER)
            .node(GraphNodeName.QUERY_ROUTER) { s -> GraphTransition(s, GraphNext.To(GraphNodeName.MEMORY_LOOKUP)) }
            .node(GraphNodeName.MEMORY_LOOKUP) { s -> GraphTransition(s, GraphNext.To(GraphNodeName.QUERY_ROUTER)) }
            .bounds(GraphBounds(maxSteps = 3)).build()
        val result = DeterministicGraphRunner(GraphBounds(maxSteps = 3)).run(graph, GraphState("loop"))
        assertEquals(GraphTerminal.TIMEOUT, result.terminal)
        assertEquals(3, result.stepsTaken)
        assertEquals(
            listOf(GraphNodeName.QUERY_ROUTER, GraphNodeName.MEMORY_LOOKUP, GraphNodeName.QUERY_ROUTER),
            result.trace,
            "a timed-out run still reports the path it executed",
        )
    }

    @Test
    fun `a self-cycle beyond max_retry_count fails closed with a cycle disclosure (section 23)`() {
        val graph = AgentGraph.Builder(GraphNodeName.QUERY_ROUTER)
            .node(GraphNodeName.QUERY_ROUTER) { s -> GraphTransition(s, GraphNext.To(GraphNodeName.QUERY_ROUTER)) }
            .build()
        val result = runner.run(graph, GraphState("loop"))
        assertEquals(GraphTerminal.FAILED, result.terminal)
        assertTrue(
            result.finalState.disclosures.any { "cycle detected" in it && "max_retry_count" in it },
            "expected a cycle disclosure, got: ${result.finalState.disclosures}",
        )
    }

    @Test
    fun `context expansion beyond max_context_expansion fails closed (section 23)`() {
        val graph = AgentGraph.Builder(GraphNodeName.RAG_RETRIEVE)
            .node(GraphNodeName.RAG_RETRIEVE) { s ->
                GraphTransition(s.copy(contextExpansions = s.contextExpansions + 3), GraphNext.End(GraphTerminal.SUCCESS))
            }
            .build()
        val result = runner.run(graph, GraphState("expand"))
        assertEquals(GraphTerminal.FAILED, result.terminal)
        assertTrue(result.finalState.disclosures.any { "max_context_expansion" in it })
    }

    @Test
    fun `transition to an unregistered node fails closed - no silent drop`() {
        val graph = AgentGraph.Builder(GraphNodeName.QUERY_ROUTER)
            .node(GraphNodeName.QUERY_ROUTER) { s -> GraphTransition(s, GraphNext.To(GraphNodeName.RAG_RETRIEVE)) }
            .build()
        val result = runner.run(graph, GraphState("x"))
        assertEquals(GraphTerminal.FAILED, result.terminal)
        assertTrue(
            result.finalState.disclosures.any { "graph integrity" in it && "missing" in it && "RAG_RETRIEVE" in it },
        )
    }

    @Test
    fun `every section 23 terminal is reachable through GraphNext End`() {
        // All six §23 terminals exist and are usable end states.
        for (terminal in GraphTerminal.entries) {
            val graph = AgentGraph.Builder(GraphNodeName.CLARIFICATION)
                .node(GraphNodeName.CLARIFICATION, endNode(terminal)).build()
            assertEquals(terminal, runner.run(graph, GraphState("t")).terminal)
        }
    }
}

class GraphContractTest {

    @Test
    fun `graph node vocabulary is the closed section 22 set - unknown rejected never coerced`() {
        assertFailsWith<IllegalArgumentException> { GraphNodeName.fromWire("self_destruct") }
        assertEquals(GraphNodeName.RAG_RETRIEVE, GraphNodeName.fromWire("rag_retrieve"))
        // Exactly the §22 node list, no extras.
        assertEquals(
            setOf(
                "query_router", "context_planner", "vehicle_context_fetch", "memory_lookup",
                "rag_retrieve", "rerank", "context_assemble", "answer_generate", "clarification",
            ),
            GraphNodeName.entries.map { it.wire }.toSet(),
        )
    }

    @Test
    fun `graph terminals are the closed section 23 set - unknown rejected never coerced`() {
        assertFailsWith<IllegalArgumentException> { GraphTerminal.fromWire("STILL_RUNNING") }
        assertEquals(GraphTerminal.DENIED, GraphTerminal.fromWire("DENIED"))
        assertEquals(
            setOf("SUCCESS", "CLARIFICATION", "DENIED", "UNSUPPORTED", "FAILED", "TIMEOUT"),
            GraphTerminal.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `graph state rejects blank utterances and negative expansion counters`() {
        assertFailsWith<IllegalArgumentException> { GraphState(utterance = "  ") }
        assertFailsWith<IllegalArgumentException> { GraphState(utterance = "x", contextExpansions = -1) }
    }

    @Test
    fun `graph bounds reject non-positive step caps`() {
        assertFailsWith<IllegalArgumentException> { GraphBounds(maxSteps = 0) }
        assertFailsWith<IllegalArgumentException> { GraphBounds(maxContextExpansion = -1) }
        assertFailsWith<IllegalArgumentException> { GraphBounds(maxRetryCount = -1) }
    }

    @Test
    fun `builder rejects duplicate nodes and a start without a node`() {
        assertFailsWith<IllegalArgumentException> {
            AgentGraph.Builder(GraphNodeName.QUERY_ROUTER)
                .node(GraphNodeName.QUERY_ROUTER) { s -> GraphTransition(s, GraphNext.End(GraphTerminal.SUCCESS)) }
                .node(GraphNodeName.QUERY_ROUTER) { s -> GraphTransition(s, GraphNext.End(GraphTerminal.SUCCESS)) }
                .build()
        }
        assertFailsWith<IllegalArgumentException> {
            AgentGraph.Builder(GraphNodeName.RAG_RETRIEVE).build()
        }
    }

    @Test
    fun `graph state structurally cannot carry executable objects (section 22 nodes must not own)`() {
        // GraphState has no ToolCall / VehicleCommand / PolicyDecision field: the only
        // members are context + disclosures + counters. Asserted via the declared
        // properties so a future field addition that breaks §22 fails this test.
        val allowed = setOf(
            "utterance", "route", "vehicleContext", "preferenceContext", "vehicleMemoryNotes",
            "conversationNotes", "knowledge", "disclosures", "contextExpansions",
        )
        assertEquals(allowed, GraphState::class.java.declaredFields.map { it.name }.filter { it != "serialVersionUID" && !it.startsWith("$") }.toSet())
    }
}

class ContextAuthorityTest {

    private fun capability(id: String, category: String, supported: Boolean) =
        com.aurocopilot.domain.VehicleCapability(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = id,
            category = category,
            readable = true,
            writable = true,
            supported = supported,
            protectionLevel = com.aurocopilot.domain.ProtectionLevel.NORMAL,
            safetyLevel = com.aurocopilot.domain.SafetyLevel.NON_CRITICAL,
            grantableToThisApp = true,
            dataType = com.aurocopilot.domain.CapabilityDataType.BOOLEAN,
            unit = null,
            source = com.aurocopilot.domain.CapabilitySource.SYSTEM,
        )

    private val registryCaps = listOf(
        capability("HVAC_TEMPERATURE_CONTROL", "HVAC", supported = true),
        capability("SEAT_VENTILATION_CONTROL", "SEAT_VENTILATION", supported = false),
    )

    private fun vehicleEntry(record: VehicleMemoryRecord) = VehicleMemoryEntry(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        vehicleId = "VIN-X",
        record = record,
        cachedAt = Instant.ofEpochMilli(1_700_000_000_000L),
    )

    @Test
    fun `vehicle memory contradicted by the current registry is dropped - discovery wins (section 14)`() {
        val reconciled = ContextAuthority.reconcileVehicleMemory(
            listOf(vehicleEntry(VehicleMemoryRecord.CapabilityFact("HVAC_TEMPERATURE_CONTROL", present = false))),
            registryCaps,
        )
        assertTrue(reconciled.survivors.isEmpty())
        assertTrue(reconciled.disclosures.any { "contradicted" in it && "discovery wins" in it })
    }

    @Test
    fun `consistent and registry-unknown vehicle memory survives as contextual`() {
        val reconciled = ContextAuthority.reconcileVehicleMemory(
            listOf(
                vehicleEntry(VehicleMemoryRecord.CapabilityFact("HVAC_TEMPERATURE_CONTROL", present = true)),
                vehicleEntry(VehicleMemoryRecord.CapabilityFact("panoramic_roof", present = false)),
            ),
            registryCaps,
        )
        assertEquals(2, reconciled.survivors.size)
        assertTrue(reconciled.disclosures.isEmpty())
    }

    @Test
    fun `explicit preference outranks inferred for the same key (section 17)`() {
        val now = Instant.ofEpochMilli(1_700_000_000_000L)
        fun entry(key: String, provenance: PreferenceProvenance, confidence: Float) = PreferenceEntry(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            key = key,
            value = Value.NumberValue(21.0),
            confidence = confidence,
            provenance = provenance,
            updatedAt = now,
        )
        val reconciled = ContextAuthority.reconcilePreferences(
            mapOf(
                "stored_under_a" to entry("preferred_temp", PreferenceProvenance.INFERRED_USAGE, 0.9f),
                "stored_under_b" to entry("preferred_temp", PreferenceProvenance.EXPLICIT_USER_STATEMENT, 0.4f),
            ),
        )
        assertEquals(1, reconciled.survivors.size)
        assertEquals(PreferenceProvenance.EXPLICIT_USER_STATEMENT, reconciled.survivors.values.single().provenance)
        assertTrue(reconciled.disclosures.any { "explicit user statement outranks" in it })
    }

    @Test
    fun `inferred-only preferences keep the highest-confidence entry`() {
        val now = Instant.ofEpochMilli(1_700_000_000_000L)
        fun entry(key: String, confidence: Float, value: Double) = PreferenceEntry(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            key = key,
            value = Value.NumberValue(value),
            confidence = confidence,
            provenance = PreferenceProvenance.INFERRED_USAGE,
            updatedAt = now,
        )
        val reconciled = ContextAuthority.reconcilePreferences(
            mapOf("a" to entry("preferred_temp", 0.3f, 19.0), "b" to entry("preferred_temp", 0.8f, 23.0)),
        )
        assertEquals(23.0, (reconciled.survivors.values.single().value as Value.NumberValue).v)
    }

    private fun evidence(
        text: String,
        category: String?,
        vehicleScope: String? = null,
        capabilityCaveat: String? = null,
    ) = RetrievedEvidence(
        chunkId = UUID.randomUUID(),
        documentId = UUID.randomUUID(),
        text = text,
        score = 0.8f,
        trustLevel = TrustLevel.OEM_DOCS,
        category = category,
        vehicleScope = vehicleScope,
        capabilityCaveat = capabilityCaveat,
        suspectedPromptInjection = false,
    )

    @Test
    fun `vehicle-specific knowledge claim for an absent feature is dropped - registry over RAG (section 17)`() {
        val reconciled = ContextAuthority.reconcileKnowledge(
            listOf(evidence("Seat ventilation has three levels.", category = "SEAT_VENTILATION", vehicleScope = "VIN-X")),
            registryCaps,
            authoritativeKeys = emptySet(),
        )
        assertTrue(reconciled.chunks.isEmpty())
        assertTrue(reconciled.disclosures.any { "absent feature" in it && "registry > RAG" in it })
    }

    @Test
    fun `caveated generic evidence for an absent feature survives with the caveat riding the text`() {
        val caveat = "This vehicle does not have 'SEAT_VENTILATION'; the following is a generic explanation."
        val reconciled = ContextAuthority.reconcileKnowledge(
            listOf(evidence("Seat ventilation cools the occupant.", category = "SEAT_VENTILATION", capabilityCaveat = caveat)),
            registryCaps,
            authoritativeKeys = emptySet(),
        )
        assertEquals(1, reconciled.chunks.size)
        assertTrue(reconciled.chunks.single().text.startsWith(caveat))
    }

    @Test
    fun `knowledge claim on a key governed by a higher authority is demoted (section 17)`() {
        val reconciled = ContextAuthority.reconcileKnowledge(
            listOf(evidence("HVAC docs say X.", category = "HVAC")),
            registryCaps,
            authoritativeKeys = setOf("HVAC"),
        )
        assertTrue(reconciled.chunks.isEmpty())
        assertTrue(reconciled.disclosures.any { "demoted" in it })
    }

    @Test
    fun `supported-feature knowledge maps onto the spec section 9 wire chunk`() {
        val chunkId = UUID.randomUUID()
        val docId = UUID.randomUUID()
        val reconciled = ContextAuthority.reconcileKnowledge(
            listOf(
                RetrievedEvidence(
                    chunkId = chunkId, documentId = docId, text = "ECO mode reduces load.", score = 0.9f,
                    trustLevel = TrustLevel.OEM_DOCS, category = "HVAC", vehicleScope = null,
                    capabilityCaveat = null, suspectedPromptInjection = false,
                ),
            ),
            registryCaps,
            authoritativeKeys = emptySet(),
        )
        val chunk = reconciled.chunks.single()
        assertEquals(chunkId, chunk.chunkId)
        assertEquals(docId.toString(), chunk.sourceDocId)
        assertEquals(0.9f, chunk.score)
    }
}

class MultiSourceAgentGraphTest {

    private val now = Instant.ofEpochMilli(1_700_000_000_000L)

    private fun registry(): CapabilityRegistry = CapabilityRegistry().apply { refresh(defaultCapabilities()) }

    /** Fake RAG port: returns a canned result and RECORDS the query (injected fake, Part 26). */
    private class FakeRagPort(private val result: RagResult) : RAGOrchestratorPort {
        val queries = ArrayList<RagQuery>()
        override fun retrieve(query: RagQuery): RagResult {
            queries.add(query)
            return result
        }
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
    fun `vehicle question routes to the vehicle node and packs only relevant-domain context`() {
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
        )
        val result = graph.execute(AgentGraphRequest("set the temperature to 21", UUID.randomUUID(), UUID.randomUUID()))
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        val vehicle = result.state.vehicleContext
        assertNotNull(vehicle)
        assertTrue(vehicle.capabilities.all { it.category == "HVAC" }, "relevant-domain only, never the full registry")
        assertTrue(vehicle.properties.keys.all { it.startsWith("HVAC_") })
        assertNull(result.state.knowledge)
        assertEquals(
            listOf(GraphNodeName.QUERY_ROUTER, GraphNodeName.VEHICLE_CONTEXT_FETCH, GraphNodeName.CONTEXT_ASSEMBLE),
            result.trace,
        )
    }

    @Test
    fun `knowledge question retrieves evidence - query carries the verbatim utterance`() {
        val rag = FakeRagPort(evidenceResult("HVAC"))
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
            rag = rag,
        )
        val result = graph.execute(AgentGraphRequest("what does eco mode do", UUID.randomUUID(), UUID.randomUUID()))
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertEquals(1, rag.queries.size)
        assertEquals("what does eco mode do", rag.queries.single().text)
        assertNotNull(result.state.knowledge)
        assertEquals(1, result.state.knowledge!!.chunks.size)
        // Router reality (documented; routing quality is the OPEN rule-router experiment,
        // Phase 0.4 §27): the fail-open sketch returns the general VEHICLE domain, so a
        // knowledge question with no other vehicle-domain keyword routes MIXED — the
        // vehicle node runs but packs an EMPTY relevant-domain section (the §9
        // "relevant-domain only" rule: the fallback domain selects nothing).
        assertTrue(result.state.vehicleContext!!.capabilities.isEmpty())
        assertTrue(result.state.vehicleContext!!.properties.isEmpty())
    }

    @Test
    fun `knowledge route with no rag bound degrades explicitly - never silence-as-truth (section 21)`() {
        val graph = MultiSourceAgentGraph(adapter = FakeVehicleAdapter(), capabilityRegistry = registry(), rag = null)
        val result = graph.execute(AgentGraphRequest("what does eco mode do", UUID.randomUUID(), UUID.randomUUID()))
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertNull(result.state.knowledge)
        assertTrue(result.state.disclosures.any { "no RAG orchestrator is bound" in it })
    }

    @Test
    fun `mixed question fetches vehicle state AND memory AND knowledge`() {
        val rag = FakeRagPort(evidenceResult("HVAC"))
        val preferences = InMemoryPreferenceMemoryStore().apply {
            put(
                PreferenceEntry(
                    schemaVersion = CURRENT_SCHEMA_VERSION, key = "preferred_hvac_temperature",
                    value = Value.NumberValue(23.0), confidence = 1.0f,
                    provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT, updatedAt = now,
                ),
            )
        }
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
            rag = rag,
            preferenceStore = preferences,
        )
        val result = graph.execute(
            AgentGraphRequest("what does the temperature control do, i prefer it cool", UUID.randomUUID(), UUID.randomUUID()),
        )
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertNotNull(result.state.vehicleContext)
        assertNotNull(result.state.knowledge)
        assertNotNull(result.state.preferenceContext)
        assertEquals(
            "preferred_hvac_temperature",
            result.state.preferenceContext!!.preferences.keys.single(),
        )
        // ADR-102: the MIXED route visits every context source before assembling.
        val trace = result.trace
        assertEquals(GraphNodeName.QUERY_ROUTER, trace.first())
        assertTrue(
            trace.containsAll(listOf(GraphNodeName.VEHICLE_CONTEXT_FETCH, GraphNodeName.MEMORY_LOOKUP, GraphNodeName.RAG_RETRIEVE)),
            "trace: $trace",
        )
        assertEquals(result.stepsTaken, trace.size)
    }

    @Test
    fun `memory route reconciles preferences and vehicle memory through the section 17 authority`() {
        val preferences = InMemoryPreferenceMemoryStore().apply {
            put(
                PreferenceEntry(
                    schemaVersion = CURRENT_SCHEMA_VERSION, key = "preferred_audio_volume",
                    value = Value.NumberValue(40.0), confidence = 1.0f,
                    provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT, updatedAt = now,
                ),
            )
        }
        // Contradicted cache fact: registry says HVAC temperature IS supported.
        val vehicleMemory = InMemoryVehicleMemoryStore().apply {
            put(
                VehicleMemoryEntry(
                    schemaVersion = CURRENT_SCHEMA_VERSION, vehicleId = MultiSourceAgentGraph.DEFAULT_VEHICLE_SCOPE,
                    record = VehicleMemoryRecord.CapabilityFact("HVAC_TEMPERATURE_CONTROL", present = false),
                    cachedAt = now,
                ),
            )
        }
        val conversation = InMemoryConversationMemoryStore().apply {
            append(
                ConversationRecord(
                    schemaVersion = CURRENT_SCHEMA_VERSION, turnId = UUID.randomUUID(), sessionId = UUID.randomUUID(),
                    speaker = ConversationSpeaker.USER, text = "earlier question", intentSummary = null,
                    entities = emptyMap(), language = "EN", timestamp = now,
                ),
            )
        }
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
            preferenceStore = preferences,
            vehicleMemoryStore = vehicleMemory,
            conversationStore = conversation,
        )
        val result = graph.execute(
            AgentGraphRequest("i prefer lower volume usually", UUID.randomUUID(), UUID.randomUUID()),
        )
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertEquals("preferred_audio_volume", result.state.preferenceContext!!.preferences.keys.single())
        // The contradicted fact was dropped by authority reconciliation:
        assertTrue(result.state.vehicleMemoryNotes.isEmpty())
        assertTrue(result.state.disclosures.any { "contradicted" in it })
        assertEquals(1, result.state.conversationNotes.size)
    }

    @Test
    fun `conversation memory feeds chronological notes into graph state (section 12)`() {
        val conversation = InMemoryConversationMemoryStore().apply {
            repeat(6) { index ->
                append(
                    ConversationRecord(
                        schemaVersion = CURRENT_SCHEMA_VERSION, turnId = UUID.randomUUID(), sessionId = UUID.randomUUID(),
                        speaker = if (index % 2 == 0) ConversationSpeaker.USER else ConversationSpeaker.ASSISTANT,
                        text = "turn $index", intentSummary = null, entities = emptyMap(),
                        language = "EN", timestamp = now.plusMillis(index.toLong()),
                    ),
                )
            }
        }
        val graph = MultiSourceAgentGraph(
            adapter = FakeVehicleAdapter(),
            capabilityRegistry = registry(),
            conversationStore = conversation,
            recentTurnLimit = 4,
        )
        val result = graph.execute(AgentGraphRequest("i prefer warmer cabins usually", UUID.randomUUID(), UUID.randomUUID()))
        assertEquals(4, result.state.conversationNotes.size)
        // Newest-last, chronological order preserved:
        assertTrue(result.state.conversationNotes.last().contains("turn 5"))
    }

    @Test
    fun `graph runs with every optional port unbound - subsystems stay independently constructible`() {
        val graph = MultiSourceAgentGraph(adapter = FakeVehicleAdapter(), capabilityRegistry = registry())
        val result = graph.execute(AgentGraphRequest("set the fan speed", UUID.randomUUID(), UUID.randomUUID()))
        assertEquals(GraphTerminal.SUCCESS, result.terminal)
        assertNull(result.state.knowledge)
        assertNull(result.state.preferenceContext)
        assertTrue(result.state.conversationNotes.isEmpty())
    }

    @Test
    fun `graph request rejects blank utterances`() {
        assertFailsWith<IllegalArgumentException> {
            AgentGraphRequest(" ", UUID.randomUUID(), UUID.randomUUID())
        }
    }
}

class RagCheckpointStoreIndependenceTest {

    /** §15: checkpoints are short-lived workflow state — save/load/clear works standalone. */
    @Test
    fun `agentic checkpoint store is usable by a graph without any other subsystem`() {
        val store = InMemoryAgenticMemoryStore()
        assertNull(store.loadCheckpoint("thread"))
        store.saveCheckpoint(
            AgenticCheckpoint(
                schemaVersion = CURRENT_SCHEMA_VERSION, threadId = "thread", stepIndex = 2,
                state = mapOf("route" to "KNOWLEDGE"), savedAt = Instant.ofEpochMilli(1L),
            ),
        )
        assertEquals("KNOWLEDGE", store.loadCheckpoint("thread")?.state?.get("route"))
        assertTrue(store.clearCheckpoint("thread"))
    }
}
