package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds

/**
 * OBD-UI plan P2: the pure half of the gauges. A gauge is drawn ONLY for a metric with a stated
 * display scale; anything else stays a tile. The scale is a drawing range in DISPLAY units — it is
 * not a normal-operating band and makes no claim about the vehicle (no warning band is drawn
 * anywhere, because no sourced threshold exists in this project).
 */
data class GaugeScale(val min: Double, val max: Double) {
    init {
        require(max > min) { "GaugeScale max must exceed min, was [$min, $max]" }
    }
}

/**
 * The closed scale table. A percentage is its own scale; speed, engine speed and coolant
 * temperature get conventional instrument-cluster ranges, matched on BOTH the metric id and the
 * source unit, so a source delivering an unexpected unit falls back to a tile instead of being
 * drawn against the wrong range.
 */
fun gaugeScaleFor(descriptor: MetricDescriptor): GaugeScale? {
    if (descriptor.dataType != MetricDataType.FLOAT && descriptor.dataType != MetricDataType.INT) return null
    return when {
        descriptor.unit == "%" -> GaugeScale(0.0, 100.0)
        descriptor.id == MetricIds.VEHICLE_SPEED && descriptor.unit == "m/s" -> GaugeScale(0.0, SPEED_SCALE_KPH)
        descriptor.id == MetricIds.ENGINE_RPM && descriptor.unit == "rpm" -> GaugeScale(0.0, RPM_SCALE)
        descriptor.id == MetricIds.COOLANT_TEMP && descriptor.unit == "°C" -> GaugeScale(0.0, COOLANT_SCALE_C)
        else -> null
    }
}

/** The fraction of the scale a DISPLAY value fills, clamped to [0, 1]. */
fun gaugeFraction(displayValue: Double, scale: GaugeScale): Float =
    ((displayValue - scale.min) / (scale.max - scale.min)).coerceIn(0.0, 1.0).toFloat()

/** True when the value lies outside the drawing range — the arc is pinned and the text says so. */
fun isBeyondScale(displayValue: Double, scale: GaugeScale): Boolean =
    displayValue < scale.min || displayValue > scale.max

/** Gauge order on the Live surface; metrics not listed follow in discovery order. */
private val GAUGE_PRIORITY = listOf(
    MetricIds.VEHICLE_SPEED,
    MetricIds.ENGINE_RPM,
    MetricIds.COOLANT_TEMP,
    MetricIds.FUEL_LEVEL,
    MetricIds.ENGINE_LOAD,
    MetricIds.THROTTLE_POSITION,
)

/** The discovered metrics that get a gauge, at most [MAX_GAUGES], in priority order. */
fun gaugeMetrics(descriptors: List<MetricDescriptor>): List<MetricDescriptor> =
    descriptors.filter { gaugeScaleFor(it) != null }
        .sortedBy { GAUGE_PRIORITY.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
        .take(MAX_GAUGES)

/** What a driver may see at a glance while moving: at most [MAX_GLANCE_TILES], in priority order. */
private val GLANCE_PRIORITY = listOf(MetricIds.VEHICLE_SPEED, MetricIds.FUEL_LEVEL, MetricIds.COOLANT_TEMP)

/** The glance tiles — only discovered metrics, never a placeholder for an absent one. */
fun glanceMetrics(descriptors: List<MetricDescriptor>): List<MetricDescriptor> =
    GLANCE_PRIORITY.mapNotNull { id -> descriptors.firstOrNull { it.id == id } }.take(MAX_GLANCE_TILES)

const val MAX_GAUGES: Int = 4
const val MAX_GLANCE_TILES: Int = 3
const val SPEED_SCALE_KPH: Double = 240.0
const val RPM_SCALE: Double = 8000.0
const val COOLANT_SCALE_C: Double = 150.0

/**
 * Guardian F4: Live's own rule, stated explicitly rather than borrowed from the text-input lock —
 * the full gauges/tiles/charts view only while PARKED; DRIVING and UNKNOWN get the glance tiles.
 * (In the shell Live is reachable only while parked anyway; the rule keeps the surface safe if it
 * is ever hosted elsewhere.)
 */
fun liveShowsFullView(mode: UxMode): Boolean = when (mode) {
    UxMode.PARKED -> true
    UxMode.DRIVING, UxMode.UNKNOWN -> false
}

/** How often surfaces re-judge freshness — well inside [STALE_AFTER]. */
const val NOW_TICK_MS: Long = 10_000
