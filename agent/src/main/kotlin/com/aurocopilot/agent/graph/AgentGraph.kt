package com.aurocopilot.agent.graph

import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.UserContext
import com.aurocopilot.agent.context.VehicleContext
import com.aurocopilot.domain.parseClosedEnum

/**
 * Graph node names, Phase 0.4 §22 — a CLOSED set ("LangGraph nodes may represent…").
 * A graph may only contain nodes from this list; anything else is rejected at build
 * time, never coerced (spec §0 discipline applied to the graph vocabulary).
 */
enum class GraphNodeName(val wire: String) {
    QUERY_ROUTER("query_router"),
    CONTEXT_PLANNER("context_planner"),
    VEHICLE_CONTEXT_FETCH("vehicle_context_fetch"),
    MEMORY_LOOKUP("memory_lookup"),
    RAG_RETRIEVE("rag_retrieve"),
    RERANK("rerank"),
    CONTEXT_ASSEMBLE("context_assemble"),
    ANSWER_GENERATE("answer_generate"),
    CLARIFICATION("clarification");

    companion object {
        /**
         * Closed-enum parse on the WIRE value: unknown node names are REJECTED, never
         * coerced (spec §0). Matches the §22 wire spelling ("rag_retrieve"), consistent
         * with the other fromWire implementations (TrustLevel, PreferenceProvenance).
         */
        fun fromWire(raw: String): GraphNodeName =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown GraphNodeName '$raw' — closed set per Phase 0.4 §22, refusing to coerce",
                )
    }
}

/**
 * Graph execution terminals, Phase 0.4 §23 ("A graph execution must terminate with one
 * of…") — a CLOSED set. Every run ends in exactly one of these; there is no "still
 * running" answer past the step bound.
 */
enum class GraphTerminal {
    SUCCESS,
    CLARIFICATION,
    DENIED,
    UNSUPPORTED,
    FAILED,
    TIMEOUT;

    companion object {
        /** Closed-enum parse: unknown terminals are REJECTED, never coerced (spec §0). */
        fun fromWire(raw: String): GraphTerminal = parseClosedEnum(raw, "GraphTerminal")
    }
}

/** Query routes of the §10 conceptual graph: LIVE STATE | MEMORY | KNOWLEDGE | MIXED. */
enum class QueryRoute { LIVE_STATE, MEMORY, KNOWLEDGE, MIXED }

/**
 * The immutable state that flows through graph nodes (Phase 0.4 §10/§15: graph state is
 * WORKFLOW state — short-lived, not the canonical business database; the long-lived
 * facts live in :memory's stores and this type only ever holds copies assembled for one
 * execution).
 *
 * WHAT IS DELIBERATELY ABSENT (freeze rules 3/4, §22 "Nodes must not own"): there is no
 * ToolCall field, no VehicleCommand field, no PolicyDecision field, no authorization
 * handle. A node structurally CANNOT execute a tool, create a vehicle command, or make
 * a policy decision — the graph assembles context and routes; everything actionable
 * stays in the deterministic L5/L6 path outside the graph.
 */
data class GraphState(
    val utterance: String,
    val route: QueryRoute? = null,
    /** Live vehicle snapshot + relevant capabilities (authority source 1, Phase 0.4 §17). */
    val vehicleContext: VehicleContext? = null,
    /** Preference memory AFTER authority reconciliation (explicit > inferred). */
    val preferenceContext: UserContext? = null,
    /** Vehicle memory entries that SURVIVED authority reconciliation (registry wins). */
    val vehicleMemoryNotes: List<String> = emptyList(),
    /** Conversation memory summary lines (chronological, Phase 0.4 §12). */
    val conversationNotes: List<String> = emptyList(),
    /** RAG evidence AFTER authority reconciliation (registry/preference win). */
    val knowledge: KnowledgeContext? = null,
    /** Every explicit degradation/conflict disclosure accumulated during the run. */
    val disclosures: List<String> = emptyList(),
    /** Context-expansion counter (Phase 0.4 §23 max_context_expansion — runner-enforced). */
    val contextExpansions: Int = 0,
) {
    init {
        require(utterance.isNotBlank()) { "GraphState.utterance must not be blank" }
        require(contextExpansions >= 0) { "GraphState.contextExpansions must be >= 0" }
    }

    fun withDisclosures(newDisclosures: List<String>): GraphState =
        copy(disclosures = disclosures + newDisclosures)
}

/** Where a node sends the execution next. */
sealed interface GraphNext {
    /** Continue at a named node. */
    data class To(val node: GraphNodeName) : GraphNext

    /** Terminate the run with a §23 terminal state. */
    data class End(val terminal: GraphTerminal) : GraphNext
}

/** A node's outcome: the (possibly enriched) state plus the routing decision. */
data class GraphTransition(val state: GraphState, val next: GraphNext)

/**
 * A graph node. Pure function of the state — a node receives NO reference to the graph,
 * the runner, or any execution machinery, so self-modification of the graph is
 * structurally impossible (Phase 0.4 §23 loop rules; freeze rule 4).
 */
fun interface GraphNode {
    fun execute(state: GraphState): GraphTransition
}

/**
 * Bounded-execution limits, Phase 0.4 §23:
 *
 * ```
 * max_steps              -> hard cap on node executions per run
 * max_tool_calls         -> zero BY CONSTRUCTION: nodes cannot execute tools at all
 * max_context_expansion  -> cap on state.contextExpansions
 * max_retry_count        -> cap on consecutive re-executions of one node
 * ```
 *
 * The `LLM → tool → LLM → tool → … indefinitely` pattern of §23 cannot occur: there is
 * no tool-execution edge in this runner at all.
 */
data class GraphBounds(
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val maxContextExpansion: Int = DEFAULT_MAX_CONTEXT_EXPANSION,
    val maxRetryCount: Int = DEFAULT_MAX_RETRY_COUNT,
) {
    init {
        require(maxSteps > 0) { "GraphBounds.maxSteps must be > 0" }
        require(maxContextExpansion >= 0) { "GraphBounds.maxContextExpansion must be >= 0" }
        require(maxRetryCount >= 0) { "GraphBounds.maxRetryCount must be >= 0" }
    }

    companion object {
        const val DEFAULT_MAX_STEPS = 12
        const val DEFAULT_MAX_CONTEXT_EXPANSION = 2
        const val DEFAULT_MAX_RETRY_COUNT = 2
        const val DEFAULT_MAX_TOOL_CALLS = 0
    }
}

/**
 * Result of one bounded graph execution.
 *
 * Redesign rung (ADR-102): [trace] is the execution path — every node the runner EXECUTED, in order
 * (a node that failed the retry guard before executing is not in it). It is observability only: the
 * same run with or without a reader of the trace behaves identically, and the trace holds node NAMES
 * from the closed set, never state or utterance text.
 */
data class GraphRunResult(
    val terminal: GraphTerminal,
    val finalState: GraphState,
    val stepsTaken: Int,
    val trace: List<GraphNodeName> = emptyList(),
)

/**
 * An immutable agent graph (Phase 0.4 §10's conceptual graph). Built once via
 * [Builder]; after [Builder.build] the node set is fixed and unmodifiable — no node,
 * no result, no caller can add/remove/replace nodes mid-flight (no self-modification).
 */
class AgentGraph private constructor(
    val start: GraphNodeName,
    val nodes: Map<GraphNodeName, GraphNode>,
    val bounds: GraphBounds,
) {
    class Builder(private val start: GraphNodeName) {
        private val nodes = LinkedHashMap<GraphNodeName, GraphNode>()
        private var bounds: GraphBounds = GraphBounds()

        fun node(name: GraphNodeName, node: GraphNode): Builder {
            require(!nodes.containsKey(name)) { "duplicate node '$name' in graph definition" }
            nodes[name] = node
            return this
        }

        fun bounds(bounds: GraphBounds): Builder {
            this.bounds = bounds
            return this
        }

        fun build(): AgentGraph {
            require(nodes.containsKey(start)) { "graph start node '$start' has no registered node" }
            return AgentGraph(start, nodes.toMap(), bounds)
        }
    }
}

/**
 * Deterministic bounded graph runner (Phase 0.4 §24: the DECIDED text makes LangGraph
 * part of the orchestration ARCHITECTURE but leaves the on-device RUNTIME an open,
 * benchmark-gated experiment, and mandates port interfaces instead of library types —
 * so this is the platform-native executor behind [AgentGraphPort]; swap it for a real
 * LangGraph runtime later WITHOUT touching consumers).
 *
 * Loop rules enforced (Phase 0.4 §23):
 *  - [GraphBounds.maxSteps]: exceeding it terminates with [GraphTerminal.TIMEOUT];
 *  - [GraphBounds.maxContextExpansion]: exceeding it fails closed with [GraphTerminal.FAILED];
 *  - [GraphBounds.maxRetryCount]: consecutive re-executions of one node beyond the cap
 *    fail closed with [GraphTerminal.FAILED] (cycle guard — a repeating node pair is
 *    caught by the step bound as well);
 *  - no tool calls exist to bound ([GraphBounds.DEFAULT_MAX_TOOL_CALLS] by construction);
 *  - every run terminates with exactly one §23 terminal state.
 */
class DeterministicGraphRunner(private val bounds: GraphBounds = GraphBounds()) {

    fun run(graph: AgentGraph, initial: GraphState): GraphRunResult {
        // The RUNNER's bounds govern the execution; a graph's own bounds are advisory
        // metadata for the builder. One authority, no negotiation.
        var currentNode: GraphNodeName = graph.start
        var state: GraphState = initial
        var steps = 0
        var previousNode: GraphNodeName? = null
        var consecutiveSameNode = 0
        val trace = ArrayList<GraphNodeName>()

        while (true) {
            steps++
            if (steps > bounds.maxSteps) {
                // §23: the run MUST terminate — exceeding the step bound is a TIMEOUT,
                // not a graceless exception.
                return GraphRunResult(GraphTerminal.TIMEOUT, state, steps - 1, trace.toList())
            }

            val node = graph.nodes[currentNode]
                ?: return GraphRunResult(
                    GraphTerminal.FAILED,
                    state.withDisclosures(listOf("graph integrity: node '$currentNode' missing — fail-closed")),
                    steps,
                    trace.toList(),
                )

            if (currentNode == previousNode) {
                consecutiveSameNode++
                if (consecutiveSameNode > bounds.maxRetryCount) {
                    return GraphRunResult(
                        GraphTerminal.FAILED,
                        state.withDisclosures(
                            listOf("cycle detected: node '$currentNode' retried beyond max_retry_count — fail-closed")
                        ),
                        steps,
                        trace.toList(),
                    )
                }
            } else {
                consecutiveSameNode = 0
            }

            trace.add(currentNode)
            val transition = node.execute(state)
            state = transition.state

            if (state.contextExpansions > bounds.maxContextExpansion) {
                return GraphRunResult(
                    GraphTerminal.FAILED,
                    state.withDisclosures(
                        listOf("context expansion exceeded max_context_expansion (${bounds.maxContextExpansion}) — fail-closed")
                    ),
                    steps,
                    trace.toList(),
                )
            }

            when (val next = transition.next) {
                is GraphNext.To -> {
                    previousNode = currentNode
                    currentNode = next.node
                }
                is GraphNext.End -> return GraphRunResult(next.terminal, state, steps, trace.toList())
            }
        }
    }
}

/**
 * The agent-graph port, Phase 0.4 §24 DECIDED: "The core interfaces must therefore be
 * AgentGraphPort, RAGOrchestratorPort" — the anti-lock-in boundary. Consumers depend on
 * THIS, never on the runner or any graph library.
 */
interface AgentGraphPort {
    fun execute(request: AgentGraphRequest): AgentGraphResult
}

/** One turn's input to the agent graph: the (non-blank) utterance and the ids that tie it to its session. */
data class AgentGraphRequest(
    val utterance: String,
    val sessionId: java.util.UUID,
    val turnId: java.util.UUID,
) {
    init {
        require(utterance.isNotBlank()) { "AgentGraphRequest.utterance must not be blank" }
    }
}

/**
 * How a graph run ended: the terminal reached, the final state, how many steps it took (bounded by
 * the graph), and — ADR-102 — the execution path ([GraphRunResult.trace]).
 */
data class AgentGraphResult(
    val terminal: GraphTerminal,
    val state: GraphState,
    val stepsTaken: Int,
    val trace: List<GraphNodeName> = emptyList(),
)
