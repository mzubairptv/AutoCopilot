package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * Graphs rung (ADR-102): the pure half of the Graphs destination — an OBD-II-app-style live plotter
 * over the session's bounded series ([AnalyticsUiState.series]). Everything here is deterministic and
 * JVM-tested; the composables in `GraphsSurface.kt` only draw what these functions return.
 *
 * Honesty rules carried over from the sparklines: a window is cut on the readings' OWN timestamps
 * (the plot states what was recorded, never a promised range), values are converted to display units
 * by [displayNumber] only, an enum-coded signal is never plotted ([chartableMetrics]), and a window
 * with no readings is stated as such instead of drawing a flat line at zero.
 */

/** The time windows the plotter offers. Bounded above by the series' own capacity (~10 min at 1 Hz). */
enum class GraphWindow(val seconds: Long) {
    SECONDS_30(30),
    MINUTE_1(60),
    MINUTES_5(300),
    MINUTES_10(600),
    ;

    val millis: Long get() = seconds * 1_000L
}

/** STACKED: one strip chart per signal, each on its own axis. OVERLAY: one chart, each line normalised. */
enum class GraphLayout { STACKED, OVERLAY }

/** How many signals the plotter draws at once — a fifth line stops being readable on a car display. */
const val MAX_GRAPH_SIGNALS: Int = 4

/** The most points one line hands the canvas, whatever the window holds. */
const val GRAPH_MAX_DRAW_POINTS: Int = 240

/** Summary of the readings inside a window, in DISPLAY units. */
data class SeriesStats(
    val latest: Double,
    val first: Double,
    val min: Double,
    val max: Double,
    val avg: Double,
    val count: Int,
) {
    /** Latest minus first — what changed across the window. */
    val delta: Double get() = latest - first
}

/** One signal's plottable window: display-unit points (downsampled for drawing) and their stats. */
data class GraphSeries(
    val metricId: String,
    val unit: String?,
    val points: List<MetricPoint>,
    val stats: SeriesStats?,
)

/** A y-axis: its drawn range and the gridline values inside it. */
data class AxisRange(val min: Double, val max: Double, val ticks: List<Double>) {
    init {
        require(max > min) { "AxisRange max must exceed min, was [$min, $max]" }
    }
}

/**
 * Cuts [series] to the window ending at [rightEdgeMs], converts it to display units, and downsamples
 * it for drawing. Stats are computed over EVERY reading in the window, not the downsampled points, so
 * a peak between two drawn points is still the reported maximum.
 */
fun graphSeries(series: MetricSeries?, descriptor: MetricDescriptor, window: GraphWindow, rightEdgeMs: Long): GraphSeries {
    val unit = displayUnit(descriptor.unit)
    if (series == null) return GraphSeries(descriptor.id, unit, emptyList(), null)
    val from = rightEdgeMs - window.millis
    val inWindow = series.points
        .filter { it.timestampEpochMs in from..rightEdgeMs }
        .map { MetricPoint(it.timestampEpochMs, displayNumber(it.value, descriptor.unit).value) }
    return GraphSeries(
        metricId = descriptor.id,
        unit = unit,
        points = if (inWindow.size >= 2) downsample(inWindow, GRAPH_MAX_DRAW_POINTS) else inWindow,
        stats = seriesStats(inWindow),
    )
}

/** Min / max / mean / first / latest of [points]; null when there is nothing to summarise. */
fun seriesStats(points: List<MetricPoint>): SeriesStats? {
    if (points.isEmpty()) return null
    var min = Double.POSITIVE_INFINITY
    var max = Double.NEGATIVE_INFINITY
    var sum = 0.0
    for (p in points) {
        if (p.value < min) min = p.value
        if (p.value > max) max = p.value
        sum += p.value
    }
    return SeriesStats(
        latest = points.last().value,
        first = points.first().value,
        min = min,
        max = max,
        avg = sum / points.size,
        count = points.size,
    )
}

/**
 * A readable y-axis around [min]..[max]: the range is widened to "nice" step multiples (1, 2, 2.5, 5
 * × 10ⁿ) so the gridlines land on round numbers. A flat series gets a band around its value rather
 * than a zero-height axis, so a steady signal draws as a level line mid-chart.
 */
fun niceAxis(min: Double, max: Double, targetTicks: Int = 4): AxisRange {
    require(targetTicks >= 2) { "niceAxis needs at least 2 ticks, was $targetTicks" }
    require(!min.isNaN() && !max.isNaN() && min <= max) { "niceAxis needs min <= max, was [$min, $max]" }
    var lo = min
    var hi = max
    if (hi - lo < 1e-9) {
        val pad = maxOf(abs(lo) * 0.05, 1.0)
        lo -= pad
        hi += pad
    }
    val step = niceStep((hi - lo) / (targetTicks - 1))
    val axisMin = floor(lo / step) * step
    val axisMax = ceil(hi / step) * step
    val ticks = generateSequence(axisMin) { it + step }
        .takeWhile { it <= axisMax + step * 1e-6 }
        .map { (it / step).let { k -> kotlin.math.round(k) * step } }
        .toList()
    return AxisRange(axisMin, if (axisMax > axisMin) axisMax else axisMin + step, ticks)
}

private fun niceStep(raw: Double): Double {
    val exponent = floor(log10(raw))
    val base = 10.0.pow(exponent)
    val fraction = raw / base
    val nice = when {
        fraction <= 1.0 -> 1.0
        fraction <= 2.0 -> 2.0
        fraction <= 2.5 -> 2.5
        fraction <= 5.0 -> 5.0
        else -> 10.0
    }
    return nice * base
}

/** Where [timestampMs] sits across the window, 0 = the window's start, 1 = its right edge. */
fun xFraction(timestampMs: Long, rightEdgeMs: Long, window: GraphWindow): Float =
    (1.0 - (rightEdgeMs - timestampMs).toDouble() / window.millis).coerceIn(0.0, 1.0).toFloat()

/** Where [value] sits on [axis], 0 = bottom, 1 = top. */
fun yFraction(value: Double, axis: AxisRange): Float =
    ((value - axis.min) / (axis.max - axis.min)).coerceIn(0.0, 1.0).toFloat()

/** The reading closest in time to [timestampMs]; null for an empty line. */
fun nearestPoint(points: List<MetricPoint>, timestampMs: Long): MetricPoint? =
    points.minByOrNull { abs(it.timestampEpochMs - timestampMs) }

/** Default plot set: the classic OBD-II four, in this order, then any other plottable signal. */
private val GRAPH_PRIORITY = listOf(
    MetricIds.VEHICLE_SPEED,
    MetricIds.ENGINE_RPM,
    MetricIds.COOLANT_TEMP,
    MetricIds.ENGINE_LOAD,
    MetricIds.THROTTLE_POSITION,
    MetricIds.FUEL_LEVEL,
)

/** The plottable signals in plotter order (priority set first, then discovery order). */
fun graphableMetrics(descriptors: List<MetricDescriptor>): List<MetricDescriptor> =
    chartableMetrics(descriptors)
        .sortedBy { GRAPH_PRIORITY.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }

/** What the plotter opens with: up to [MAX_GRAPH_SIGNALS] of the plottable signals. */
fun defaultGraphSelection(descriptors: List<MetricDescriptor>): List<String> =
    graphableMetrics(descriptors).take(MAX_GRAPH_SIGNALS).map { it.id }

/**
 * Selecting a chip: a selected signal is removed; an unselected one is appended while there is room.
 * At the cap the selection is returned unchanged — the screen disables those chips and says why.
 */
fun toggleGraphSelection(selected: List<String>, metricId: String): List<String> = when {
    metricId in selected -> selected - metricId
    selected.size >= MAX_GRAPH_SIGNALS -> selected
    else -> selected + metricId
}

/** A selection restored from saved state, kept only where the car still offers the signal. */
fun restoreGraphSelection(saved: List<String>, descriptors: List<MetricDescriptor>): List<String> {
    val offered = chartableMetrics(descriptors).map { it.id }.toSet()
    return saved.filter { it in offered }.distinct().take(MAX_GRAPH_SIGNALS)
}

/** The direction a signal moved across the plotted window. */
enum class GraphTrend { RISING, FALLING, STEADY }

/**
 * One "Copilot observation": a DESCRIPTION of what a plotted line did — never a warning. Only the
 * vehicle raises warnings in this app (ADR-078); an observation makes no claim about whether a value
 * is good or bad, it states the movement the driver can also see on the chart.
 */
data class TrendNote(
    val metricId: String,
    val direction: GraphTrend,
    /** Absolute change between the opening and closing readings' means, in display units. */
    val change: Double,
    /** The mean across the whole window, in display units. */
    val average: Double,
    /** How much time the readings actually span, in seconds. */
    val spanSeconds: Long,
)

/** Readings needed before a movement is described at all. */
const val TREND_MIN_POINTS: Int = 6

/** The shortest span worth describing, in seconds. */
const val TREND_MIN_SPAN_SECONDS: Long = 10

/**
 * The observation for one plotted window, or null when there is too little to say.
 *
 * Compares the mean of the opening fifth of the readings with the mean of the closing fifth (so one
 * noisy sample cannot flip the verdict). The movement counts only past a noise floor of 3 % of the
 * window's mean magnitude, or 2 % of the observed range, whichever is larger.
 */
fun trendNote(series: GraphSeries): TrendNote? {
    val points = series.points
    if (points.size < TREND_MIN_POINTS) return null
    val span = (points.last().timestampEpochMs - points.first().timestampEpochMs) / 1_000L
    if (span < TREND_MIN_SPAN_SECONDS) return null
    val edge = maxOf(1, points.size / 5)
    val opening = points.take(edge).map { it.value }.average()
    val closing = points.takeLast(edge).map { it.value }.average()
    val average = points.map { it.value }.average()
    val range = points.maxOf { it.value } - points.minOf { it.value }
    val floor = maxOf(abs(average) * 0.03, range * 0.02, 1e-9)
    val change = closing - opening
    val direction = when {
        change > floor -> GraphTrend.RISING
        change < -floor -> GraphTrend.FALLING
        else -> GraphTrend.STEADY
    }
    return TrendNote(series.metricId, direction, abs(change), average, span)
}
