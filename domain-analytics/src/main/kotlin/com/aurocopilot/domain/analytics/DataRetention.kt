package com.aurocopilot.domain.analytics

import java.time.Duration
import java.time.Instant

/**
 * Data retention (profiles-activity-retention rung, ADR-089): how long this device keeps what it
 * records, and the pure rule that decides what a sweep removes.
 *
 * Everything this app records stays on the device (no cloud, no sync — the offline guarantee), so
 * retention is the driver's only lever on how much history the car accumulates. Each period is the
 * DRIVER's choice from a closed set; the app never keeps data longer than the chosen period, and a
 * sweep runs at start-up and periodically while the app is open.
 */
data class RetentionPolicy(
    /** Recorded trips (the vehicle's history, shared by every driver). */
    val trips: RetentionPeriod = RetentionPeriod.DAYS_90,
    /** The activity log. */
    val activity: RetentionPeriod = RetentionPeriod.DAYS_30,
    /** Saved conversation turns (only when the driver keeps them — the §20 consent gate). */
    val conversation: RetentionPeriod = RetentionPeriod.DAYS_30,
    /**
     * ACR-D1 (ADR-118): the driving-data archive. NULL = OFF, the default — the archive is opt-in and
     * nothing is written until the driver chooses a period ([DRIVING_DATA_CHOICES]).
     */
    val drivingData: RetentionPeriod? = null,
    /**
     * ACR-D5 (ADR-141): the period the driver last chose, remembered when the archive is turned off, so
     * what was already kept still ages out. Null only when no period was ever saved with this field.
     */
    val drivingDataAfterOff: RetentionPeriod? = null,
    /** ACR-D5: shorter limits for some signals only. A group not listed follows [drivingDataKeptFor]. */
    val drivingSignalLimits: Map<DrivingSignalGroup, DrivingSignalLimit> = emptyMap(),
) {
    /** ACR-D5: how long what the archive holds is kept, whether or not it is still recording. */
    val drivingDataKeptFor: RetentionPeriod get() = drivingData ?: drivingDataAfterOff ?: DRIVING_DATA_OFF_FALLBACK
}

/**
 * ACR-D5: the period for an archive turned off before this field existed. It is the longest choice the
 * driver could have made, so no minute goes sooner than any choice would have removed it.
 */
val DRIVING_DATA_OFF_FALLBACK: RetentionPeriod = RetentionPeriod.DAYS_90

/**
 * ACR-D5 (ADR-141): the groups of signals the driver can limit separately, a closed set a car screen can
 * show. A signal not named here belongs to [OTHER], which the screen labels "Everything else".
 */
enum class DrivingSignalGroup(internal val metricIds: Set<String>) {
    MOVEMENT(
        setOf(
            MetricIds.VEHICLE_SPEED, MetricIds.GEAR_SELECTION, MetricIds.IGNITION_STATE, MetricIds.ODOMETER,
            MetricIds.RUN_TIME_SINCE_START, MetricIds.DISTANCE_WITH_MIL_ON,
        ),
    ),
    ENGINE(
        setOf(
            MetricIds.ENGINE_RPM, MetricIds.THROTTLE_POSITION, MetricIds.ENGINE_LOAD, MetricIds.COOLANT_TEMP,
            MetricIds.ENGINE_OIL_LEVEL, MetricIds.ENGINE_OIL_TEMP, MetricIds.SHORT_FUEL_TRIM_B1, MetricIds.LONG_FUEL_TRIM_B1,
            MetricIds.SHORT_FUEL_TRIM_B2, MetricIds.LONG_FUEL_TRIM_B2, MetricIds.INTAKE_MANIFOLD_PRESSURE,
            MetricIds.TIMING_ADVANCE, MetricIds.INTAKE_AIR_TEMP, MetricIds.MAF_AIR_FLOW,
        ),
    ),
    FUEL(
        setOf(
            MetricIds.FUEL_LEVEL, MetricIds.FUEL_LEVEL_LOW, MetricIds.RANGE_REMAINING, MetricIds.ENGINE_FUEL_RATE,
            MetricIds.EV_BATTERY_LEVEL, MetricIds.EV_CHARGE_PORT_CONNECTED, MetricIds.EV_BATTERY_CAPACITY,
            MetricIds.EV_INSTANTANEOUS_CHARGE_RATE,
        ),
    ),
    CABIN(
        setOf(
            MetricIds.HVAC_TEMPERATURE, MetricIds.HVAC_POWER, MetricIds.HVAC_FAN_SPEED, MetricIds.AUDIO_VOLUME,
            MetricIds.AMBIENT_TEMP,
        ),
    ),
    OTHER(emptySet()),
    ;

    companion object {
        /** The group [metricId] belongs to. This is a classification of an open id, not a decode of a closed value. */
        fun of(metricId: String): DrivingSignalGroup = entries.firstOrNull { metricId in it.metricIds } ?: OTHER
    }
}

/** ACR-D5: the limits a group may have. There is no "forever": the archive's own period still applies. */
enum class DrivingSignalLimit(val days: Int) {
    DAY_1(1),
    DAYS_7(7),
    DAYS_30(30),
    ;

    /** Readings in minutes that ended at or before this instant are past the limit at [now]. */
    fun cutoff(now: Instant): Instant = now.minus(Duration.ofDays(days.toLong()))
}

/** ACR-D1: the periods the driver may keep driving data for (no year: raw time series is the heaviest store). */
val DRIVING_DATA_CHOICES: List<RetentionPeriod> = listOf(RetentionPeriod.DAYS_7, RetentionPeriod.DAYS_30, RetentionPeriod.DAYS_90)

/** The closed choices. There is no "forever": everything recorded ages out. */
enum class RetentionPeriod(val days: Long) {
    DAYS_7(7),
    DAYS_30(30),
    DAYS_90(90),
    DAYS_365(365),
    ;

    val duration: Duration get() = Duration.ofDays(days)

    /** Anything recorded strictly before this instant is past retention at [now]. */
    fun cutoff(now: Instant): Instant = now.minus(duration)
}

/** A trip is past retention when it ENDED before the cutoff; one still in progress never is. */
fun TripSummary.isPastRetention(cutoff: Instant): Boolean =
    !isInProgress && (endTime ?: startTime).isBefore(cutoff)

/** An activity entry is past retention when it happened before the cutoff. */
fun ActivityEntry.isPastRetention(cutoff: Instant): Boolean = at.isBefore(cutoff)

/** What one sweep removed, per store — reported to the driver as counts, never as contents. */
data class RetentionSweepReport(
    val at: Instant,
    val tripsRemoved: Int,
    val activityRemoved: Int,
    val conversationTurnsRemoved: Int,
    /** Stores the sweep could not prune (class names only); the rest were still pruned. */
    val failures: List<String> = emptyList(),
    /** ACR-D1: driving-data chunks (one minute each) past the driver's period. */
    val drivingDataChunksRemoved: Int = 0,
    /** ACR-D5: driving-data minutes that lost one or more signals to a shorter limit. */
    val drivingSignalChunksChanged: Int = 0,
    /** ACR-D5: minutes that could not be opened, so their limited signals are still there. */
    val drivingSignalMinutesUnreadable: Int = 0,
) {
    val removedAnything: Boolean
        get() = tripsRemoved + activityRemoved + conversationTurnsRemoved + drivingDataChunksRemoved + drivingSignalChunksChanged > 0
}

/** A load that may have recovered only part of the file — the store convention. */
data class RetentionLoadResult(
    val policy: RetentionPolicy,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/**
 * ACR-D5 (ADR-141 D3): why a cleanup would not trust the device's clock. Age-based deletion cannot be
 * undone, and it is only as right as the date, so a date that cannot be believed stops it.
 */
enum class SweepClockProblem {
    /** Earlier than the last cleanup, or before this feature existed: a unit that lost its time, for example. */
    BEHIND_LAST_CLEANUP,

    /** More than [MAX_SWEEP_CLOCK_JUMP] after the last cleanup: a wrong date, or a car unused for over a year. */
    TOO_FAR_AHEAD,

    /** The record of the last cleanup could not be read, so the date cannot be compared with anything. */
    RECORD_UNREADABLE,
}

/** ACR-D5: the longest gap between cleanups taken on trust. Longer than the longest period (a year) by design. */
val MAX_SWEEP_CLOCK_JUMP: Duration = Duration.ofDays(366)

/** ACR-D5: with no record to compare with, a date before this is taken as wrong; no cleanup can have run before it. */
val EARLIEST_PLAUSIBLE_SWEEP_CLOCK: Instant = Instant.parse("2026-01-01T00:00:00Z")

/** The pure rule: null when a cleanup may trust [now]. With no record the only check possible is the floor. */
fun sweepClockProblem(now: Instant, lastSweepAt: Instant?): SweepClockProblem? = when {
    now.isBefore(lastSweepAt ?: EARLIEST_PLAUSIBLE_SWEEP_CLOCK) -> SweepClockProblem.BEHIND_LAST_CLEANUP
    lastSweepAt != null && now.isAfter(lastSweepAt.plus(MAX_SWEEP_CLOCK_JUMP)) -> SweepClockProblem.TOO_FAR_AHEAD
    else -> null
}

/** ACR-D5: a cleanup held back, and the date it would not trust, which the card shows the driver. */
data class SweepClockHold(val problem: SweepClockProblem, val clock: Instant)

/** A load that may have failed: the store convention. */
data class SweepClockLoadResult(val lastSweepAt: Instant?, val kind: StoreProblem? = null)

/** ACR-D5: when the last cleanup ran. */
interface SweepClockStore {
    fun load(): SweepClockLoadResult
    fun save(at: Instant)
}

/** Persistence port for the driver's retention choices. */
interface RetentionPolicyStore {
    fun load(): RetentionLoadResult
    fun save(policy: RetentionPolicy)
}
