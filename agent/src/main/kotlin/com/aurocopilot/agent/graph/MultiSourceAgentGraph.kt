package com.aurocopilot.agent.graph

import com.aurocopilot.agent.context.CoarseIntentSketch
import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.UserContext
import com.aurocopilot.agent.context.VehicleContext
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.memory.ConversationMemoryStore
import com.aurocopilot.memory.PreferenceMemoryStore
import com.aurocopilot.memory.VehicleMemoryStore
import com.aurocopilot.rag.RAGOrchestratorPort
import com.aurocopilot.rag.RagQuery
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import java.time.Instant
import java.util.UUID

/**
 * The concrete multi-source agent graph (Phase 0.4 §10's conceptual graph, realized on
 * the [DeterministicGraphRunner]):
 *
 * ```
 * START -> query_router
 *            |-- LIVE_STATE -> vehicle_context_fetch --------\
 *            |-- MEMORY     -> memory_lookup -----------------+-> context_assemble -> END(SUCCESS)
 *            |-- KNOWLEDGE  -> rag_retrieve -> rerank --------/
 *            |-- MIXED      -> vehicle_context_fetch -> memory_lookup -> rag_retrieve -> rerank -> context_assemble
 *            \-- (ambiguous) -> clarification -> END(CLARIFICATION)
 * ```
 *
 * BOUNDARIES (Phase 0.4 §22, structurally enforced — see [GraphState]):
 *  - nodes never own policy authorization, VehicleCommand creation, VHAL access,
 *    Android permissions, or vehicle verification truth;
 *  - the vehicle node READS the snapshot through the :domain [VehicleAdapter] port and
 *    has no execution path (freeze rule 4: the graph cannot bypass deterministic policy
 *    because it cannot produce anything policy would gate);
 *  - `answer_generate` is deliberately NOT part of this graph: response generation
 *    happens behind the existing [com.aurocopilot.agent.slm.LocalModelProvider] port in
 *    the L3 pipeline, not inside graph orchestration.
 *
 * ROUTER: deterministic rule router (Phase 0.4 §27 "OPEN — EXPERIMENT REQUIRED: rule
 * router vs graph router for simple requests" — the experiment stays open; this is the
 * rule-router arm, scaffolded and benchmarkable).
 *
 * All ports are optional except the vehicle adapter: each subsystem stays independently
 * constructible (roadmap §23) — a graph without :rag ports runs knowledge-free, a graph
 * without memory stores runs memory-free.
 */
class MultiSourceAgentGraph(
    private val adapter: VehicleAdapter,
    private val capabilityRegistry: CapabilityRegistry,
    private val rag: RAGOrchestratorPort? = null,
    private val preferenceStore: PreferenceMemoryStore? = null,
    private val vehicleMemoryStore: VehicleMemoryStore? = null,
    private val conversationStore: ConversationMemoryStore? = null,
    private val vehicleScope: String = DEFAULT_VEHICLE_SCOPE,
    private val sketch: CoarseIntentSketch = CoarseIntentSketch(),
    private val recentTurnLimit: Int = 4,
    bounds: GraphBounds = GraphBounds(),
    private val audit: SecurityAuditLog? = null,
) : AgentGraphPort {

    private val runner = DeterministicGraphRunner(bounds)

    private val graph: AgentGraph = AgentGraph.Builder(GraphNodeName.QUERY_ROUTER)
        .node(GraphNodeName.QUERY_ROUTER) { state -> routeNode(state) }
        .node(GraphNodeName.VEHICLE_CONTEXT_FETCH) { state -> vehicleNode(state) }
        .node(GraphNodeName.MEMORY_LOOKUP) { state -> memoryNode(state) }
        .node(GraphNodeName.RAG_RETRIEVE) { state -> ragNode(state) }
        .node(GraphNodeName.RERANK) { state -> rerankNode(state) }
        .node(GraphNodeName.CONTEXT_ASSEMBLE) { state -> assembleNode(state) }
        .node(GraphNodeName.CLARIFICATION) { state ->
            GraphTransition(state, GraphNext.End(GraphTerminal.CLARIFICATION))
        }
        .build()

    override fun execute(request: AgentGraphRequest): AgentGraphResult {
        val run = runner.run(graph, GraphState(utterance = request.utterance))
        // §23 UNEXPECTED_GRAPH_TERMINATION (ADR-021 D2): the runner returns managed
        // terminals; FAILED and TIMEOUT are the fail-closed ends that must be auditable.
        // CLARIFICATION / DENIED / UNSUPPORTED are EXPECTED outcomes, not audit events.
        // The emitter is this layer — it holds request.turnId, which the bare runner does
        // not (and GraphState.utterance is user text, never a correlation for the §22 log).
        if (run.terminal == GraphTerminal.FAILED || run.terminal == GraphTerminal.TIMEOUT) {
            audit?.record(
                SecurityEvent.of(
                    type = SecurityEventType.UNEXPECTED_GRAPH_TERMINATION,
                    occurredAt = Instant.now(),
                    correlationId = request.turnId,
                    errorType = if (run.terminal == GraphTerminal.TIMEOUT) ErrorType.TIMEOUT else null,
                )
            )
        }
        return AgentGraphResult(run.terminal, run.finalState, run.stepsTaken, run.trace)
    }

    // ------------------------------------------------------------------ nodes

    private fun routeNode(state: GraphState): GraphTransition {
        val utterance = state.utterance.lowercase()
        // ADR-104: any question-shaped utterance may need the corpus — the marker list alone missed
        // forms like "how is idle time calculated", which the chat leg answers through this graph.
        val wantsKnowledge = KNOWLEDGE_MARKERS.any { utterance.contains(it) } ||
            com.aurocopilot.agent.conversation.RagKnowledgeTurnLeg.isQuestion(state.utterance)
        val wantsPreference = PREFERENCE_MARKERS.any { utterance.contains(it) }
        val vehicleDomains = sketch.sketch(state.utterance)
        val touchesVehicle = vehicleDomains.isNotEmpty()

        val route = when {
            wantsKnowledge && touchesVehicle -> QueryRoute.MIXED
            wantsKnowledge -> QueryRoute.KNOWLEDGE
            wantsPreference && touchesVehicle -> QueryRoute.MIXED
            wantsPreference -> QueryRoute.MEMORY
            touchesVehicle -> QueryRoute.LIVE_STATE
            // Default: conversational continuity (Phase 0.4 §12 — the primary access
            // pattern for non-vehicle, non-knowledge chatter).
            else -> QueryRoute.MEMORY
        }

        val routed = state.copy(route = route)
        val next = when (route) {
            QueryRoute.LIVE_STATE -> GraphNext.To(GraphNodeName.VEHICLE_CONTEXT_FETCH)
            QueryRoute.MEMORY -> GraphNext.To(GraphNodeName.MEMORY_LOOKUP)
            QueryRoute.KNOWLEDGE -> GraphNext.To(GraphNodeName.RAG_RETRIEVE)
            QueryRoute.MIXED -> GraphNext.To(GraphNodeName.VEHICLE_CONTEXT_FETCH)
        }
        return GraphTransition(routed, next)
    }

    private fun vehicleNode(state: GraphState): GraphTransition {
        val domains = sketch.sketch(state.utterance)
        val selectedCapabilities = capabilityRegistry.all.filter { it.category in domains }
        val selectedIds = selectedCapabilities.map { it.id }.toSet()
        // ADR-019 D2 applies unchanged: a failing snapshot read propagates — the graph
        // never fabricates vehicle context to keep running.
        val snapshot = adapter.getVehicleState()
        val vehicleContext = VehicleContext(
            properties = snapshot.filterKeys { it in selectedIds },
            capabilities = selectedCapabilities,
        )
        val next = when (state.route) {
            QueryRoute.MIXED -> GraphNext.To(GraphNodeName.MEMORY_LOOKUP)
            else -> GraphNext.To(GraphNodeName.CONTEXT_ASSEMBLE)
        }
        return GraphTransition(state.copy(vehicleContext = vehicleContext), next)
    }

    private fun memoryNode(state: GraphState): GraphTransition {
        val disclosures = ArrayList<String>()
        var preferenceContext: UserContext? = null
        val memoryNotes = ArrayList<String>()
        val conversationNotes = ArrayList<String>()

        preferenceStore?.let { store ->
            val entries = store.all()
            if (entries.isNotEmpty()) {
                val reconciled = ContextAuthority.reconcilePreferences(entries)
                disclosures.addAll(reconciled.disclosures)
                preferenceContext = UserContext(
                    preferences = reconciled.survivors.mapValues { (_, entry) ->
                        com.aurocopilot.agent.context.PreferenceRecord(
                            key = entry.key,
                            value = entry.value,
                            confidence = entry.confidence,
                            source = com.aurocopilot.agent.context.PreferenceSource.fromWire(entry.provenance.wireSource),
                        )
                    }
                )
            }
        }

        vehicleMemoryStore?.let { store ->
            val reconciled = ContextAuthority.reconcileVehicleMemory(
                store.records(vehicleScope),
                capabilityRegistry.all,
            )
            disclosures.addAll(reconciled.disclosures)
            reconciled.survivors.forEach { entry ->
                memoryNotes.add(describeVehicleMemory(entry))
            }
        }

        conversationStore?.let { store ->
            store.recentTurns(recentTurnLimit).forEach { record ->
                conversationNotes.add("${record.speaker.name.lowercase()}: ${record.text}")
            }
        }

        val next = when (state.route) {
            QueryRoute.MEMORY -> GraphNext.To(GraphNodeName.CONTEXT_ASSEMBLE)
            else -> GraphNext.To(GraphNodeName.RAG_RETRIEVE)
        }
        return GraphTransition(
            state.copy(
                preferenceContext = preferenceContext,
                vehicleMemoryNotes = memoryNotes,
                conversationNotes = conversationNotes,
            ).withDisclosures(disclosures),
            next,
        )
    }

    private fun ragNode(state: GraphState): GraphTransition {
        val port = rag
            ?: return GraphTransition(
                state.withDisclosures(listOf("knowledge route requested but no RAG orchestrator is bound — no knowledge context")),
                if (state.route == QueryRoute.KNOWLEDGE) GraphNext.To(GraphNodeName.RERANK) else GraphNext.To(GraphNodeName.CONTEXT_ASSEMBLE),
            )

        val filter = RegistryCapabilityFilterProvider(capabilityRegistry, vehicleScope).filter()
        val result = port.retrieve(
            RagQuery(text = state.utterance, vehicleScope = filter.vehicleScope, capabilityFilter = filter)
        )

        val disclosures = ArrayList<String>(result.disclosures)
        var knowledge: KnowledgeContext? = null
        if (result.status == com.aurocopilot.rag.RagStatus.EVIDENCE) {
            // Keys already governed by a higher-authority source (explicit preference /
            // surviving vehicle memory) — knowledge claims on them are demoted (§17).
            val authoritativeKeys = state.preferenceContext?.preferences
                ?.filterValues { it.source == com.aurocopilot.agent.context.PreferenceSource.EXPLICIT }
                ?.keys.orEmpty()
            val reconciled = ContextAuthority.reconcileKnowledge(result.evidence, capabilityRegistry.all, authoritativeKeys)
            disclosures.addAll(reconciled.disclosures)
            knowledge = KnowledgeContext(reconciled.chunks)
        }
        val next = if (state.route == QueryRoute.KNOWLEDGE || state.route == QueryRoute.MIXED) {
            GraphNext.To(GraphNodeName.RERANK)
        } else {
            GraphNext.To(GraphNodeName.CONTEXT_ASSEMBLE)
        }
        return GraphTransition(state.copy(knowledge = knowledge).withDisclosures(disclosures), next)
    }

    /**
     * The rerank node marks the point where a dedicated reranker WOULD refine evidence
     * ordering (Phase 0.4 §27 OPEN: reranker model). Ranking itself already happened in
     * :rag's pipeline (fusion order, deterministic); the node exists so the §22 node
     * vocabulary is real and a reranker can be slotted in behind the port without
     * graph surgery.
     */
    private fun rerankNode(state: GraphState): GraphTransition =
        GraphTransition(state, GraphNext.To(GraphNodeName.CONTEXT_ASSEMBLE))

    private fun assembleNode(state: GraphState): GraphTransition =
        GraphTransition(state, GraphNext.End(GraphTerminal.SUCCESS))

    private fun describeVehicleMemory(entry: com.aurocopilot.memory.VehicleMemoryEntry): String =
        when (val record = entry.record) {
            is com.aurocopilot.memory.VehicleMemoryRecord.CapabilityFact -> "${record.featureId}=${record.present}"
            is com.aurocopilot.memory.VehicleMemoryRecord.CapabilitySetSnapshot ->
                "capability snapshot: ${record.capabilityIds.sorted().joinToString(",")}"
            is com.aurocopilot.memory.VehicleMemoryRecord.OemIdentifier ->
                "oem known=${record.known}" + (record.oemName?.let { " ($it)" } ?: "")
        }

    companion object {
        const val DEFAULT_VEHICLE_SCOPE = "default_vehicle"

        // Deterministic rule-router markers (rule-router arm of the §27 OPEN experiment).
        val KNOWLEDGE_MARKERS = listOf(
            "what is", "what does", "what's", "how does", "how do", "why does",
            "explain", "meaning of", "means", "difference between", "kya hota", "matlab",
        )
        val PREFERENCE_MARKERS = listOf(
            "prefer", "usually", "always", "i like", "my temperature", "my volume",
            "mujhe", "meri", "mera",
        )
    }
}
