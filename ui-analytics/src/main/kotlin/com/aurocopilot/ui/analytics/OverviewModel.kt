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
