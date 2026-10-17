package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsSource
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.VehicleRepository
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Presentation state for the analytics dashboard (post-Sprint-27 extension rung). One
 * object, several narrow [StateFlow]s: the dashboard collects each surface separately, so a
 * speed sample recomposes the speed card (and any charted series) — not the whole dashboard.
 *
 * The holder is the only place in this module that touches the analytics PORTS. Cards are
 * pure Compose functions over plain data, which is what keeps business logic out of
 * composables and the cards unit-testable without a vehicle.
 */
interface AnalyticsUiState {

    /** True once a repository/provider pair is bound. */
    val isAnalyticsActive: Boolean

    /** Metrics the provider discovered on the active vehicle. */
    val availableMetrics: List<MetricDescriptor>

    /** Latest reading (success / unavailable / error) for every discovered metric. */
    val latestReadings: StateFlow<Map<String, MetricValue>>

    /** Bounded live series for chartable metrics, fed by the same readings flow. */
    val series: StateFlow<Map<String, MetricSeries>>

    /** Rolling aggregates over the refresh window (refreshed on a timer, not per sample). */
    val aggregates: StateFlow<Map<String, MetricAggregates>>

    /** The movement-defined trip currently open, if any. */
    val currentTrip: StateFlow<TripSummary?>

    /** Completed trips, newest first (bounded). */
    val recentTrips: StateFlow<List<TripSummary>>

    /** Driving score of the most recent scored trip. */
    val latestScore: StateFlow<DrivingScore?>

    /** Persistence disclosure from the repository — null when history is healthy. */
    val tripHistoryProblem: StateFlow<String?>

    /** The closed kind of [tripHistoryProblem] the screen localises (default: none known). */
    val tripHistoryProblemKind: StateFlow<com.aurocopilot.domain.analytics.TripHistoryProblem?>
        get() = NO_TRIP_HISTORY_PROBLEM_KIND

    /** The adapter's driving-state answer (UNKNOWN is the restrictive default). */
    val drivingMode: StateFlow<UxMode>

    /** OBD-UI plan P1: the binding's DECLARED data origin (null = undeclared). Every value status
     * derives from it, so a simulated value is labelled on the card that shows it.
     */
    val dataOrigin: VehicleDataOrigin?

    /** OBD-UI plan P4: the latest diagnostics answer; null when the binding has no source. */
    val diagnostics: StateFlow<DiagnosticsReading?>

    /** The shell feeds the live driving mode here (single writer). */
    fun updateDrivingMode(mode: UxMode)

    /**
     * ADR-089: re-reads the trip list after trips were REMOVED (a retention sweep or the driver's
     * erase). The trip stream only announces new trips, so without this a pruned trip would stay
     * on screen — a stale figure presented as current history.
     */
    fun refreshTrips()

    /**
     * ACR-O1 (ADR-091): re-reads the diagnostics source's CURRENT answer (cheap — a source that
     * talks to hardware serves its last reading here). Called after a fresh OBD-II read so the codes
     * appear at once instead of on the next periodic refresh.
     */
    fun refreshDiagnostics()

    /** The battery level from the vehicle's EV telemetry (%). May be unavailable if the
     * vehicle does not expose EV_BATTERY_LEVEL.
     */
    val evBatteryLevel: StateFlow<MetricValue?>

    /** Whether the vehicle's charge port is connected. May be unavailable if the
     * vehicle does not expose EV_CHARGE_PORT_CONNECTED.
     */
    val evChargePortConnected: StateFlow<MetricValue?>

    /** The battery capacity from the vehicle's EV telemetry (Wh). May be unavailable if the
     * vehicle does not expose EV_BATTERY_CAPACITY.
     */
    val evBatteryCapacity: StateFlow<MetricValue?>

    /** The instantaneous charge rate from the vehicle's EV telemetry (%). May be unavailable
     * if the vehicle does not expose EV_INSTANTANEOUS_CHARGE_RATE.
     */
    val evInstantaneousChargeRate: StateFlow<MetricValue?>
}

/** Default holder over the analytics ports. All collection happens on [scope] (the shell
 * passes its UI scope); cancelling the scope stops every collector.
 */
class DefaultAnalyticsUiState(
    private val repository: VehicleRepository,
    private val provider: VehicleDataProvider,
    private val scope: CoroutineScope,
    override val dataOrigin: VehicleDataOrigin?,
    private val diagnosticsSource: DiagnosticsSource? = null,
    private val clock: () -> Instant = { Instant.now() },
) : AnalyticsUiState {

    private val _availableMetrics = MutableStateFlow(provider.getAvailableMetrics())
    override val availableMetrics: List<MetricDescriptor> get() = _availableMetrics.value

    private val _latestReadings = MutableStateFlow<Map<String, MetricValue>>(emptyMap())
    override val latestReadings: StateFlow<Map<String, MetricValue>> = _latestReadings

    private val _series = MutableStateFlow<Map<String, MetricSeries>>(emptyMap())
    override val series: StateFlow<Map<String, MetricSeries>> = _series

    private val _aggregates = MutableStateFlow<Map<String, MetricAggregates>>(emptyMap())
    override val aggregates: StateFlow<Map<String, MetricAggregates>> = _aggregates

    private val _currentTrip = MutableStateFlow<TripSummary?>(null)
    override val currentTrip: StateFlow<TripSummary?> = _currentTrip

    private val _recentTrips = MutableStateFlow<List<TripSummary>>(emptyList())
    override val recentTrips: StateFlow<List<TripSummary>> = _recentTrips

    private val _latestScore = MutableStateFlow<DrivingScore?>(null)
    override val latestScore: StateFlow<DrivingScore?> = _latestScore

    private val _tripHistoryProblem = MutableStateFlow<String?>(null)
    override val tripHistoryProblem: StateFlow<String?> = _tripHistoryProblem

    private val _tripHistoryProblemKind = MutableStateFlow<com.aurocopilot.domain.analytics.TripHistoryProblem?>(null)
    override val tripHistoryProblemKind: StateFlow<com.aurocopilot.domain.analytics.TripHistoryProblem?> = _tripHistoryProblemKind

    private val _drivingMode = MutableStateFlow(UxMode.UNKNOWN)
    override val drivingMode: StateFlow<UxMode> = _drivingMode

    private val _diagnostics = MutableStateFlow(diagnosticsSource?.readDiagnostics())
    override val diagnostics: StateFlow<DiagnosticsReading?> = _diagnostics

    private val _evBatteryLevel = MutableStateFlow<MetricValue?>(null)
    override val evBatteryLevel: StateFlow<MetricValue?> = _evBatteryLevel

    private val _evChargePortConnected = MutableStateFlow<MetricValue?>(null)
    override val evChargePortConnected: StateFlow<MetricValue?> = _evChargePortConnected

    private val _evBatteryCapacity = MutableStateFlow<MetricValue?>(null)
    override val evBatteryCapacity: StateFlow<MetricValue?> = _evBatteryCapacity

    private val _evInstantaneousChargeRate = MutableStateFlow<MetricValue?>(null)
    override val evInstantaneousChargeRate: StateFlow<MetricValue?> = _evInstantaneousChargeRate

    override val isAnalyticsActive: Boolean = true

    init {
        val metricIds = _availableMetrics.value.map { it.id }.toSet()

        // Seed from what the repository already holds (a rebind or a restored process).
        val seeded = metricIds
            .mapNotNull { id -> repository.getLatestOrError(id)?.let { id to it } }
            .toMap()
        if (seeded.isNotEmpty()) _latestReadings.value = seeded

        // Seed EV telemetry if the vehicle exposes it (EV telemetry rung 3, ADR-085).
        // The EV metrics are ordinary metrics to the repository, so they ride the same
        // observation path; a vehicle that does not expose them simply never reports them
        // here, and the StateFlows stay null — the honest absence, never a default.
        val evMetricIds = setOf(
            MetricIds.EV_BATTERY_LEVEL,
            MetricIds.EV_CHARGE_PORT_CONNECTED,
            MetricIds.EV_BATTERY_CAPACITY,
            MetricIds.EV_INSTANTANEOUS_CHARGE_RATE
        )
        if (evMetricIds.isNotEmpty() && metricIds.isNotEmpty()) {
            // Merge EV metric IDs with regular metric IDs for observation
            val allMetricIds = metricIds + evMetricIds
            scope.launch {
                repository.observeLatestMetrics(allMetricIds).collect { readings ->
                    _evBatteryLevel.value = readings[MetricIds.EV_BATTERY_LEVEL]
                    _evChargePortConnected.value = readings[MetricIds.EV_CHARGE_PORT_CONNECTED]
                    _evBatteryCapacity.value = readings[MetricIds.EV_BATTERY_CAPACITY]
                    _evInstantaneousChargeRate.value = readings[MetricIds.EV_INSTANTANEOUS_CHARGE_RATE]
                }
            }
        }

        // The EV telemetry the diagnostics source may already carry (ADR-085's typed read):
        // seed from it once, exactly what the source stated — never fabricated.
        diagnosticsSource?.let { source ->
            when (val initialReading = source.readDiagnostics()) {
                is DiagnosticsReading.EvTelemetry -> {
                    _evBatteryLevel.value = initialReading.batteryLevel
                    _evChargePortConnected.value = initialReading.chargePortConnected
                    _evBatteryCapacity.value = initialReading.batteryCapacity
                    _evInstantaneousChargeRate.value = initialReading.instantaneousChargeRate
                }
                else -> Unit
            }
        }

        refreshTrips()

        if (metricIds.isNotEmpty()) {
            scope.launch {
                repository.observeLatestMetrics(metricIds).collect { readings ->
                    _latestReadings.value = readings
                    appendSeries(readings)
                }
            }
        }

        scope.launch {
            repository.observeTrips().collect { trip ->
                if (trip.isInProgress) {
                    _currentTrip.value = trip
                } else {
                    _currentTrip.value = null
                    val updated = (listOf(trip) + _recentTrips.value)
                        .distinctBy { it.tripId }
                        .sortedByDescending { it.startTime }
                        .take(TRIP_LIMIT)
                    _recentTrips.value = updated
                    trip.drivingScore?.let { _latestScore.value = it }
                    _tripHistoryProblem.value = repository.getTripHistoryProblem()
                    _tripHistoryProblemKind.value = repository.getTripHistoryProblemKind()
                }
            }
        }

        scope.launch {
            while (true) {
                delay(AGGREGATE_REFRESH_MS)
                refreshAggregates()
                _tripHistoryProblem.value = repository.getTripHistoryProblem()
                _tripHistoryProblemKind.value = repository.getTripHistoryProblemKind()
                diagnosticsSource?.let { _diagnostics.value = it.readDiagnostics() }
            }
        }
    }

    override fun refreshDiagnostics() {
        _diagnostics.value = diagnosticsSource?.readDiagnostics()
    }

    override fun refreshTrips() {
        val completed = repository.getTrips(Instant.EPOCH, clock()).filter { !it.isInProgress }
        _recentTrips.value = completed.take(TRIP_LIMIT)
        _currentTrip.value = repository.getCurrentTrip()
        // The latest score is the newest SURVIVING scored trip — never one that was just removed.
        _latestScore.value = completed.firstOrNull { it.drivingScore != null }?.drivingScore
        _tripHistoryProblem.value = repository.getTripHistoryProblem()
        _tripHistoryProblemKind.value = repository.getTripHistoryProblemKind()
    }

    override fun updateDrivingMode(mode: UxMode) {
        _drivingMode.value = mode
    }

    /** Append numeric readings to the bounded live series. Only metrics discovered from the
     * VEHICLE are charted (derived metrics are displayed as trip/insight values, not
     * sparklines), and the cap drops the OLDEST points so a long drive cannot grow memory
     * without bound.
     */
    private fun appendSeries(readings: Map<String, MetricValue>) {
        if (readings.isEmpty()) return
        val current = _series.value.toMutableMap()
        for ((metricId, reading) in readings) {
            val success = reading as? MetricValue.Success ?: continue
            val number = (success.value as? Value.NumberValue)?.v ?: continue
            val descriptor = _availableMetrics.value.firstOrNull { it.id == metricId } ?: continue
            val previous = current[metricId] ?: MetricSeries(metricId, descriptor.unit, emptyList())
            val points = previous.points + MetricPoint(success.timestamp.toEpochMilli(), number)
            current[metricId] = previous.copy(
                points = if (points.size > MAX_SERIES_POINTS) {
                    points.takeLast(MAX_SERIES_POINTS)
                } else points,
            )
        }
        _series.value = current
    }

    /** Rolling aggregates for trend arrows; reads the bounded history, never the network. */
    private fun refreshAggregates() {
        val now = clock()
        val windowStart = now.minus(AGGREGATE_WINDOW)
        _aggregates.value = _availableMetrics.value
            .mapNotNull { descriptor ->
                repository.getAggregates(descriptor.id, windowStart, now)
                    ?.let { descriptor.id to it }
            }
            .toMap()
    }

    private companion object {
        /** Completed trips kept for the dashboard's trip list. */
        const val TRIP_LIMIT: Int = 20

        /** Live series bound per metric (~10 minutes at 1 Hz). */
        const val MAX_SERIES_POINTS: Int = 600

        /** Aggregate/insight refresh period — deliberately NOT per telemetry sample. */
        const val AGGREGATE_REFRESH_MS: Long = 30_000

        /** Window the aggregates cover (matches the repository's default window). */
        val AGGREGATE_WINDOW: Duration = Duration.ofMinutes(5)
    }
}

private val NO_TRIP_HISTORY_PROBLEM_KIND: StateFlow<com.aurocopilot.domain.analytics.TripHistoryProblem?> = MutableStateFlow(null)