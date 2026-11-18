package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.TripSummary
import java.time.LocalDate
import java.time.ZoneId

/**
 * Trip-insights rung (ADR-142): the pure models behind the Trips charts. Every figure comes from the
 * recorded trips only, counts only the trips that carried it, and says how many did. Nothing here is
 * estimated: a day with no recorded trip is "no trip recorded", never "0 km driven" (the app may simply
 * not have been running), and a trip without a figure is a gap, never a zero.
 */

// ---------------------------------------------------------------------- distance per day

/** What one calendar day of the distance chart shows — three states, never conflated. */
enum class DayDistanceKind {
    /** No completed trip started that day. Not "0 km": the app may not have been running. */
    NO_TRIP,

    /** Trips were recorded that day, but none of them carried a distance. */
    NO_FIGURE,

    /** At least one trip that day carried a distance; [DayDistance.km] is their sum. */
    VALUE,
}

/**
 * One calendar day: its kind, the summed distance of the trips that carried one, how many trips
 * started that day, and how many of them carried a distance. [partial] is true when some trips that
 * day had no distance, so the bar is a floor, not the day's whole driving.
 */
data class DayDistance(
    val date: LocalDate,
    val kind: DayDistanceKind,
    val km: Double?,
    val trips: Int,
    val tripsWithDistance: Int,
) {
    val partial: Boolean get() = kind == DayDistanceKind.VALUE && tripsWithDistance < trips
}

/**
 * The last [days] calendar days ending [today] (oldest first), in [zone]. A completed trip belongs to
 * the day it STARTED; an open trip is never counted. A day with no trip is [DayDistanceKind.NO_TRIP].
 */
fun dailyDistance(
    trips: List<TripSummary>,
    today: LocalDate,
    zone: ZoneId,
    days: Int = DISTANCE_CHART_DAYS,
): List<DayDistance> {
    require(days >= 1) { "dailyDistance: days must be at least 1, was $days" }
    val byDay = trips.filter { !it.isInProgress }.groupBy { it.startTime.atZone(zone).toLocalDate() }
    return (days - 1 downTo 0).map { back ->
        val date = today.minusDays(back.toLong())
        val dayTrips = byDay[date].orEmpty()
        // A negative distance is not a distance: the trip counts as one without a figure (as in habitRates).
        val kms = dayTrips.mapNotNull { it.distanceKm?.takeIf { km -> km >= 0.0 } }
        when {
            dayTrips.isEmpty() -> DayDistance(date, DayDistanceKind.NO_TRIP, null, 0, 0)
            kms.isEmpty() -> DayDistance(date, DayDistanceKind.NO_FIGURE, null, dayTrips.size, 0)
            else -> DayDistance(date, DayDistanceKind.VALUE, kms.sum(), dayTrips.size, kms.size)
        }
    }
}

// ---------------------------------------------------------------------- moving vs idle

/**
 * Moving and idle time summed over the completed trips that carried BOTH a duration and an idle time.
 * A trip whose idle time exceeds its duration is inconsistent and left out (counted in [skipped]),
 * never clamped into a plausible-looking share.
 */
data class TimeSplit(
    val movingSeconds: Long,
    val idleSeconds: Long,
    val trips: Int,
    val ofTrips: Int,
    val skipped: Int,
) {
    val totalSeconds: Long get() = movingSeconds + idleSeconds

    /** Idle share in [0, 1]; null when the covered trips add up to no time at all. */
    val idleFraction: Double? get() = if (totalSeconds > 0) idleSeconds.toDouble() / totalSeconds else null
}

/** The split over the completed trips, or null when no completed trip carried both figures consistently. */
fun timeSplit(trips: List<TripSummary>): TimeSplit? {
    val done = trips.filter { !it.isInProgress }
    var moving = 0L
    var idle = 0L
    var covered = 0
    var skipped = 0
    done.forEach { t ->
        val duration = t.durationSeconds ?: return@forEach
        val idleSecs = t.idleSeconds ?: return@forEach
        if (duration < 0 || idleSecs < 0 || idleSecs > duration) {
            skipped++
            return@forEach
        }
        moving += duration - idleSecs
        idle += idleSecs
        covered++
    }
    if (covered == 0) return null
    return TimeSplit(moving, idle, covered, done.size, skipped)
}

// ---------------------------------------------------------------------- habits per 100 km

/**
 * Hard brakings and accelerations over the completed trips that carried a distance AND both event
 * counts. A rate per 100 km is offered only once [km] reaches [MIN_RATE_KM]: below that a single event
 * would read as an alarming rate drawn from a few hundred metres.
 */
data class HabitRates(
    val hardBrakings: Int,
    val hardAccelerations: Int,
    val km: Double,
    val trips: Int,
    val ofTrips: Int,
) {
    val enoughDistance: Boolean get() = km >= MIN_RATE_KM

    val brakingsPer100Km: Double? get() = if (enoughDistance) hardBrakings / km * 100.0 else null
    val accelerationsPer100Km: Double? get() = if (enoughDistance) hardAccelerations / km * 100.0 else null
}

/** The habits over the completed trips, or null when no completed trip carried all three figures. */
fun habitRates(trips: List<TripSummary>): HabitRates? {
    val done = trips.filter { !it.isInProgress }
    val covered = done.filter {
        val km = it.distanceKm
        km != null && km >= 0.0 && (it.hardBrakingEvents ?: -1) >= 0 && (it.hardAccelerationEvents ?: -1) >= 0
    }
    if (covered.isEmpty()) return null
    return HabitRates(
        hardBrakings = covered.sumOf { it.hardBrakingEvents!! },
        hardAccelerations = covered.sumOf { it.hardAccelerationEvents!! },
        km = covered.sumOf { it.distanceKm!! },
        trips = covered.size,
        ofTrips = done.size,
    )
}

// ---------------------------------------------------------------------- the trend line

/** One point of the trend line: a gap (no value) or a value at [fraction] of the axis height. */
data class TrendPoint(val index: Int, val fraction: Float?)

/**
 * The trend line's points over [axis]: a trip without the figure is a point with no fraction, and the
 * line breaks there — it is never drawn through a missing trip as if the value were known.
 */
fun trendPoints(values: List<Double?>, axis: AxisRange): List<TrendPoint> =
    values.mapIndexed { i, v -> TrendPoint(i, v?.let { yFraction(it, axis) }) }

/** The runs of consecutive known points: each run is drawn as one line; a gap starts a new run. */
fun trendRuns(points: List<TrendPoint>): List<List<TrendPoint>> {
    val runs = mutableListOf<List<TrendPoint>>()
    var current = mutableListOf<TrendPoint>()
    points.forEach { p ->
        if (p.fraction == null) {
            if (current.isNotEmpty()) runs += current
            current = mutableListOf()
        } else {
            current += p
        }
    }
    if (current.isNotEmpty()) runs += current
    return runs
}

/** The axis a trend is drawn on: a score on its fixed 0–100 scale, any other figure from zero to a nice maximum. */
fun trendAxis(metric: TripTrendMetric, values: List<Double?>): AxisRange {
    if (metric == TripTrendMetric.SCORE) return AxisRange(0.0, SCORE_AXIS_MAX, listOf(0.0, 25.0, 50.0, 75.0, 100.0))
    val max = values.filterNotNull().maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
    return niceAxis(0.0, max)
}

/** Days shown on the distance-per-day chart. */
const val DISTANCE_CHART_DAYS: Int = 7

/** The least distance, in km, before a per-100-km habit rate is shown. */
const val MIN_RATE_KM: Double = 10.0

private const val SCORE_AXIS_MAX: Double = 100.0
