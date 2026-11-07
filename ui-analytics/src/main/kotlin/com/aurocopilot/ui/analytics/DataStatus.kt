package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.UnavailableReasons
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant

/**
 * OBD-UI plan P1: the one vocabulary every vehicle surface uses to say what a value IS. Before it,
 * freshness was a display-time check, health had its own three-state enum, and the dashboard had
 * no idea whether a value came from the car or the simulator.
 *
 * Closed set. Every member has its own label resource and a test pins that no two share one.
 */
enum class DataStatus {
    /** A fresh reading from the platform's vehicle property service. */
    LIVE,

    /** A fresh reading from AuroCopilot's own simulator — synthetic, never a measurement. */
    SIMULATED,

    /** A fresh reading whose source the binding did not declare — stated as "current", never as "live from the car". */
    CURRENT,

    /** A reading older than [STALE_AFTER]: true once, maybe not now. */
    STALE,

    /** The signal exists on this vehicle but nothing has been read yet. */
    WAITING,

    /** The signal exists, but the read failed or the source reported it unavailable. */
    UNAVAILABLE,

    /** This vehicle does not publish the signal at all — it will never arrive here. */
    UNSUPPORTED,
}

/**
 * The status of one metric. Pure, so the whole table is JVM-tested.
 *
 *  - not discovered on this vehicle, or the source says it has no such signal → [UNSUPPORTED];
 *  - discovered, no reading yet → [WAITING];
 *  - unavailable / error → [UNAVAILABLE];
 *  - a reading aged past [STALE_AFTER] → [STALE];
 *  - otherwise the declared origin decides: [LIVE], [SIMULATED], or [CURRENT] when undeclared.
 *
 * An UNSUPPORTED or WAITING metric is never drawn as a number — the caller renders the status.
 */
fun dataStatusOf(
    discovered: Boolean,
    reading: MetricValue?,
    origin: VehicleDataOrigin?,
    now: Instant,
): DataStatus = when {
    !discovered -> DataStatus.UNSUPPORTED
    reading == null -> DataStatus.WAITING
    reading is MetricValue.Unavailable && reading.reason == UnavailableReasons.NO_SUCH_METRIC -> DataStatus.UNSUPPORTED
    reading is MetricValue.Unavailable || reading is MetricValue.Error -> DataStatus.UNAVAILABLE
    isStale(reading.timestamp, now) -> DataStatus.STALE
    else -> when (origin) {
        VehicleDataOrigin.PLATFORM -> DataStatus.LIVE
        VehicleDataOrigin.SIMULATED -> DataStatus.SIMULATED
        // ACR-O1: read from the car's own OBD-II port — measured, like the platform's values.
        VehicleDataOrigin.OBD_ADAPTER -> DataStatus.LIVE
        // ADR-135 (ACR-H3): an INFO_ONLY binding discovers nothing, so this is unreachable — and if a
        // reading ever arrived anyway it is not drawn as a value: there is no vehicle it could be from.
        VehicleDataOrigin.INFO_ONLY -> DataStatus.UNAVAILABLE
        null -> DataStatus.CURRENT
    }
}

/** Whether a status carries a value worth drawing (a gauge fill, a number). */
fun DataStatus.hasValue(): Boolean = when (this) {
    DataStatus.LIVE, DataStatus.SIMULATED, DataStatus.CURRENT, DataStatus.STALE -> true
    DataStatus.WAITING, DataStatus.UNAVAILABLE, DataStatus.UNSUPPORTED -> false
}

/** The label resource for a status — one per member. */
fun dataStatusLabelRes(status: DataStatus): Int = when (status) {
    DataStatus.LIVE -> R.string.analytics_status_live
    DataStatus.SIMULATED -> R.string.analytics_status_simulated
    DataStatus.CURRENT -> R.string.analytics_status_current
    DataStatus.STALE -> R.string.analytics_status_stale
    DataStatus.WAITING -> R.string.analytics_status_waiting
    DataStatus.UNAVAILABLE -> R.string.analytics_status_unavailable
    DataStatus.UNSUPPORTED -> R.string.analytics_status_unsupported
}
