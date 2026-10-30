package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.DtcSystem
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
    // Host-render finding (fuel/range/oil rung): gear and ignition had no name, so a simulated
    // build's Live showed the raw ids GEAR_SELECTION / IGNITION_STATE.
    MetricIds.GEAR_SELECTION -> R.string.analytics_metric_gear
    MetricIds.IGNITION_STATE -> R.string.analytics_metric_ignition
    MetricIds.FUEL_LEVEL_LOW -> R.string.analytics_warning_fuel_low
    MetricIds.RANGE_REMAINING -> R.string.analytics_metric_range
    MetricIds.ENGINE_OIL_LEVEL -> R.string.analytics_metric_engine_oil_level
    MetricIds.ENGINE_FUEL_RATE -> R.string.analytics_metric_fuel_rate
    MetricIds.EV_BATTERY_LEVEL -> R.string.analytics_metric_ev_battery_level
    MetricIds.EV_CHARGE_PORT_CONNECTED -> R.string.analytics_metric_ev_charge_port_connected
    MetricIds.EV_BATTERY_CAPACITY -> R.string.analytics_metric_ev_battery_capacity
    MetricIds.EV_INSTANTANEOUS_CHARGE_RATE -> R.string.analytics_metric_ev_charge_rate
    // ACR-D2 (ADR-119)
    MetricIds.SHORT_FUEL_TRIM_B1 -> R.string.analytics_metric_short_fuel_trim_b1
    MetricIds.LONG_FUEL_TRIM_B1 -> R.string.analytics_metric_long_fuel_trim_b1
    MetricIds.SHORT_FUEL_TRIM_B2 -> R.string.analytics_metric_short_fuel_trim_b2
    MetricIds.LONG_FUEL_TRIM_B2 -> R.string.analytics_metric_long_fuel_trim_b2
    MetricIds.INTAKE_MANIFOLD_PRESSURE -> R.string.analytics_metric_intake_manifold_pressure
    MetricIds.TIMING_ADVANCE -> R.string.analytics_metric_timing_advance
    MetricIds.INTAKE_AIR_TEMP -> R.string.analytics_metric_intake_air_temp
    MetricIds.MAF_AIR_FLOW -> R.string.analytics_metric_maf_air_flow
    MetricIds.RUN_TIME_SINCE_START -> R.string.analytics_metric_run_time_since_start
    MetricIds.DISTANCE_WITH_MIL_ON -> R.string.analytics_metric_distance_with_mil_on
    MetricIds.BAROMETRIC_PRESSURE -> R.string.analytics_metric_barometric_pressure
    MetricIds.CONTROL_MODULE_VOLTAGE -> R.string.analytics_metric_control_module_voltage
    MetricIds.ENGINE_OIL_TEMP -> R.string.analytics_metric_engine_oil_temp
    MetricIds.ADAPTER_SUPPLY_VOLTAGE -> R.string.analytics_metric_adapter_supply_voltage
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
    ScoreComponentIds.SPEEDING -> R.string.analytics_component_speeding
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

/** OBD-UI plan P4: the system a trouble code's first character names; exhaustive over [DtcSystem]. */
fun dtcSystemLabelRes(system: DtcSystem): Int = when (system) {
    DtcSystem.POWERTRAIN -> R.string.analytics_dtc_system_powertrain
    DtcSystem.BODY -> R.string.analytics_dtc_system_body
    DtcSystem.CHASSIS -> R.string.analytics_dtc_system_chassis
    DtcSystem.NETWORK -> R.string.analytics_dtc_system_network
}

/**
 * OBD-UI plan P3: the vehicle signals this dashboard knows how to label. A known signal that the
 * bound vehicle does not publish is listed as "not available to this app" instead of silently missing — on AAOS discovery omits
 * both a signal the car lacks and one this app may not read, so the label claims neither.
 */
val KNOWN_VEHICLE_METRICS: List<String> = listOf(
    MetricIds.VEHICLE_SPEED,
    MetricIds.ENGINE_RPM,
    MetricIds.COOLANT_TEMP,
    MetricIds.ENGINE_LOAD,
    MetricIds.THROTTLE_POSITION,
    MetricIds.FUEL_LEVEL,
    MetricIds.ODOMETER,
    MetricIds.AMBIENT_TEMP,
    MetricIds.HVAC_TEMPERATURE,
    MetricIds.HVAC_POWER,
    MetricIds.HVAC_FAN_SPEED,
    MetricIds.AUDIO_VOLUME,
    MetricIds.GEAR_SELECTION,
    MetricIds.IGNITION_STATE,
    MetricIds.FUEL_LEVEL_LOW,
    MetricIds.RANGE_REMAINING,
    MetricIds.ENGINE_OIL_LEVEL,
    MetricIds.EV_BATTERY_LEVEL,
    MetricIds.EV_CHARGE_PORT_CONNECTED,
    MetricIds.EV_BATTERY_CAPACITY,
    MetricIds.EV_INSTANTANEOUS_CHARGE_RATE,
)

/** The known signals absent from discovery, in [KNOWN_VEHICLE_METRICS] order. */
fun unsupportedMetricIds(discoveredIds: Set<String>): List<String> =
    KNOWN_VEHICLE_METRICS.filter { it !in discoveredIds }

