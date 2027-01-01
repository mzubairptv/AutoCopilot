package com.aurocopilot.ui.analytics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.ui.analytics.theme.AuroAlpha
import com.aurocopilot.ui.analytics.theme.AuroCardBorder
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.analytics.theme.graphSeriesColor
import java.time.Instant
import kotlinx.coroutines.delay

const val GRAPHS_SURFACE_TEST_TAG: String = "graphs-surface"
const val GRAPHS_PAUSE_TEST_TAG: String = "graphs-pause"
const val GRAPHS_OBSERVATIONS_TEST_TAG: String = "graphs-observations"

/** Stable tag per signal chip / per strip chart / per window / per layout choice. */
fun graphChipTestTag(metricId: String): String = "graph-chip-$metricId"
fun graphChartTestTag(metricId: String): String = "graph-chart-$metricId"
fun graphWindowTestTag(window: GraphWindow): String = "graph-window-${window.name.lowercase()}"
fun graphLayoutTestTag(layout: GraphLayout): String = "graph-layout-${layout.name.lowercase()}"
const val GRAPH_OVERLAY_TEST_TAG: String = "graph-overlay"

/**
 * Graphs rung (ADR-102): the OBD-II-style live plotter. Up to [MAX_GRAPH_SIGNALS] signals, a 30 s –
 * 10 min window, stacked strip charts or one overlay, pause, a drag-to-read marker, per-signal
 * min / avg / max — and "Copilot observations": deterministic descriptions of how each plotted line
 * moved ([trendNote]), never warnings.
 *
 * A parked-only reading surface, like trip history: unless the car is PARKED it states that and
 * draws nothing ([liveShowsFullView] — UNKNOWN locks too). Every plotted value carries the data
 * status of the signal's latest reading, so simulated data never passes for a measurement.
 *
 * [clock] is the window's right edge while running (re-read every second); tests pin it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GraphsSurface(
    uiState: AnalyticsUiState,
    modifier: Modifier = Modifier,
    clock: () -> Instant = { Instant.now() },
) {
    val series by uiState.series.collectAsState()
    val readings by uiState.latestReadings.collectAsState()
    val drivingMode by uiState.drivingMode.collectAsState()
    val descriptors = uiState.availableMetrics
    val graphable = remember(descriptors) { graphableMetrics(descriptors) }

    // Selection survives recreation as a joined id list; restored only where the car still offers it.
    var savedSelection by rememberSaveable { mutableStateOf<String?>(null) }
    val selection = savedSelection?.split(',')?.filter { it.isNotBlank() }
        ?.let { restoreGraphSelection(it, descriptors) }
        ?: defaultGraphSelection(descriptors)
    var windowName by rememberSaveable { mutableStateOf(GraphWindow.MINUTE_1.name) }
    val window = GraphWindow.valueOf(windowName)
    var layoutName by rememberSaveable { mutableStateOf(GraphLayout.STACKED.name) }
    val layout = GraphLayout.valueOf(layoutName)
    var pausedAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var pausedSeries by remember { mutableStateOf<Map<String, MetricSeries>?>(null) }

    // The right edge of the window: wall-clock time, re-read each second, so a signal that stops
    // arriving visibly scrolls out instead of freezing at its last value.
    var nowMs by remember { mutableStateOf(clock().toEpochMilli()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(GRAPH_TICK_MS)
            nowMs = clock().toEpochMilli()
        }
    }
    val rightEdge = pausedAt ?: nowMs
    val plotted = pausedSeries ?: series
    val now = Instant.ofEpochMilli(nowMs)

    DrivingModeLayout(drivingMode = drivingMode, modifier = modifier.testTag(GRAPHS_SURFACE_TEST_TAG)) {
        if (!liveShowsFullView(drivingMode)) {
            SectionScaffold(R.string.analytics_graphs_title, stringResource(R.string.analytics_graphs_parked_only)) {}
            return@DrivingModeLayout
        }
        if (graphable.isEmpty()) {
            SectionScaffold(R.string.analytics_graphs_title, stringResource(R.string.analytics_graphs_no_signals)) {}
            return@DrivingModeLayout
        }

        // One row of controls at every width; where it does not fit it scrolls sideways, as the chips do, so the first
        // chart is on the screen without scrolling the page.
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Segmented(
                label = stringResource(R.string.analytics_graphs_window),
                options = GraphWindow.entries,
                selected = window,
                text = { stringResource(windowLabelRes(it)) },
                tag = ::graphWindowTestTag,
                onSelect = { windowName = it.name },
            )
            Segmented(
                label = stringResource(R.string.analytics_graphs_layout),
                options = GraphLayout.entries,
                selected = layout,
                text = { stringResource(if (it == GraphLayout.STACKED) R.string.analytics_graphs_layout_stacked else R.string.analytics_graphs_layout_overlay) },
                tag = ::graphLayoutTestTag,
                onSelect = { layoutName = it.name },
            )
            PillButton(
                text = stringResource(if (pausedAt == null) R.string.analytics_graphs_pause else R.string.analytics_graphs_resume),
                selected = pausedAt != null,
                modifier = Modifier.testTag(GRAPHS_PAUSE_TEST_TAG),
                onClick = {
                    if (pausedAt == null) {
                        pausedAt = nowMs
                        pausedSeries = series
                    } else {
                        pausedAt = null
                        pausedSeries = null
                    }
                },
            )
        }

        val limitText = stringResource(R.string.analytics_graphs_signals_limit, MAX_GRAPH_SIGNALS)
        val signalsText = stringResource(R.string.analytics_graphs_signals)
        val chips: @Composable (Modifier) -> Unit = { chipModifier ->
            graphable.forEach { d ->
                val chosen = d.id in selection
                SignalChip(
                    descriptor = d,
                    color = if (chosen) graphSeriesColor(selection.indexOf(d.id)) else null,
                    selected = chosen,
                    enabled = chosen || selection.size < MAX_GRAPH_SIGNALS,
                    onClick = { savedSelection = toggleGraphSelection(selection, d.id).joinToString(",") },
                    modifier = chipModifier,
                )
            }
        }
        val charts: @Composable () -> Unit = {
            if (pausedAt != null) Hint(stringResource(R.string.analytics_graphs_paused))
            val chosen = selection.mapNotNull { id -> graphable.firstOrNull { it.id == id } }
            if (chosen.isEmpty()) {
                Text(stringResource(R.string.analytics_graphs_pick_one), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val views = chosen.map { d -> d to graphSeries(plotted[d.id], d, window, rightEdge) }
                val colorOf = { d: MetricDescriptor -> graphSeriesColor(selection.indexOf(d.id)) }
                val status = { d: MetricDescriptor -> dataStatusOf(true, readings[d.id], uiState.dataOrigin, now) }
                when (layout) {
                    GraphLayout.STACKED -> views.forEach { (d, view) -> StripChartCard(d, view, colorOf(d), status(d), window, rightEdge) }
                    GraphLayout.OVERLAY -> OverlayChartCard(views, colorOf, status, window, rightEdge)
                }
                Hint(stringResource(R.string.analytics_graphs_subtitle, MAX_GRAPH_SIGNALS))
                ObservationsCard(views, colorOf)
            }
            // ADR-146: engine speed against road speed, and time at each speed, from the same session series. They do not
            // depend on the plotted selection.
            DrivingPatternsSection(plotted, descriptors)
        }

        // ADR-167: where the page is wide the signals stand beside the charts, which then start right under the controls.
        // In a narrow window they stay one sideways-scrolling row. The limit is stated as the list's own description.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= WIDE_LAYOUT) {
                Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                    Column(
                        Modifier.width(SIGNAL_LIST_WIDTH).semantics { contentDescription = "$signalsText, $limitText" },
                        verticalArrangement = Arrangement.spacedBy(AuroSpacing.S),
                    ) { chips(Modifier.fillMaxWidth()) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) { charts() }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .semantics { contentDescription = "$signalsText, $limitText" },
                        horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { chips(Modifier) }
                    charts()
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One signal on its own axis: name, latest value, status, the chart, then min / avg / max. */
@Composable
private fun StripChartCard(descriptor: MetricDescriptor, view: GraphSeries, accent: Color, status: DataStatus, window: GraphWindow, rightEdge: Long) {
    val label = metricLabel(descriptor)
    val windowText = stringResource(windowLabelRes(window))
    val statsText = view.stats?.let { statsLine(it, descriptor, view.unit) }
    val a11y = stringResource(R.string.analytics_graphs_chart_a11y, label, windowText, statsText ?: stringResource(R.string.analytics_graphs_waiting))
    GraphCardFrame(Modifier.testTag(graphChartTestTag(descriptor.id))) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            Box(Modifier.size(10.dp).background(accent, CircleShape))
            Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            view.stats?.let {
                // Number first, then its unit, in every language.
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                        Text(
                            formatNumber(it.latest, descriptor.dataType),
                            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        view.unit?.let { u -> Text(u, style = MaterialTheme.typography.titleSmall, color = accent, modifier = Modifier.padding(bottom = 4.dp)) }
                    }
                }
            }
            DataStatusChip(status)
        }
        if (view.stats == null) {
            Text(stringResource(R.string.analytics_graphs_waiting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = AuroSpacing.Xl))
            return@GraphCardFrame
        }
        val axis = niceAxis(view.stats.min, view.stats.max)
        LiveChart(
            lines = listOf(ChartLine(view, accent, axis, descriptor)),
            window = window,
            rightEdge = rightEdge,
            yAxis = axis to descriptor,
            modifier = Modifier.fillMaxWidth().height(STRIP_HEIGHT).semantics { contentDescription = a11y },
        )
        statsText?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Every chosen signal in one chart, each normalised to its own range; the legend carries the values. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverlayChartCard(
    views: List<Pair<MetricDescriptor, GraphSeries>>,
    colorOf: (MetricDescriptor) -> Color,
    status: (MetricDescriptor) -> DataStatus,
    window: GraphWindow,
    rightEdge: Long,
) {
    val lines = views.mapNotNull { (d, v) -> v.stats?.let { ChartLine(v, colorOf(d), niceAxis(it.min, it.max), d) } }
    GraphCardFrame(Modifier.testTag(GRAPH_OVERLAY_TEST_TAG)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L), verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            views.forEach { (d, v) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                    Box(Modifier.size(width = 18.dp, height = 4.dp).background(colorOf(d), RoundedCornerShape(2.dp)))
                    Text(metricLabel(d), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        v.stats?.let { amountText(formatNumber(it.latest, d.dataType), v.unit) } ?: DASH,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    DataStatusChip(status(d))
                }
            }
        }
        if (lines.isEmpty()) {
            Text(stringResource(R.string.analytics_graphs_waiting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = AuroSpacing.Xl))
        } else {
            val windowText = stringResource(windowLabelRes(window))
            val parts = ArrayList<String>()
            for ((d, v) in views) {
                val stats = v.stats
                parts += metricLabel(d) + if (stats != null) " " + statsLine(stats, d, v.unit) else ""
            }
            val described = parts.joinToString("; ")
            val a11y = stringResource(R.string.analytics_graphs_chart_a11y, stringResource(R.string.analytics_graphs_layout_overlay), windowText, described)
            LiveChart(
                lines = lines, window = window, rightEdge = rightEdge, yAxis = null,
                modifier = Modifier.fillMaxWidth().height(OVERLAY_HEIGHT).semantics { contentDescription = a11y },
            )
        }
        Text(stringResource(R.string.analytics_graphs_overlay_hint), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
    }
}

/** Copilot observations: one deterministic description per plotted signal with enough readings. */
@Composable
private fun ObservationsCard(views: List<Pair<MetricDescriptor, GraphSeries>>, colorOf: (MetricDescriptor) -> Color) {
    val notes = views.mapNotNull { (d, v) -> trendNote(v)?.let { d to it } }
    GraphCardFrame(Modifier.testTag(GRAPHS_OBSERVATIONS_TEST_TAG)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            Box(
                Modifier.size(28.dp).background(Brush.linearGradient(listOf(AuroColors.BrandStart, AuroColors.BrandEnd)), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Icon(com.aurocopilot.ui.analytics.theme.AuroIcons.Copilot, contentDescription = null, tint = AuroColors.Background, modifier = Modifier.size(16.dp))
            }
            Column {
                Text(stringResource(R.string.analytics_graphs_observations), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.analytics_graphs_observations_hint), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            }
        }
        if (notes.isEmpty()) {
            Text(stringResource(R.string.analytics_graphs_observations_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        notes.forEach { (d, note) ->
            val unit = displayUnit(d.unit)
            @Composable fun amount(v: Double) = amountText(formatNumber(v, d.dataType), unit)
            val span = durationText(note.spanSeconds)
            val text = when (note.direction) {
                GraphTrend.RISING -> stringResource(R.string.analytics_graphs_trend_rising, metricLabel(d), amount(note.change), span)
                GraphTrend.FALLING -> stringResource(R.string.analytics_graphs_trend_falling, metricLabel(d), amount(note.change), span)
                GraphTrend.STEADY -> stringResource(R.string.analytics_graphs_trend_steady, metricLabel(d), amount(note.average), span)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                // The sentence carries the meaning; the arrow is a decorative glyph (no spoken text),
                // tilted for the direction. It points the way the charts run, left to right.
                androidx.compose.material3.Icon(
                    com.aurocopilot.ui.analytics.theme.AuroIcons.Arrow,
                    contentDescription = null,
                    tint = colorOf(d),
                    modifier = Modifier.size(24.dp).graphicsLayer {
                        rotationZ = when (note.direction) {
                            GraphTrend.RISING -> -35f
                            GraphTrend.FALLING -> 35f
                            GraphTrend.STEADY -> 0f
                        }
                    },
                )
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("graph-note-${d.id}"))
            }
        }
    }
}

/** One plotted line: its window, colour and the axis it is scaled against. */
private class ChartLine(val series: GraphSeries, val color: Color, val axis: AxisRange, val descriptor: MetricDescriptor)

/**
 * The chart canvas: gridlines, time ticks, each line with a fading fill, a halo on the newest
 * reading, and a marker the driver places by tapping or dragging (tap again to hide). With [yAxis]
 * the gridlines are labelled in that signal's units; without it (overlay) the lines are normalised.
 * ADR-167 (UI audit F22): time runs left to right in every language, as on the car's own instruments; the words around the
 * chart still follow the language.
 */
@Composable
private fun LiveChart(
    lines: List<ChartLine>,
    window: GraphWindow,
    rightEdge: Long,
    yAxis: Pair<AxisRange, MetricDescriptor>?,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    var marker by remember { mutableStateOf<Float?>(null) }
    val labelStyle = TextStyle(color = AuroColors.Outline, fontSize = 16.sp)
    val tickLabels = timeTickLabels(window)
    val gridColor = AuroColors.Outline.copy(alpha = AuroAlpha.TINT)
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val valueStyle = TextStyle(color = AuroColors.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset -> marker = if (marker == null) offset.x / size.width else null }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ -> marker = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
    ) {
        val ticks = yAxis?.first?.ticks ?: listOf(0.0, 0.25, 0.5, 0.75, 1.0)
        val yLabels = yAxis?.let { (_, d) -> ticks.map { measurer.measure(formatNumber(it, d.dataType), labelStyle) } }
        // As wide as the widest label, so "62,400" is never cut.
        val leftGutter = yLabels?.maxOfOrNull { it.size.width }?.plus(AXIS_GAP.toPx()) ?: 0f
        val bottomGutter = measurer.measure("0", labelStyle).size.height + AXIS_GAP.toPx()
        val plotW = size.width - leftGutter
        val plotH = size.height - bottomGutter
        fun x(fr: Float) = leftGutter + plotW * fr
        fun y(fr: Float) = plotH * (1f - fr) * 0.92f + plotH * 0.04f

        // Horizontal gridlines (labelled on a single-signal chart).
        ticks.forEachIndexed { i, t ->
            val fr = yAxis?.let { yFraction(t, it.first) } ?: t.toFloat()
            val yy = y(fr)
            drawLine(gridColor, Offset(leftGutter, yy), Offset(size.width, yy), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            yLabels?.get(i)?.let { label ->
                val top = (yy - label.size.height / 2f).coerceIn(0f, plotH - label.size.height)
                drawText(label, topLeft = Offset(leftGutter - label.size.width - AXIS_GAP.toPx() / 2, top))
            }
        }
        // Vertical time divisions and their labels (oldest … now).
        tickLabels.forEachIndexed { i, text ->
            val fr = i / (tickLabels.size - 1).toFloat()
            val xx = x(fr)
            drawLine(gridColor, Offset(xx, 0f), Offset(xx, plotH), strokeWidth = 1f)
            val layout = measurer.measure(text, labelStyle)
            val tx = (xx - layout.size.width / 2f).coerceIn(leftGutter, size.width - layout.size.width)
            drawText(layout, topLeft = Offset(tx, plotH + 4f))
        }

        lines.forEach { line ->
            val pts = line.series.points
            if (pts.isEmpty()) return@forEach
            val path = Path()
            val fill = Path()
            pts.forEachIndexed { i, p ->
                val px = x(xFraction(p.timestampEpochMs, rightEdge, window))
                val py = y(yFraction(p.value, line.axis))
                if (i == 0) {
                    path.moveTo(px, py); fill.moveTo(px, plotH)
                    fill.lineTo(px, py)
                } else {
                    path.lineTo(px, py); fill.lineTo(px, py)
                }
            }
            val lastX = x(xFraction(pts.last().timestampEpochMs, rightEdge, window))
            fill.lineTo(lastX, plotH)
            fill.close()
            if (lines.size == 1) {
                drawPath(fill, Brush.verticalGradient(listOf(line.color.copy(alpha = 0.30f), line.color.copy(alpha = 0.0f)), startY = 0f, endY = plotH))
            }
            drawPath(path, line.color, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val last = pts.last()
            val lc = Offset(lastX, y(yFraction(last.value, line.axis)))
            drawCircle(line.color.copy(alpha = 0.22f), radius = 10.dp.toPx(), center = lc)
            drawCircle(line.color, radius = 4.5.dp.toPx(), center = lc)
            drawCircle(surface, radius = 2.dp.toPx(), center = lc)
        }

        // The reading marker.
        marker?.let { m ->
            // [m] is the finger's place across the whole canvas, the labels' gutter included.
            val xx = (m * size.width).coerceIn(leftGutter, size.width)
            val tsFr = (xx - leftGutter) / plotW
            val ts = rightEdge - ((1f - tsFr) * window.millis).toLong()
            drawLine(AuroColors.OnSurface.copy(alpha = 0.6f), Offset(xx, 0f), Offset(xx, plotH), strokeWidth = 1.5f)
            var labelY = 4f
            lines.forEach { line ->
                val p = nearestPoint(line.series.points, ts) ?: return@forEach
                val pc = Offset(x(xFraction(p.timestampEpochMs, rightEdge, window)), y(yFraction(p.value, line.axis)))
                drawCircle(line.color, radius = 6.dp.toPx(), center = pc)
                drawCircle(surface, radius = 3.dp.toPx(), center = pc)
                val text = formatNumber(p.value, line.descriptor.dataType) + (line.series.unit?.let { " $it" } ?: "")
                val layout = measurer.measure(text, valueStyle.copy(color = line.color))
                val lx = if (xx + 10f + layout.size.width < size.width) xx + 10f else xx - 10f - layout.size.width
                drawRoundRect(surface.copy(alpha = 0.92f), topLeft = Offset(lx - 6f, labelY - 2f), size = androidx.compose.ui.geometry.Size(layout.size.width + 12f, layout.size.height + 4f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f, 8f))
                drawText(layout, topLeft = Offset(lx, labelY))
                labelY += layout.size.height + 8f
            }
        }
    }
}

/** The time-axis labels for a window, oldest first: e.g. −60 s, −45 s, −30 s, −15 s, now. */
@Composable
private fun timeTickLabels(window: GraphWindow): List<String> {
    val now = stringResource(R.string.analytics_graphs_now)
    return (TIME_DIVISIONS downTo 0).map { i ->
        val seconds = window.seconds * i / TIME_DIVISIONS
        when {
            i == 0 -> now
            seconds % 60L == 0L && seconds >= 60L -> stringResource(R.string.analytics_graphs_tick_minutes, (seconds / 60L).toInt())
            else -> stringResource(R.string.analytics_graphs_tick_seconds, seconds.toInt())
        }
    }
}

@Composable
private fun statsLine(stats: SeriesStats, d: MetricDescriptor, unit: String?): String {
    @Composable fun v(x: Double) = amountText(formatNumber(x, d.dataType), unit)
    return stringResource(R.string.analytics_graphs_stats, v(stats.min), v(stats.avg), v(stats.max))
}

private fun windowLabelRes(window: GraphWindow): Int = when (window) {
    GraphWindow.SECONDS_30 -> R.string.analytics_graphs_window_30s
    GraphWindow.MINUTE_1 -> R.string.analytics_graphs_window_1m
    GraphWindow.MINUTES_5 -> R.string.analytics_graphs_window_5m
    GraphWindow.MINUTES_10 -> R.string.analytics_graphs_window_10m
}

/** The card every graph block sits in. */
@Composable
private fun GraphCardFrame(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(AuroShape.CardRadius),
        border = AuroCardBorder,
    ) {
        Column(Modifier.fillMaxWidth().padding(AuroSpacing.L), verticalArrangement = Arrangement.spacedBy(AuroSpacing.M), content = content)
    }
}

/** A labelled segmented control: one pill per option, the chosen one filled. 76 dp touch floor. */
@Composable
private fun <T> Segmented(
    label: String,
    options: List<T>,
    selected: T,
    text: @Composable (T) -> String,
    tag: (T) -> String,
    onSelect: (T) -> Unit,
) {
    run {
        Row(
            Modifier
                .background(AuroColors.Surface, RoundedCornerShape(SEGMENT_HEIGHT / 2))
                .padding(4.dp)
                .semantics { contentDescription = label },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { option ->
                val chosen = option == selected
                Surface(
                    onClick = { onSelect(option) },
                    shape = RoundedCornerShape(SEGMENT_HEIGHT / 2),
                    color = if (chosen) AuroColors.AccentContainer else Color.Transparent,
                    modifier = Modifier
                        .heightIn(min = SEGMENT_HEIGHT)
                        .testTag(tag(option))
                        .semantics { this.selected = chosen; role = Role.Tab },
                ) {
                    Box(Modifier.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text(option),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal),
                            color = if (chosen) AuroColors.OnSurface else AuroColors.OnSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/** A signal chip: its category dot, its name; selected chips are filled and outlined in that hue. */
@Composable
private fun SignalChip(descriptor: MetricDescriptor, color: Color?, selected: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    // A chosen chip wears its line's colour (the chips double as the legend); others stay neutral.
    val accent = color ?: AuroColors.OnSurfaceVariant
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(SEGMENT_HEIGHT / 2),
        color = if (selected) accent.copy(alpha = AuroAlpha.TINT) else AuroColors.Surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) accent.copy(alpha = 0.7f) else AuroColors.GaugeTrack),
        modifier = modifier
            .heightIn(min = SEGMENT_HEIGHT)
            .testTag(graphChipTestTag(descriptor.id))
            .semantics {
                this.selected = selected
                role = Role.Checkbox
            },
    ) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            Box(Modifier.size(10.dp).background(if (enabled) accent else accent.copy(alpha = 0.35f), CircleShape))
            Text(
                metricLabel(descriptor),
                style = MaterialTheme.typography.labelLarge,
                color = when {
                    selected -> AuroColors.OnSurface
                    enabled -> AuroColors.OnSurfaceVariant
                    else -> AuroColors.Outline
                },
            )
        }
    }
}

/** A single pill action (pause / resume). */
@Composable
private fun PillButton(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(SEGMENT_HEIGHT / 2),
        color = if (selected) AuroColors.AccentContainer else AuroColors.Surface,
        border = AuroCardBorder,
        modifier = modifier.heightIn(min = AuroShape.MinTouchTarget).semantics {
            role = Role.Button
            this.selected = selected
        },
    ) {
        Box(Modifier.padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
            Text(text, style = MaterialTheme.typography.titleSmall, color = AuroColors.OnSurface)
        }
    }
}

private const val GRAPH_TICK_MS = 1_000L
private const val TIME_DIVISIONS = 4
private val STRIP_HEIGHT = 168.dp
private val OVERLAY_HEIGHT = 260.dp
private val AXIS_GAP = 10.dp
private val SIGNAL_LIST_WIDTH = 252.dp
/** The shell's 76 dp touch floor, applied to every chip and segment (ADR-046/050). */
private val SEGMENT_HEIGHT = AuroShape.MinTouchTarget
