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
)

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
) {
    val removedAnything: Boolean get() = tripsRemoved + activityRemoved + conversationTurnsRemoved + drivingDataChunksRemoved > 0
}

/** A load that may have recovered only part of the file — the store convention. */
data class RetentionLoadResult(
    val policy: RetentionPolicy,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/** Persistence port for the driver's retention choices. */
interface RetentionPolicyStore {
    fun load(): RetentionLoadResult
    fun save(policy: RetentionPolicy)
}
