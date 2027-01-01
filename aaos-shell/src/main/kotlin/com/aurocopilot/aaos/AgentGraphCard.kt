package com.aurocopilot.aaos

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.ContextGraphTrace
import com.aurocopilot.ui.analytics.theme.AuroCardBorder
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroIcons
import com.aurocopilot.ui.analytics.theme.AuroShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val AGENT_GRAPH_CARD_TEST_TAG = "agent-graph-card"
internal const val AGENT_GRAPH_TOGGLE_TEST_TAG = "agent-graph-toggle"
internal fun agentGraphProbeTestTag(probe: GraphProbe): String = "agent-graph-probe-${probe.name.lowercase()}"
internal fun agentGraphNodeTestTag(node: String): String = "agent-graph-node-$node"

/**
 * ADR-102: the fixed probes the explorer offers, one per route the router can choose. The utterances
 * are the router's INPUT (English, the language its markers match first) and are shown verbatim as
 * data; the chip labels are the localised route names.
 */
internal enum class GraphProbe(val utterance: String) {
    LIVE("set the temperature to 21"),
    KNOWLEDGE("what does the tire pressure warning mean"),
    MEMORY("remind me what we talked about"),
    MIXED("what does the climate control do, i prefer it cool"),
}

internal fun graphProbeLabel(probe: GraphProbe): LabelSpec = when (probe) {
    GraphProbe.LIVE -> LabelSpec(R.string.shell_agent_graph_probe_live)
    GraphProbe.KNOWLEDGE -> LabelSpec(R.string.shell_agent_graph_probe_knowledge)
    GraphProbe.MEMORY -> LabelSpec(R.string.shell_agent_graph_probe_memory)
    GraphProbe.MIXED -> LabelSpec(R.string.shell_agent_graph_probe_mixed)
}

/** What the explorer shows after a probe: the executed path in order, then the nodes it skipped. */
internal data class GraphPathView(val visited: List<String>, val skipped: List<String>)

/** Pure, so the JVM tests pin it: visited nodes in execution order, the rest in drawing order. */
internal fun graphPathView(trace: ContextGraphTrace, allNodes: List<String> = AuroCopilotGraph.CONTEXT_GRAPH_NODES): GraphPathView =
    GraphPathView(visited = trace.nodes, skipped = allNodes.filter { it !in trace.nodes })

/** The localised route name; a run that ended before routing says so. Unknown names are shown as-is. */
internal fun graphRouteLabel(route: String?): LabelSpec = when (route) {
    null -> LabelSpec(R.string.shell_agent_graph_route_none)
    "LIVE_STATE" -> LabelSpec(R.string.shell_agent_graph_route_live_state)
    "MEMORY" -> LabelSpec(R.string.shell_agent_graph_route_memory)
    "KNOWLEDGE" -> LabelSpec(R.string.shell_agent_graph_route_knowledge)
    "MIXED" -> LabelSpec(R.string.shell_agent_graph_route_mixed)
    else -> LabelSpec(R.string.shell_agent_graph_terminal_unknown, listOf(route))
}

/** The localised terminal; an unrecognised name is stated as unrecognised, never mapped to another. */
internal fun graphTerminalLabel(terminal: String): LabelSpec = when (terminal) {
    "SUCCESS" -> LabelSpec(R.string.shell_agent_graph_terminal_success)
    "CLARIFICATION" -> LabelSpec(R.string.shell_agent_graph_terminal_clarification)
    "DENIED" -> LabelSpec(R.string.shell_agent_graph_terminal_denied)
    "UNSUPPORTED" -> LabelSpec(R.string.shell_agent_graph_terminal_unsupported)
    "FAILED" -> LabelSpec(R.string.shell_agent_graph_terminal_failed)
    "TIMEOUT" -> LabelSpec(R.string.shell_agent_graph_terminal_timeout)
    else -> LabelSpec(R.string.shell_agent_graph_terminal_unknown, listOf(terminal))
}

/**
 * ADR-102: the agent-graph explorer on the System surface — the LangGraph-style context graph made
 * visible. A probe runs ONE bounded graph execution off the main thread
 * ([AuroCopilotGraph.traceContextGraph]) and the card draws the route, the executed path step by
 * step, the terminal, and how much context each source gave. It acts on nothing — graph nodes hold
 * no tool call, command or policy decision; a run that ends FAILED/TIMEOUT appends an audit event.
 * Live turns do not run through this graph (ADR-102 D4).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentGraphCard(probe: ((String) -> ContextGraphTrace?)?) {
    val scope = rememberCoroutineScope()
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var asked by remember { mutableStateOf<GraphProbe?>(null) }
    var running by remember { mutableStateOf(false) }
    var trace by remember { mutableStateOf<ContextGraphTrace?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = Modifier.fillMaxWidth().testTag(AGENT_GRAPH_CARD_TEST_TAG),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = AuroCardBorder,
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(40.dp).background(Brush.linearGradient(listOf(AuroColors.BrandStart, AuroColors.BrandEnd)), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AuroIcons.AgentGraph, contentDescription = null, tint = AuroColors.Background, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(labelText(LabelSpec(R.string.shell_agent_graph_title)), style = MaterialTheme.typography.titleLarge, color = AuroColors.OnSurface)
                    Text(
                        labelText(
                            LabelSpec(
                                R.string.shell_agent_graph_bounds,
                                listOf(
                                    AuroCopilotGraph.CONTEXT_GRAPH_MAX_STEPS.toString(),
                                    AuroCopilotGraph.CONTEXT_GRAPH_MAX_EXPANSIONS.toString(),
                                    AuroCopilotGraph.CONTEXT_GRAPH_MAX_TOOL_CALLS.toString(),
                                ),
                            ),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = AuroColors.Outline,
                    )
                }
                val action = labelText(LabelSpec(if (open) R.string.shell_agent_graph_hide else R.string.shell_agent_graph_show))
                val spoken = labelText(LabelSpec(R.string.shell_agent_graph_title)) + ": " + action
                androidx.compose.material3.OutlinedButton(
                    onClick = { open = !open },
                    modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(AGENT_GRAPH_TOGGLE_TEST_TAG).semantics { contentDescription = spoken },
                ) { Text(action) }
            }
            if (!open) return@Column
            Text(labelText(LabelSpec(R.string.shell_agent_graph_body)), style = MaterialTheme.typography.bodyMedium, color = AuroColors.OnSurfaceVariant)

            if (probe == null) {
                Text(labelText(LabelSpec(R.string.shell_agent_graph_unavailable)), style = MaterialTheme.typography.bodyMedium, color = AuroColors.OnSurfaceVariant)
                return@Column
            }

            Text(labelText(LabelSpec(R.string.shell_agent_graph_probe)), style = MaterialTheme.typography.titleSmall, color = AuroColors.OnSurface)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GraphProbe.entries.forEach { p ->
                    val chosen = p == asked
                    Surface(
                        onClick = {
                            if (running) return@Surface
                            asked = p
                            running = true
                            failure = null
                            scope.launch {
                                // The vehicle node reads the adapter: never on the main thread.
                                val result = runCatching { withContext(Dispatchers.Default) { probe(p.utterance) } }
                                trace = result.getOrNull()
                                // A thrown read is STATED by its class name, never its message (§22).
                                failure = result.exceptionOrNull()?.let { it::class.simpleName ?: "Exception" }
                                running = false
                            }
                        },
                        enabled = !running,
                        shape = RoundedCornerShape(38.dp),
                        color = if (chosen) AuroColors.AccentContainer else AuroColors.Surface,
                        border = BorderStroke(1.dp, if (chosen) AuroColors.BrandStart.copy(alpha = 0.6f) else AuroColors.GaugeTrack),
                        modifier = Modifier.heightIn(min = 76.dp).testTag(agentGraphProbeTestTag(p)).semantics {
                            role = androidx.compose.ui.semantics.Role.Button
                            selected = chosen
                        },
                    ) {
                        Box(Modifier.padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                            Text(labelText(graphProbeLabel(p)), style = MaterialTheme.typography.labelLarge, color = AuroColors.OnSurface)
                        }
                    }
                }
            }

            asked?.let { p ->
                Text(
                    labelText(LabelSpec(R.string.shell_agent_graph_asked, listOf(p.utterance))),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AuroColors.OnSurfaceVariant,
                )
            }
            if (running) {
                Text(labelText(LabelSpec(R.string.shell_agent_graph_running)), style = MaterialTheme.typography.bodyMedium, color = AuroColors.Outline)
            }
            failure?.let {
                Text(labelText(LabelSpec(R.string.shell_agent_graph_failed, listOf(it))), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            val t = trace
            if (!running && t != null) TracePath(t)
        }
    }
}

/** The executed path as numbered node pills joined by arrows, the terminal, then what was skipped. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TracePath(trace: ContextGraphTrace) {
    val view = graphPathView(trace)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        view.visited.forEachIndexed { i, node ->
            if (i > 0) {
                // Points along the reading direction: mirrored under RTL, where the row flows leftwards.
                val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
                Icon(
                    AuroIcons.Arrow,
                    contentDescription = null,
                    tint = AuroColors.BrandEnd,
                    modifier = Modifier.size(20.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f },
                )
            }
            val spoken = labelText(LabelSpec(R.string.shell_agent_graph_a11y_node_visited, listOf(node, (i + 1).toString())))
            Row(
                Modifier
                    .background(AuroColors.AccentContainer, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag(agentGraphNodeTestTag(node))
                    .semantics(mergeDescendants = true) { contentDescription = spoken },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(22.dp).background(Brush.linearGradient(listOf(AuroColors.BrandStart, AuroColors.BrandEnd)), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text((i + 1).toString(), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = AuroColors.Background)
                }
                Text(node, style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace), color = AuroColors.OnSurface)
            }
        }
    }
    Text(
        labelText(
            LabelSpec(
                R.string.shell_agent_graph_result,
                listOf(labelText(graphRouteLabel(trace.route)), trace.steps.toString(), labelText(graphTerminalLabel(trace.terminal))),
            ),
        ),
        style = MaterialTheme.typography.titleSmall,
        color = AuroColors.OnSurface,
    )
    Text(
        labelText(
            LabelSpec(
                R.string.shell_agent_graph_context,
                listOf(trace.vehicleSignals.toString(), trace.memoryNotes.toString(), trace.knowledgePassages.toString(), trace.disclosures.toString()),
            ),
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = AuroColors.OnSurfaceVariant,
    )
    if (view.skipped.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            view.skipped.forEach { node ->
                val spoken = labelText(LabelSpec(R.string.shell_agent_graph_a11y_node_skipped, listOf(node)))
                Text(
                    node,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = AuroColors.Outline,
                    modifier = Modifier
                        .background(Color.Transparent, RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .semantics { contentDescription = spoken },
                )
            }
        }
    }
}
