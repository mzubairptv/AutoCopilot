package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.ScoreComponentIds

/**
 * Resource mappings for the analytics dashboard (post-Sprint-27 extension rung). Metric IDs
 * are stable wire identifiers; their human labels are localized here rather than taken from
 * the descriptor's English `label`, which keeps EN/UR support in one place. Unknown metric
 * IDs fall back to the descriptor label, so a new vehicle signal still renders (in its
 * source language) instead of disappearing.
 */
fun metricLabelRes(metricId: String): Int? = when (metricId) {
    MetricIds.VEHICLE_SPEED -> R.string.analytics_metric_vehicle_speed
    MetricIds.ENGINE_RPM -> R.string.analytics_metric_engine_rpm
    MetricIds.COOLANT_TEMP -> R.string.analytics_metric_coolant_temp
    MetricIds.ENGINE_LOAD -> R.string.analytics_metric_engine_load
    MetricIds.THROTTLE_POSITION -> R.string.analytics_metric_throttle_position
    MetricIds.FUEL_LEVEL -> R.string.analytics_metric_fuel_level
    MetricIds.ODOMETER -> R.string.analytics_metric_odometer
    MetricIds.AMBIENT_TEMP -> R.string.analytics_metric_ambient_temp
    MetricIds.HVAC_TEMPERATURE -> R.string.analytics_metric_hvac_temperature
    MetricIds.HVAC_POWER -> R.string.analytics_metric_hvac_power
    MetricIds.HVAC_FAN_SPEED -> R.string.analytics_metric_hvac_fan
    MetricIds.AUDIO_VOLUME -> R.string.analytics_metric_audio_volume
    else -> null
}

/** Exhaustive category mapping: a new [MetricCategory] member must add its label here. */
fun categoryLabelRes(category: MetricCategory): Int = when (category) {
    MetricCategory.POWERTRAIN -> R.string.analytics_category_powertrain
    MetricCategory.ENERGY -> R.string.analytics_category_energy
    MetricCategory.HVAC -> R.string.analytics_category_hvac
    MetricCategory.AUDIO -> R.string.analytics_category_audio
    MetricCategory.CHASSIS -> R.string.analytics_category_chassis
    MetricCategory.TRIP -> R.string.analytics_category_trip
    MetricCategory.ENVIRONMENT -> R.string.analytics_category_environment
    MetricCategory.OTHER -> R.string.analytics_category_other
}

/** Score component labels; unknown component ids keep the engine's English label. */
fun componentLabelRes(componentId: String): Int? = when (componentId) {
    ScoreComponentIds.SMOOTH_ACCELERATION -> R.string.analytics_component_smooth_acceleration
    ScoreComponentIds.BRAKING_BEHAVIOR -> R.string.analytics_component_braking_behavior
    ScoreComponentIds.SPEED_CONSISTENCY -> R.string.analytics_component_speed_consistency
    ScoreComponentIds.IDLE_TIME -> R.string.analytics_component_idle_time
    ScoreComponentIds.EFFICIENCY -> R.string.analytics_component_efficiency
    else -> null
}

/** Score band labels; exhaustive over the closed [ScoreBand] set. */
fun scoreBandLabelRes(band: ScoreBand): Int = when (band) {
    ScoreBand.EXCELLENT -> R.string.analytics_band_excellent
    ScoreBand.GOOD -> R.string.analytics_band_good
    ScoreBand.FAIR -> R.string.analytics_band_fair
    ScoreBand.POOR -> R.string.analytics_band_poor
}
