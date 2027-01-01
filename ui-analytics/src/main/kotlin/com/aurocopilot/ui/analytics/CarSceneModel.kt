package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant

/**
 * The Home car: each part is lit by one reading. A part says only "the car is telling us this"; it never claims a state
 * the app cannot read (no lamps, doors or windows). In reading order, three above the car and three below.
 */
enum class CarPart { OUTSIDE, CABIN, ENGINE, ENERGY, IGNITION, RANGE }

enum class PartLight {
    /** A current reading. */
    LIT,

    /** A reading that has gone stale. */
    DIM,

    /** No reading: not offered, not read yet, or failed. */
    DARK,
}

data class PartReading(
    val part: CarPart,
    /** The signal this part stands for, whether or not the car offers it. */
    val metricId: String,
    val descriptor: MetricDescriptor?,
    val status: DataStatus,
    /** The VEHICLE raised a warning about the very quantity this part shows. */
    val warned: Boolean,
) {
    val light: PartLight = when (status) {
        DataStatus.LIVE, DataStatus.SIMULATED, DataStatus.CURRENT -> PartLight.LIT
        DataStatus.STALE -> PartLight.DIM
        DataStatus.WAITING, DataStatus.UNAVAILABLE, DataStatus.UNSUPPORTED -> PartLight.DARK
    }
}

/** Every part, in [CarPart] order. A signal the car does not offer stays in the list, dark and named. */
fun carParts(
    descriptors: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    origin: VehicleDataOrigin?,
    now: Instant,
): List<PartReading> {
    val active = warningLines(descriptors, readings, origin, now).filter { it.state == WarningState.ACTIVE }.map { it.metricId }
    return CarPart.entries.map { part ->
        val id = metricOf(part, descriptors)
        val descriptor = descriptors.firstOrNull { it.id == id }
        PartReading(
            part = part,
            metricId = id,
            descriptor = descriptor,
            status = dataStatusOf(descriptor != null, readings[id], origin, now),
            // Low oil marks no part: the engine's number is its coolant, which may be fine. The panel names it.
            warned = part == CarPart.ENERGY && id == MetricIds.FUEL_LEVEL && MetricIds.FUEL_LEVEL_LOW in active,
        )
    }
}

/** The tank, or the battery in a car that offers a battery level and no fuel level. */
private fun metricOf(part: CarPart, descriptors: List<MetricDescriptor>): String = when (part) {
    CarPart.OUTSIDE -> MetricIds.AMBIENT_TEMP
    CarPart.CABIN -> MetricIds.HVAC_TEMPERATURE
    CarPart.ENGINE -> MetricIds.COOLANT_TEMP
    CarPart.ENERGY -> {
        val offered = descriptors.map { it.id }
        if (MetricIds.FUEL_LEVEL !in offered && MetricIds.EV_BATTERY_LEVEL in offered) MetricIds.EV_BATTERY_LEVEL else MetricIds.FUEL_LEVEL
    }
    CarPart.IGNITION -> MetricIds.IGNITION_STATE
    CarPart.RANGE -> MetricIds.RANGE_REMAINING
}

/** How full the drawn tank or battery is, 0..1; null unless there is a percentage to show. */
fun energyFraction(part: PartReading, reading: MetricValue?): Float? {
    if (part.light == PartLight.DARK || part.descriptor?.unit != "%") return null
    val percent = ((reading as? MetricValue.Success)?.value as? Value.NumberValue)?.v ?: return null
    return if (percent in 0.0..100.0) (percent / 100).toFloat() else null
}

/** The part's short name on the car. The cabin signal is the climate SETPOINT, so its name says "set to". */
fun carPartLabelRes(reading: PartReading): Int = when (reading.part) {
    CarPart.OUTSIDE -> R.string.analytics_scene_outside
    CarPart.CABIN -> R.string.analytics_scene_cabin
    CarPart.ENGINE -> R.string.analytics_scene_engine
    CarPart.ENERGY -> when {
        reading.warned -> R.string.analytics_warning_fuel_low
        reading.metricId == MetricIds.EV_BATTERY_LEVEL -> R.string.analytics_scene_battery
        else -> R.string.analytics_scene_fuel
    }
    CarPart.IGNITION -> R.string.analytics_metric_ignition
    CarPart.RANGE -> R.string.analytics_metric_range
}
