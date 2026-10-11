package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant

/**
 * OBD-UI warnings: the Diagnostics surface's warning lines. Only warnings the VEHICLE raises are
 * listed — the app applies no threshold of its own to a real car (no "coolant above X is a fault"
 * claim exists anywhere). Pure, so the whole table is JVM-tested.
 */
enum class WarningState {
    /** The vehicle reports the warning as active. */
    ACTIVE,

    /** The vehicle reports the warning as not active. */
    CLEAR,

    /** The signal exists but has no current value — see the line's [DataStatus]. */
    UNKNOWN,
}

data class WarningLine(val metricId: String, val state: WarningState, val status: DataStatus)

/** The vehicle warning signals this surface knows how to state, in display order. */
val KNOWN_WARNING_METRICS: List<String> = listOf(MetricIds.FUEL_LEVEL_LOW)

/**
 * One line per DISCOVERED warning signal. An empty list means the vehicle offers this app no
 * warning signal at all — the surface says exactly that, never "no warnings".
 */
fun warningLines(
    descriptors: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    origin: VehicleDataOrigin?,
    now: Instant,
): List<WarningLine> = KNOWN_WARNING_METRICS.mapNotNull { id ->
    if (descriptors.none { it.id == id }) return@mapNotNull null
    val reading = readings[id]
    val status = dataStatusOf(discovered = true, reading = reading, origin = origin, now = now)
    // A stale reading is not a current fact: it is stated as unknown, with its Stale status.
    val value = (reading as? MetricValue.Success)?.value as? Value.BooleanValue
    val state = when {
        value == null || status == DataStatus.STALE -> WarningState.UNKNOWN
        value.v -> WarningState.ACTIVE
        else -> WarningState.CLEAR
    }
    WarningLine(id, state, status)
}

/** The label resource for a warning signal. */
fun warningLabelRes(metricId: String): Int? = when (metricId) {
    MetricIds.FUEL_LEVEL_LOW -> R.string.analytics_warning_fuel_low
    else -> null
}
