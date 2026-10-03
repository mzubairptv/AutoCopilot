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
 * mutation happens on the caller's coroutine context (the telemetry collector collects on
 * one dispatcher; tests are sequential).
 *
 * Trip definition (this platform exposes no ignition signal): a trip STARTS on the first
 * speed sample above [VehicleRepositoryConfig.startSpeedMps], and ENDS after the vehicle has
 * stayed at or below that speed for [VehicleRepositoryConfig.endHoldDuration] (or when the
 * trip exceeds [VehicleRepositoryConfig.maxTripDuration]). The end timestamp is the last
 * MOVEMENT moment, not the moment the hold elapsed — a parked car does not lengthen a trip.
 * Trips shorter than [VehicleRepositoryConfig.minTripDuration] are discarded, not saved.
 */
class InMemoryVehicleRepository(
    private val config: VehicleRepositoryConfig = VehicleRepositoryConfig(),
    private val clock: () -> Instant = { Instant.now() },
    private val analyticsEngine: AnalyticsEngine? = null,
    private val tripHistoryStore: TripHistoryStore? = null,
) : VehicleRepository {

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

    init {
        tripHistoryStore?.let { store ->
            val result = store.load()
            trips.addAll(result.trips.sortedByDescending { it.startTime })
            tripHistoryProblem = result.problem
        }
    }

    override fun recordSnapshot(snapshot: TelemetrySnapshot) {
        // 1. Record raw readings first, so trip finalization and derived computation see the
        //    sample that just arrived.
        snapshot.metrics.forEach { (metricId, reading) ->
            recordMetric(metricId, reading, reading.timestamp)
        }
        snapshot.errors.forEach { (metricId, error) -> recordError(metricId, error) }

        // 2. Trip transitions from the movement signal.
        val speed = snapshot.metrics[config.speedMetricId]?.let { speedSample(it) }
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

        trips.add(0, finalized)
        while (trips.size > config.maxStoredTrips) trips.removeAt(trips.size - 1)
        tripsFlow.tryEmit(finalized)
        persistTrips()
    }

    private fun persistTrips() {
        val store = tripHistoryStore ?: return
        try {
            store.save(trips.sortedBy { it.startTime })
            tripHistoryProblem = null
        } catch (e: Exception) {
            // Disclosed, never swallowed: the trip happened; its persistence did not.
            tripHistoryProblem = "completed trips could not be saved: ${e.message}"
        }
    }

    private fun speedSample(reading: MetricValue.Success): SpeedSample? {
        val speed = (reading.value as? Value.NumberValue)?.v ?: return null
        return SpeedSample(timestamp = reading.timestamp, value = speed)
    }

    // ------------------------------------------------------------------ queries

    override fun getLatest(metricId: String): MetricValue.Success? =
        history[metricId]?.firstOrNull()?.value

    override fun getLatestOrError(metricId: String): MetricValue? = latestReadings.value[metricId]

    override fun getHistory(
        metricId: String,
        start: Instant,
        end: Instant,
        limit: Int,
    ): List<MetricValue.Success> =
        history[metricId]
            ?.filter { it.timestamp >= start && it.timestamp <= end }
            ?.map { it.value }
            ?.take(limit)
            ?: emptyList()

    override fun getAggregates(
        metricId: String,
        start: Instant,
        end: Instant,
    ): MetricAggregates? {
        val values = history[metricId]
            ?.filter { it.timestamp >= start && it.timestamp <= end }
            ?.mapNotNull { (it.value.value as? Value.NumberValue)?.v }
            ?: emptyList()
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
    ): List<MetricValue.Error> =
        errorHistory[metricId]
            ?.filter { it.timestamp >= start && it.timestamp <= end }
            ?.map { it.value }
            ?: emptyList()

    override fun getTrips(start: Instant, end: Instant): List<TripSummary> {
        val all = buildList {
            currentTrip?.let { add(it) }
            addAll(trips)
        }
        return all
            .filter { it.startTime >= start && it.startTime <= end }
            .sortedByDescending { it.startTime }
    }

    override fun getTrip(tripId: UUID): TripSummary? =
        trips.firstOrNull { it.tripId == tripId } ?: currentTrip?.takeIf { it.tripId == tripId }

    override fun getCurrentTrip(): TripSummary? = currentTrip

    override fun getTripHistoryProblem(): String? = tripHistoryProblem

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

    override fun close() {
        history.clear()
        errorHistory.clear()
        trips.clear()
        latestReadings.value = emptyMap()
        currentTrip = null
        pendingCompletion = null
        lastMovementAt = null
    }

    private data class HistoryEntry(val timestamp: Instant, val value: MetricValue.Success)
    private data class ErrorEntry(val timestamp: Instant, val value: MetricValue.Error)
    private data class SpeedSample(val timestamp: Instant, val value: Double)
}
