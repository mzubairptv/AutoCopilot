package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.AnalyticsEngine
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.TripHistoryStore
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleRepository
import com.aurocopilot.domain.analytics.VehicleRepositoryConfig
import com.aurocopilot.domain.analytics.isPastRetention
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull

/**
 * In-memory [VehicleRepository] (post-Sprint-27 extension rung): bounded per-metric history,
 * on-demand aggregates, movement-defined trip detection, derived-metric materialization
 * through an optional [AnalyticsEngine], and completed-trip persistence through an optional
 * [TripHistoryStore].
 *
 * Single-threaded confinement, like the rest of the platform's in-memory engines: all
 * mutation happens on the caller's coroutine context.
 *
 * ADR-102 (found by the cloud demo run 40347962814): that sentence used to end "the telemetry
 * collector collects on one dispatcher" — it does not. [TelemetryCollector] launches one coroutine
 * PER METRIC on a multi-threaded scope, and the dashboard and the agent query this repository from
 * their own threads, so two writers could trim one history list while a third read it: a
 * ConcurrentModificationException that took the telemetry pipeline down on a simulated drive. Every
 * read and write of the history maps and the trip state now holds [state]'s monitor. The trip list
 * keeps its own monitor (the retention sweep takes only that one); it is only ever taken INSIDE
 * [state], never the other way round, so the two cannot deadlock.
 *
 * Trip definition (this platform exposes no ignition signal): a trip STARTS on the first
 * speed sample above [VehicleRepositoryConfig.startSpeedMps], and ENDS after the vehicle has
 * stayed at or below that speed for [VehicleRepositoryConfig.endHoldDuration] (or when the
 * trip exceeds [VehicleRepositoryConfig.maxTripDuration]). The end timestamp is the last
 * MOVEMENT moment, not the moment the hold elapsed — a parked car does not lengthen a trip.
 * Trips shorter than [VehicleRepositoryConfig.minTripDuration] are discarded, not saved.
 *
 * Time-driven transitions, measured on the AAOS emulator (2026-10-03): the end condition is a
 * wall-clock rule, but transitions used to be evaluated ONLY when a speed sample arrived. A
 * vehicle property is change-driven, so a car at rest delivers no samples at all and the hold
 * could never elapse — every trip stayed open forever. Transitions are therefore evaluated on
 * EVERY recorded snapshot, using the last-known-good speed when the snapshot carries none. No
 * sample is invented by that: only the transition CHECK reads the retained value, and nothing
 * enters history, the aggregates or a chart from it. The collector supplies the snapshots that
 * carry no data (a clock tick), which is also why a snapshot may legitimately be empty.
 */
class InMemoryVehicleRepository(
    private val config: VehicleRepositoryConfig = VehicleRepositoryConfig(),
    private val clock: () -> Instant = { Instant.now() },
    private val analyticsEngine: AnalyticsEngine? = null,
    private val tripHistoryStore: TripHistoryStore? = null,
    /**
     * ACR-D1 (ADR-118): every SUCCESSFUL raw observation of a snapshot, for the opt-in driving-data
     * archive — called after the repository lock is released. Errors and derived figures are never
     * passed on. A sink that throws loses its own sample, never the repository's state.
     */
    private val sampleSink: ((metricId: String, value: com.aurocopilot.domain.Value, at: Instant) -> Unit)? = null,
) : VehicleRepository {

    /** The monitor for [history], [errorHistory], [latestReadings] updates and the open-trip state. */
    private val state = Any()

    private val history: MutableMap<String, MutableList<HistoryEntry>> = mutableMapOf()
    private val errorHistory: MutableMap<String, MutableList<ErrorEntry>> = mutableMapOf()

    /** Completed trips, newest first. */
    private val trips: MutableList<TripSummary> = mutableListOf()

    /** The one upstream flow every observation derives from — no per-metric collector fan-out. */
    private val latestReadings = MutableStateFlow<Map<String, MetricValue>>(emptyMap())

    private val tripsFlow = MutableSharedFlow<TripSummary>(replay = 1, extraBufferCapacity = 16)

    private var currentTrip: TripSummary? = null
    private var lastMovementAt: Instant? = null
    private var pendingCompletion: TripSummary? = null
    private var tripHistoryProblem: String? = null
    private var tripHistoryProblemKind: com.aurocopilot.domain.analytics.TripHistoryProblem? = null

    init {
        tripHistoryStore?.let { store ->
            val result = store.load()
            trips.addAll(result.trips.sortedByDescending { it.startTime })
            tripHistoryProblem = result.problem
            tripHistoryProblemKind = result.kind
        }
    }

    override fun recordSnapshot(snapshot: TelemetrySnapshot) {
        recordSnapshotLocked(snapshot)
        // ACR-D1 guardian G6: the archive sees the snapshot AFTER the repository lock is released, so
        // its sealing, disk I/O or a first Keystore open never stalls readers of the live state.
        // G4: only the vehicle's RAW readings — a derived figure is not something the vehicle reported.
        val sink = sampleSink ?: return
        snapshot.metrics.forEach { (metricId, reading) ->
            try {
                sink(metricId, reading.value, reading.timestamp)
            } catch (_: Exception) {
                // ACR-D1: the archive's failure is the archive's (stated on its own surface).
            }
        }
    }

    private fun recordSnapshotLocked(snapshot: TelemetrySnapshot): Unit = synchronized(state) {
        // 1. Record raw readings first, so trip finalization and derived computation see the
        //    sample that just arrived.
        snapshot.metrics.forEach { (metricId, reading) ->
            recordMetric(metricId, reading, reading.timestamp)
        }
        snapshot.errors.forEach { (metricId, error) -> recordError(metricId, error) }

        // 2. Trip transitions from the movement signal. A snapshot with no speed reading is
        //    still a moment in time: the hold is a clock condition, so it is re-evaluated
        //    against the last speed the vehicle actually reported (see the class KDoc).
        val speed = snapshot.metrics[config.speedMetricId]?.let { speedSample(it) }
            ?: lastSpeedSample(at = snapshot.timestamp)
        if (speed != null) detectTransition(speed)

        // 3. Derived metrics for the current moment (recorded alongside raw history).
        computeAndRecordDerived(snapshot)

        // 4. Finalize/persist a trip only after the ending sample is in history.
        pendingCompletion?.let { ending ->
            pendingCompletion = null
            finalizeCompletedTrip(ending)
        }
    }

    // ------------------------------------------------------------------ recording

    private fun recordMetric(metricId: String, reading: MetricValue.Success, timestamp: Instant) {
        val list = history.getOrPut(metricId) { mutableListOf() }
        list.add(0, HistoryEntry(timestamp, reading))
        trim(list) { it.timestamp }
        publish(metricId, reading)
    }

    private fun recordError(metricId: String, error: MetricValue.Error) {
        val list = errorHistory.getOrPut(metricId) { mutableListOf() }
        list.add(0, ErrorEntry(error.timestamp, error))
        trim(list) { it.timestamp }
        publish(metricId, error)
    }

    private fun publish(metricId: String, reading: MetricValue) {
        latestReadings.value = latestReadings.value + (metricId to reading)
    }

    private fun computeAndRecordDerived(snapshot: TelemetrySnapshot) {
        val engine = analyticsEngine ?: return
        val derived = engine.computeDerivedMetrics(snapshot, historyForEngine(), currentTrip)
        derived.forEach { metric ->
            val value = metric.value
            if (metric.available && value != null) {
                recordMetric(metric.metricId, MetricValue.Success(value, metric.timestamp), metric.timestamp)
            } else {
                // Unavailable derived metrics are published for the UI's "unavailable" state
                // but never enter numeric history (there is no number to chart).
                publish(
                    metric.metricId,
                    MetricValue.Unavailable(
                        reason = metric.unavailableReason ?: "unavailable",
                        timestamp = metric.timestamp,
                    ),
                )
            }
        }
    }

    private fun <T> trim(list: MutableList<T>, timestamp: (T) -> Instant) {
        if (list.size > config.maxDataPointsPerMetric) {
            list.subList(config.maxDataPointsPerMetric, list.size).clear()
        }
        val cutoff = clock().minus(config.maxHistoryDuration)
        val firstOld = list.indexOfFirst { timestamp(it) < cutoff }
        if (firstOld >= 0) list.subList(firstOld, list.size).clear()
    }

    /** Snapshot of history in the engine's expected shape (newest first per metric). */
    private fun historyForEngine(): Map<String, List<MetricValue.Success>> =
        history.mapValues { (_, entries) -> entries.map { it.value } }

    // ------------------------------------------------------------------ trips

    private fun detectTransition(sample: SpeedSample) {
        val trip = currentTrip
        if (trip == null) {
            if (sample.value > config.startSpeedMps) startTrip(sample.timestamp)
            return
        }
        if (sample.value > config.startSpeedMps) lastMovementAt = sample.timestamp
        val openFor = Duration.between(trip.startTime, sample.timestamp)
        val lastMovement = lastMovementAt ?: trip.startTime
        val stationaryFor = Duration.between(lastMovement, sample.timestamp)
        val forcedByMaxDuration = openFor >= config.maxTripDuration
        val endedByHold = stationaryFor >= config.endHoldDuration
        if (forcedByMaxDuration || endedByHold) {
            val endTime = if (forcedByMaxDuration) sample.timestamp else lastMovement
            pendingCompletion = trip.copy(endTime = endTime)
            currentTrip = null
            lastMovementAt = null
        }
    }

    private fun startTrip(at: Instant) {
        val trip = TripSummary(
            tripId = UUID.randomUUID(),
            vehicleScope = config.vehicleScope,
            startTime = at,
            endTime = null,
        )
        currentTrip = trip
        lastMovementAt = at
        tripsFlow.tryEmit(trip)
    }

    private fun finalizeCompletedTrip(ending: TripSummary) {
        val endTime = ending.endTime ?: ending.startTime
        val withEnd = ending.copy(endTime = endTime)
        val finalized = analyticsEngine?.finalizeTrip(withEnd, historyForEngine())
            ?: withEnd.copy(durationSeconds = Duration.between(ending.startTime, endTime).seconds)
        val durationSeconds = finalized.durationSeconds ?: 0L
        if (durationSeconds < config.minTripDuration.seconds) return

        synchronized(trips) {
            trips.add(0, finalized)
            while (trips.size > config.maxStoredTrips) trips.removeAt(trips.size - 1)
            persistTrips()
        }
        tripsFlow.tryEmit(finalized)
    }

    /**
     * ADR-089 retention: removes every completed trip that ENDED before [cutoff]. The trip in
     * progress is never touched. The shorter history is SAVED FIRST and the trips leave memory
     * only if it was saved — a removal the file did not take did not happen (0, and the failure is
     * the stated trip-history problem). Synchronized on the trip list because the sweep runs on its
     * own schedule, not on the collector's thread.
     */
    override fun removeTripsEndedBefore(cutoff: Instant): Int = synchronized(trips) {
        replaceTrips(trips.filterNot { it.isPastRetention(cutoff) })
    }

    /** ADR-089: the driver's "erase trip history" — every completed trip; saved before it is shown. */
    override fun removeAllTrips(): Int = synchronized(trips) { replaceTrips(emptyList()) }

    /** Save-then-publish for a removal; returns how many trips left, or 0 when the save failed. */
    private fun replaceTrips(kept: List<TripSummary>): Int {
        val removed = trips.size - kept.size
        if (removed == 0) return 0
        tripHistoryStore?.let { store ->
            try {
                store.save(kept.sortedBy { it.startTime })
            } catch (e: Exception) {
                tripHistoryProblem = "trips could not be removed from the saved history (${e.javaClass.simpleName})"
                tripHistoryProblemKind = com.aurocopilot.domain.analytics.TripHistoryProblem.SAVE_FAILED
                return 0
            }
            tripHistoryProblem = null
            tripHistoryProblemKind = null
        }
        trips.clear()
        trips.addAll(kept)
        return removed
    }

    private fun persistTrips() {
        val store = tripHistoryStore ?: return
        try {
            store.save(trips.sortedBy { it.startTime })
            tripHistoryProblem = null
            tripHistoryProblemKind = null
        } catch (e: Exception) {
            // Disclosed, never swallowed: the trip happened; its persistence did not. Class name only.
            tripHistoryProblem = "completed trips could not be saved (${e.javaClass.simpleName})"
            tripHistoryProblemKind = com.aurocopilot.domain.analytics.TripHistoryProblem.SAVE_FAILED
        }
    }

    private fun speedSample(reading: MetricValue.Success): SpeedSample? {
        val speed = (reading.value as? Value.NumberValue)?.v ?: return null
        return SpeedSample(timestamp = reading.timestamp, value = speed)
    }

    /**
     * The most recent speed the vehicle ACTUALLY reported, re-dated to the moment being
     * evaluated. Null until a speed reading exists — a repository with no speed signal never
     * invents a trip boundary, which is the fail-closed answer rather than a zero.
     */
    private fun lastSpeedSample(at: Instant): SpeedSample? {
        if (currentTrip == null) return null
        val latest = history[config.speedMetricId]?.firstOrNull() ?: return null
        val value = (latest.value.value as? Value.NumberValue)?.v ?: return null
        return SpeedSample(timestamp = at, value = value)
    }

    // ------------------------------------------------------------------ queries

    override fun getLatest(metricId: String): MetricValue.Success? =
        synchronized(state) { history[metricId]?.firstOrNull()?.value }

    override fun getLatestOrError(metricId: String): MetricValue? = latestReadings.value[metricId]

    override fun getHistory(
        metricId: String,
        start: Instant,
        end: Instant,
        limit: Int,
    ): List<MetricValue.Success> = synchronized(state) {
        history[metricId]
            ?.filter { it.timestamp >= start && it.timestamp <= end }
            ?.map { it.value }
            ?.take(limit)
            ?: emptyList()
    }

    override fun getAggregates(
        metricId: String,
        start: Instant,
        end: Instant,
    ): MetricAggregates? {
        val values = synchronized(state) {
            history[metricId]
                ?.filter { it.timestamp >= start && it.timestamp <= end }
                ?.mapNotNull { (it.value.value as? Value.NumberValue)?.v }
                ?: emptyList()
        }
        if (values.isEmpty()) return null
        return MetricAggregates(
            metricId = metricId,
            windowStart = start,
            windowEnd = end,
            count = values.size.toLong(),
            min = values.min(),
            max = values.max(),
            avg = values.average(),
        )
    }

    override fun getErrors(
        metricId: String,
        start: Instant,
        end: Instant,
    ): List<MetricValue.Error> = synchronized(state) {
        errorHistory[metricId]
            ?.filter { it.timestamp >= start && it.timestamp <= end }
            ?.map { it.value }
            ?: emptyList()
    }

    override fun getTrips(start: Instant, end: Instant): List<TripSummary> {
        val all = buildList {
            synchronized(state) { currentTrip }?.let { add(it) }
            synchronized(trips) { addAll(trips) }
        }
        return all
            .filter { it.startTime >= start && it.startTime <= end }
            .sortedByDescending { it.startTime }
    }

    override fun getTrip(tripId: UUID): TripSummary? =
        synchronized(trips) { trips.firstOrNull { it.tripId == tripId } }
            ?: synchronized(state) { currentTrip }?.takeIf { it.tripId == tripId }

    override fun getCurrentTrip(): TripSummary? = synchronized(state) { currentTrip }

    override fun getTripHistoryProblem(): String? = tripHistoryProblem

    override fun getTripHistoryProblemKind(): com.aurocopilot.domain.analytics.TripHistoryProblem? = tripHistoryProblemKind

    // ------------------------------------------------------------------ observation

    override fun observeLatest(metricId: String): Flow<MetricValue.Success> =
        latestReadings
            .mapNotNull { readings -> readings[metricId] as? MetricValue.Success }
            .distinctUntilChanged()

    override fun observeLatestMetrics(metricIds: Set<String>): Flow<Map<String, MetricValue>> =
        latestReadings
            .map { readings -> readings.filterKeys { it in metricIds } }
            .distinctUntilChanged()

    override fun observeTrips(): Flow<TripSummary> = tripsFlow

    override fun close(): Unit = synchronized(state) {
        history.clear()
        errorHistory.clear()
        synchronized(trips) { trips.clear() }
        latestReadings.value = emptyMap()
        currentTrip = null
        pendingCompletion = null
        lastMovementAt = null
    }

    private data class HistoryEntry(val timestamp: Instant, val value: MetricValue.Success)
    private data class ErrorEntry(val timestamp: Instant, val value: MetricValue.Error)
    private data class SpeedSample(val timestamp: Instant, val value: Double)
}
