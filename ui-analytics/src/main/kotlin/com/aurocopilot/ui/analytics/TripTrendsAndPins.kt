package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.DashboardPreferences
import com.aurocopilot.domain.analytics.DashboardPreferencesStore
import com.aurocopilot.domain.analytics.TripSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Trip-trends and favourites rung: the pure trend model over recorded trips, and the single writer of
 * the driver's pinned signals.
 */

/** The closed set of per-trip figures the trend chart can plot. */
enum class TripTrendMetric {
    SCORE,
    DISTANCE,
    FUEL_EFFICIENCY,
    ENERGY_EFFICIENCY,
}

/**
 * One metric across the most recent completed trips, OLDEST first. A trip without the figure is a
 * null slot — drawn as a gap, never as a zero.
 */
data class TripTrend(val metric: TripTrendMetric, val values: List<Double?>) {
    val withValue: Int get() = values.count { it != null }
}

/** The last [maxTrips] completed trips' values for [metric], oldest first; a trip without that figure is a null gap, never a zero. */
fun tripTrend(trips: List<TripSummary>, metric: TripTrendMetric, maxTrips: Int = MAX_TREND_TRIPS): TripTrend {
    val recent = trips.filter { !it.isInProgress }.sortedBy { it.startTime }.takeLast(maxTrips)
    return TripTrend(metric, recent.map { it.valueFor(metric) })
}

private fun TripSummary.valueFor(metric: TripTrendMetric): Double? = when (metric) {
    TripTrendMetric.SCORE -> drivingScore?.overall
    TripTrendMetric.DISTANCE -> distanceKm
    TripTrendMetric.FUEL_EFFICIENCY -> fuelConsumptionLPer100Km
    TripTrendMetric.ENERGY_EFFICIENCY -> energyConsumptionWhPerKm
}

/**
 * The metrics worth offering: score and distance always (their empty state is meaningful), the
 * efficiencies only when at least one recorded trip has the figure — a vehicle that exposes no
 * consumption signal is never offered an empty efficiency chart.
 */
fun offeredTrendMetrics(trips: List<TripSummary>): List<TripTrendMetric> = TripTrendMetric.entries.filter { metric ->
    metric == TripTrendMetric.SCORE || metric == TripTrendMetric.DISTANCE || tripTrend(trips, metric).withValue > 0
}

/** The label shown for each trip-trend metric. */
fun trendMetricLabelRes(metric: TripTrendMetric): Int = when (metric) {
    TripTrendMetric.SCORE -> R.string.analytics_trend_score
    TripTrendMetric.DISTANCE -> R.string.analytics_trend_distance
    TripTrendMetric.FUEL_EFFICIENCY -> R.string.analytics_trend_fuel
    TripTrendMetric.ENERGY_EFFICIENCY -> R.string.analytics_trend_energy
}

/** The unit resource printed with a trend value (null = dimensionless score). Localised, never a literal. */
fun trendUnitRes(metric: TripTrendMetric): Int? = when (metric) {
    TripTrendMetric.SCORE -> null
    TripTrendMetric.DISTANCE -> R.string.analytics_unit_km
    TripTrendMetric.FUEL_EFFICIENCY -> R.string.analytics_unit_l_per_100km
    TripTrendMetric.ENERGY_EFFICIENCY -> R.string.analytics_unit_wh_per_km
}

/** One drawn slot of the trend chart. Pure geometry, so zero-vs-gap is tested on the JVM. */
data class TrendBar(val kind: TrendBarKind, val heightFraction: Float)

/** A gap (no value), a real zero, or a value bar — three distinct marks, never conflated. */
enum class TrendBarKind { GAP, ZERO, VALUE }

/** The chart's bars: heights as a fraction of the tallest value; a gap and a zero have no height. */
fun trendBars(values: List<Double?>): List<TrendBar> {
    val max = values.filterNotNull().maxOrNull()
    return values.map { v ->
        when {
            v == null -> TrendBar(TrendBarKind.GAP, 0f)
            v <= 0.0 || max == null || max <= 0.0 -> TrendBar(TrendBarKind.ZERO, 0f)
            else -> TrendBar(TrendBarKind.VALUE, (v / max).toFloat().coerceAtMost(1f))
        }
    }
}

const val MAX_TREND_TRIPS: Int = 12

/**
 * The single writer of the driver's pinned signals: persist, then publish. A save that throws leaves
 * the pins unchanged and states the failure; a pin beyond [DashboardPreferences.MAX_PINS] is refused
 * and stated, never silently dropped.
 */
class PinnedSignalsController(private val store: DashboardPreferencesStore) {
    private val _pins: MutableStateFlow<DashboardPreferences>
    private val _problem: MutableStateFlow<PinProblem?>

    init {
        val loaded = store.load()
        _pins = MutableStateFlow(loaded.preferences)
        _problem = MutableStateFlow(loaded.kind?.let { PinProblem.Load(it) })
    }

    val pins: StateFlow<DashboardPreferences> get() = _pins
    val problem: StateFlow<PinProblem?> get() = _problem

    fun isPinned(metricId: String): Boolean = metricId in _pins.value.pinnedMetricIds

    fun toggle(metricId: String): Boolean {
        val next = _pins.value.toggled(metricId) ?: run {
            _problem.value = PinProblem.TooMany
            return false
        }
        return try {
            store.save(next)
            _pins.value = next
            // The file now holds a good pin list (a rejected original was kept aside by the store), so
            // an earlier load problem no longer describes it.
            _problem.value = null
            true
        } catch (e: Exception) {
            _problem.value = PinProblem.SaveFailed(e.javaClass.simpleName)
            false
        }
    }
}

/** What went wrong with the pins, as a closed set the surface localises. */
sealed interface PinProblem {
    data object TooMany : PinProblem
    data class SaveFailed(val cause: String) : PinProblem
    data class Load(val kind: com.aurocopilot.domain.analytics.StoreProblem) : PinProblem
}

/**
 * Where the driver's stores (service schedule, pins) are written from the UI: OFF the main thread,
 * one write at a time so saves keep their order. A CompositionLocal so the host tests can run the
 * writes inline; production composition uses the default.
 */
val LocalStoreDispatcher = androidx.compose.runtime.staticCompositionLocalOf<kotlinx.coroutines.CoroutineDispatcher> { StoreDispatcher }

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
val StoreDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
