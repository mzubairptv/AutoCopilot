package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds

/**
 * UI rung (ADR-090): what the Home overview shows, as pure functions so the JVM tests pin every
 * choice. The overview adds no figure of its own — it re-hosts readings, warnings and trips the
 * other surfaces already state, with their data status, in one glanceable place.
 */

/** The hero gauge: speed when the car offers it; nothing otherwise (never a placeholder dial). */
fun overviewHeroGauge(descriptors: List<MetricDescriptor>): MetricDescriptor? =
    descriptors.firstOrNull { it.id == MetricIds.VEHICLE_SPEED && gaugeScaleFor(it) != null }

/** Tiles beside the hero, in priority order — only discovered signals, at most [MAX_OVERVIEW_TILES]. */
fun overviewTiles(descriptors: List<MetricDescriptor>): List<MetricDescriptor> =
    OVERVIEW_TILE_PRIORITY.mapNotNull { id -> descriptors.firstOrNull { it.id == id } }.take(MAX_OVERVIEW_TILES)

/** Energy first (how far can I go), then the engine's health signals, then state. */
val OVERVIEW_TILE_PRIORITY: List<String> = listOf(
    MetricIds.FUEL_LEVEL,
    MetricIds.EV_BATTERY_LEVEL,
    MetricIds.RANGE_REMAINING,
    MetricIds.COOLANT_TEMP,
    MetricIds.IGNITION_STATE,
    MetricIds.HVAC_TEMPERATURE,
)

const val MAX_OVERVIEW_TILES: Int = 4

/** The overview's warning headline — scoped, never "all clear" (the honesty rule for headlines). */
enum class WarningHeadline {
    /** The car offers this app no warning signal at all. */
    NO_WARNING_SIGNALS,

    /** At least one warning the VEHICLE raised is active. */
    REPORTED,

    /** Some warning signal has no current value; none is active. */
    SOME_UNKNOWN,

    /** Every offered warning signal has a current value and none is active. */
    NOTHING_REPORTED,
}

/**
 * Home's warnings headline, scoped to what the vehicle reports: no warning signals at all says so;
 * otherwise any active warning wins, then any unknown, else nothing reported.
 */
fun warningHeadline(lines: List<WarningLine>): WarningHeadline = when {
    lines.isEmpty() -> WarningHeadline.NO_WARNING_SIGNALS
    lines.any { it.state == WarningState.ACTIVE } -> WarningHeadline.REPORTED
    lines.any { it.state == WarningState.UNKNOWN } -> WarningHeadline.SOME_UNKNOWN
    else -> WarningHeadline.NOTHING_REPORTED
}

/** The label of each overview link — it names its destination. */
fun overviewLinkRes(link: OverviewLink): Int = when (link) {
    OverviewLink.LIVE -> R.string.analytics_home_open_live
    OverviewLink.DIAGNOSTICS -> R.string.analytics_home_open_diagnostics
    OverviewLink.TRIPS -> R.string.analytics_home_open_trips
    OverviewLink.ACTIVITY -> R.string.analytics_home_open_activity
}

/** How many recent activity rows the overview shows. */
const val OVERVIEW_ACTIVITY_ROWS: Int = 5

// ---------------------------------------------------------------------- ADR-144: the tile sparkline

/** One sparkline point as fractions of its box: x 0 = the window's start .. 1 = now; y 0 = bottom .. 1 = top. */
data class SparkPoint(val x: Float, val y: Float)

/**
 * ADR-144: a tile's sparkline — the readings of the last [windowMs] of the live series, placed by their
 * time (a series that began 20 s ago fills only the right of the box, never stretched across it).
 *
 * - **Distinct readings only** (guardian F1): the live feed re-appends a slow signal's latest reading
 *   whenever ANY signal changes, so copies with one timestamp count once. Null with fewer than
 *   [MIN_SPARK_POINTS] distinct, finite readings, so a tile never draws a line from one or two.
 * - **A noise floor** (F2): the box spans at least [SPARK_MIN_SPAN_FRACTION] of the readings' mean, centred
 *   on their range (the same 3 % that `trendNote` ignores on Graphs), so a tile without an axis never
 *   draws a 0.5 % drift as a full-height plunge. A flat series is a level line mid-box.
 * - **The window ends at the newest reading when that is later than [nowMs]** (F3): `now` ticks every
 *   10 s, and the line must not end older than the number printed beside it.
 */
fun sparkline(
    series: MetricSeries?,
    nowMs: Long,
    windowMs: Long = SPARK_WINDOW_MS,
    maxPoints: Int = SPARK_MAX_POINTS,
): List<SparkPoint>? {
    require(windowMs > 0) { "sparkline: windowMs must be positive, was $windowMs" }
    val finite = series?.points?.filter { it.value.isFinite() } ?: return null
    val end = maxOf(nowMs, finite.maxOfOrNull { it.timestampEpochMs } ?: nowMs)
    val start = end - windowMs
    val inWindow = finite
        .filter { it.timestampEpochMs in start..end }
        .sortedBy { it.timestampEpochMs }
        .distinctBy { it.timestampEpochMs }
    if (inWindow.size < MIN_SPARK_POINTS) return null
    val shown = downsample(inWindow, maxPoints)
    val lo = shown.minOf { it.value }
    val hi = shown.maxOf { it.value }
    val span = maxOf(hi - lo, kotlin.math.abs(shown.map { it.value }.average()) * SPARK_MIN_SPAN_FRACTION)
    val bottom = (lo + hi) / 2 - span / 2
    return shown.map { p ->
        SparkPoint(
            x = ((p.timestampEpochMs - start).toDouble() / windowMs).toFloat().coerceIn(0f, 1f),
            y = if (span < FLAT_EPSILON) FLAT_Y else ((p.value - bottom) / span).toFloat().coerceIn(0f, 1f),
        )
    }
}

/** The window a tile's sparkline covers: the last two minutes. */
const val SPARK_WINDOW_MS: Long = 120_000

/** The fewest readings in the window before a sparkline is drawn. */
const val MIN_SPARK_POINTS: Int = 3

/** At most this many points are drawn (the series is downsampled, keeping the newest). */
const val SPARK_MAX_POINTS: Int = 40

/** The least span a sparkline's box covers, as a fraction of the readings' mean (Graphs' 3 % trend floor). */
const val SPARK_MIN_SPAN_FRACTION: Double = 0.03

private const val FLAT_EPSILON: Double = 1e-9
private const val FLAT_Y: Float = 0.5f
