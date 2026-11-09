package com.aurocopilot.domain.analytics

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * Time-series store and trip detector for vehicle metrics (post-Sprint-27 extension rung).
 * Pure Kotlin, no Android dependencies — implemented in `:vehicle-integration-analytics`
 * and consumed by the UI state, the agent queries, and the composition root.
 *
 * Responsibilities:
 *  - bounded per-metric history (retention by age AND count);
 *  - aggregates (min/max/avg/count) over closed windows;
 *  - trip detection from MOVEMENT (this platform exposes no ignition signal): a trip starts
 *    on the first sample above [VehicleRepositoryConfig.startSpeedMps] and ends after a
 *    sustained stop of [VehicleRepositoryConfig.endHoldDuration]; finalization delegates to
 *    the [AnalyticsEngine];
 *  - completed-trip history, optionally persisted through a [TripHistoryStore].
 *
 * Fail-closed posture: an unknown metric reads back as "no data" (null / empty), a failed
 * read is recorded as an error entry and never blocks successful metrics, and a corrupt
 * persisted trip file is DISCLOSED through [getTripHistoryProblem] rather than silently
 * presented as an empty history.
 */
interface VehicleRepository {

    /** Record one snapshot; callers may record single-metric snapshots as values arrive. */
    fun recordSnapshot(snapshot: TelemetrySnapshot)

    /** Latest successful value for a metric, or null when nothing was recorded. */
    fun getLatest(metricId: String): MetricValue.Success?

    /** Most recently published reading for a metric (success, unavailable, or error). */
    fun getLatestOrError(metricId: String): MetricValue?

    /** Successful history entries in [start, end], newest first, capped at [limit]. */
    fun getHistory(
        metricId: String,
        start: Instant,
        end: Instant = Instant.now(),
        limit: Int = Int.MAX_VALUE,
    ): List<MetricValue.Success>

    /** Aggregates over numeric history in [start, end]; null when no numeric data exists. */
    fun getAggregates(
        metricId: String,
        start: Instant,
        end: Instant = Instant.now(),
    ): MetricAggregates?

    /** Recorded read failures for a metric in [start, end]. */
    fun getErrors(
        metricId: String,
        start: Instant,
        end: Instant = Instant.now(),
    ): List<MetricValue.Error>

    /** Completed and in-progress trips whose [TripSummary.startTime] falls in the window. */
    fun getTrips(start: Instant, end: Instant = Instant.now()): List<TripSummary>

    /** A specific trip by id, or null. */
    fun getTrip(tripId: UUID): TripSummary?

    /** The in-progress trip, if a movement-defined trip is open. */
    fun getCurrentTrip(): TripSummary?

    /**
     * ADR-089 retention: removes completed trips that ended before [cutoff] and returns how many.
     * No default body on purpose — a repository that silently kept everything would turn the
     * driver's retention choice into a promise nothing keeps.
     */
    fun removeTripsEndedBefore(cutoff: Instant): Int

    /** ADR-089: removes every completed trip (the driver's erase); returns how many. */
    fun removeAllTrips(): Int

    /**
     * Non-null when the persisted trip history could not be read at startup. The history
     * then starts empty and the next save replaces the unreadable file — the problem is
     * stated, never silent.
     */
    fun getTripHistoryProblem(): String?

    /**
     * The closed kind of [getTripHistoryProblem], for the screen to localise (the string stays the
     * diagnostic detail). Default null keeps existing implementations source-compatible.
     */
    fun getTripHistoryProblemKind(): TripHistoryProblem? = null

    /** Live successful updates for one metric (no replay beyond the latest value). */
    fun observeLatest(metricId: String): Flow<MetricValue.Success>

    /**
     * Live readings for a set of metrics as one filtered map — a SINGLE upstream flow so the
     * UI collects once and does not fan out one collector per metric. Carries
     * [MetricValue.Unavailable] readings for derived metrics that could not be computed, so
     * the UI can state "unavailable" rather than omit or zero them.
     */
    fun observeLatestMetrics(metricIds: Set<String>): Flow<Map<String, MetricValue>>

    /** Trip updates: started, updated in progress, completed (completed last). */
    fun observeTrips(): Flow<TripSummary>

    /** Release resources (flows, in-memory state). Persisted trips stay on disk. */
    fun close()
}

/** Repository tuning — injected at construction for testability and rung selection. */
data class VehicleRepositoryConfig(
    /** Maximum history retention per metric. */
    val maxHistoryDuration: Duration = Duration.ofHours(24),
    /** Maximum data points retained per metric. */
    val maxDataPointsPerMetric: Int = 10_000,
    /** Window used for the rolling aggregates the UI refreshes on a timer. */
    val aggregationWindow: Duration = Duration.ofMinutes(5),
    /** Trips shorter than this are discarded. */
    val minTripDuration: Duration = Duration.ofSeconds(30),
    /** Metric read for trip detection (the movement signal). */
    val speedMetricId: String = MetricIds.VEHICLE_SPEED,
    /** Completed trips retained (oldest dropped first). */
    val maxStoredTrips: Int = DEFAULT_MAX_STORED_TRIPS,
    /** A trip still open after this long is force-finalized (bounds runaway trips). */
    val maxTripDuration: Duration = Duration.ofHours(2),
    /** A trip ends after the vehicle stays below [startSpeedMps] this long. */
    val endHoldDuration: Duration = Duration.ofSeconds(60),
    /** Movement threshold: the speed above which the vehicle counts as moving (m/s). */
    val startSpeedMps: Double = 0.3,
    /** Distance/idle integration ignores sample gaps longer than this (sparse sampling). */
    val maxSampleGap: Duration = Duration.ofSeconds(10),
    /** Vehicle scope recorded on trips this repository creates. */
    val vehicleScope: String = "default_vehicle",
)

/**
 * Trip-history persistence seam. Implementations must be fail-closed on read: an unreadable
 * payload is reported through [TripHistoryLoadResult.problem] with whatever trips WERE
 * recoverable (possibly none), never silently decoded into plausible-looking trips.
 */
interface TripHistoryStore {

    /** Load persisted completed trips, oldest first, plus a problem statement if any. */
    fun load(): TripHistoryLoadResult

    /** Replace the persisted history with [trips] (completed trips only, oldest first). */
    fun save(trips: List<TripSummary>)
}

/** Result of [TripHistoryStore.load]; [problem] is null on a clean (or first-run) load. */
data class TripHistoryLoadResult(
    val trips: List<TripSummary>,
    val problem: String?,
    val kind: TripHistoryProblem? = problem?.let { TripHistoryProblem.UNREADABLE },
)

/** Why the trip history is not fully healthy — closed, localised by the UI. */
enum class TripHistoryProblem {
    /** The file could not be read at all; the original is kept as a backup before the next save. */
    UNREADABLE,

    /** The file is from a format version this build does not read; it is kept as a backup. */
    UNSUPPORTED_VERSION,

    /** Some trip entries were unreadable and skipped; the rest were recovered. */
    ENTRIES_SKIPPED,

    /** A completed trip could not be written to the file. */
    SAVE_FAILED,
}

/** Completed trips kept: the repository and its file store share this one limit. */
const val DEFAULT_MAX_STORED_TRIPS: Int = 200
