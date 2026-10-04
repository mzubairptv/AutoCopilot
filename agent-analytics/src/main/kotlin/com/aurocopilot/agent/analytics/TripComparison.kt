package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.analytics.TripSummary

/**
 * Deterministic trip-over-trip comparison (Phase 12).
 *
 * ## What this class is for
 *
 * "Your efficiency improved compared with your previous trip" is a claim about two recorded
 * numbers. Someone has to subtract them, decide what counts as better, and refuse to say it
 * when either side is missing. That job is code, not model, and this is the code.
 *
 * ## The rule that keeps it honest
 *
 * A delta exists only where BOTH trips carry the field. A missing side is not a zero, so it
 * produces no delta and no claim — a comparison that names a component the analytics layer
 * never measured is the fabrication the product brief forbids, wearing a comparison's
 * clothes.
 *
 * ## Thresholds are named, not tuned in prose
 *
 * A trip is not "the same" as another because the numbers happen to round alike; it is the
 * same because each delta is inside [SAME_THRESHOLD_FRACTION] of the comparison's own scale.
 * Below that the narration says "about the same", which is honest; above it, the direction is
 * stated with the figure that produced it.
 */
object TripComparison {

    /**
     * Two trips that differ by less than this fraction of the compared value count as
     * "about the same". 2% is tight enough that a real difference is still reported, and
     * loose enough that sensor jitter on a stop-start journey does not produce a claim.
     */
    const val SAME_THRESHOLD_FRACTION: Double = 0.02

    /**
     * A figure must change by more than this (in the metric's own units) before a direction
     * is claimed, which keeps a 0.4 km difference on a 3 km trip from being an "improvement".
     */
    val ABSOLUTE_FLOORS: Map<String, Double> = mapOf(
        COMPARISON_DISTANCE_KM to 0.1,
        COMPARISON_AVG_SPEED_KPH to 0.5,
        COMPARISON_MAX_SPEED_KPH to 0.5,
        COMPARISON_IDLE_SECONDS to 5.0,
        COMPARISON_DURATION_SECONDS to 10.0,
        COMPARISON_HARD_ACCELERATIONS to 0.5,
        COMPARISON_HARD_BRAKINGS to 0.5,
        COMPARISON_SCORE to 1.0,
    )

    const val COMPARISON_DISTANCE_KM = "trip.distanceKm"
    const val COMPARISON_DURATION_SECONDS = "trip.durationSeconds"
    const val COMPARISON_AVG_SPEED_KPH = "trip.avgSpeedKph"
    const val COMPARISON_MAX_SPEED_KPH = "trip.maxSpeedKph"
    const val COMPARISON_IDLE_SECONDS = "trip.idleSeconds"
    const val COMPARISON_HARD_ACCELERATIONS = "trip.hardAccelerationEvents"
    const val COMPARISON_HARD_BRAKINGS = "trip.hardBrakingEvents"
    const val COMPARISON_SCORE = "score.overall"

    /**
     * Which direction counts as an improvement, per figure. Absent = a change that is neither
     * good nor bad (distance is longer, not "better").
     */
    private val BETTER_IS: Map<String, Double> = mapOf(
        COMPARISON_AVG_SPEED_KPH to +1.0,
        COMPARISON_HARD_ACCELERATIONS to -1.0,
        COMPARISON_HARD_BRAKINGS to -1.0,
        COMPARISON_IDLE_SECONDS to -1.0,
        COMPARISON_SCORE to +1.0,
        COMPARISON_EFFICIENCY_L_PER_100KM to -1.0,
        // Lower is better for electric consumption too; without this entry an EV
        // efficiency improvement would be narrated as a NEUTRAL change.
        COMPARISON_EFFICIENCY_WH_PER_KM to -1.0,
    )

    const val COMPARISON_EFFICIENCY_L_PER_100KM = "efficiency.fuelLPer100Km"

    const val COMPARISON_EFFICIENCY_WH_PER_KM = "efficiency.energyWhPerKm"

    /** Every comparable figure, keyed the same way [AnalyticsFact.key] names it. */
    private fun figures(trip: TripSummary): Map<String, Double> = buildMap {
        trip.distanceKm?.let { put(COMPARISON_DISTANCE_KM, it) }
        trip.durationSeconds?.let { put(COMPARISON_DURATION_SECONDS, it.toDouble()) }
        trip.avgSpeedKph?.let { put(COMPARISON_AVG_SPEED_KPH, it) }
        trip.maxSpeedKph?.let { put(COMPARISON_MAX_SPEED_KPH, it) }
        trip.idleSeconds?.let { put(COMPARISON_IDLE_SECONDS, it.toDouble()) }
        trip.hardAccelerationEvents?.let { put(COMPARISON_HARD_ACCELERATIONS, it.toDouble()) }
        trip.hardBrakingEvents?.let { put(COMPARISON_HARD_BRAKINGS, it.toDouble()) }
        trip.drivingScore?.overall?.let { put(COMPARISON_SCORE, it) }
        trip.fuelConsumptionLPer100Km?.let { put(COMPARISON_EFFICIENCY_L_PER_100KM, it) }
        trip.energyConsumptionWhPerKm?.let { put(COMPARISON_EFFICIENCY_WH_PER_KM, it) }
    }

    /**
     * Compares [latest] against [previous].
     *
     * Returns an empty delta list — not a zero-filled one — when the two share no comparable
     * figure at all, so a caller narrating the result says nothing rather than saying
     * "nothing changed".
     */
    fun compare(latest: TripSummary, previous: TripSummary): TripComparisonResult {
        val latestFigures = figures(latest)
        val previousFigures = figures(previous)
        val shared = latestFigures.keys.intersect(previousFigures.keys)
        val deltas = shared.mapNotNull { key ->
            val a = previousFigures.getValue(key)
            val b = latestFigures.getValue(key)
            delta(key, previous = a, latest = b)
        }
        return TripComparisonResult(
            latest = latest,
            previous = previous,
            deltas = deltas.sortedBy { it.comparisonKey },
        )
    }

    /** One field's change between two trips, or null when it is inside the "same" band. */
    private fun delta(key: String, previous: Double, latest: Double): TripDelta? {
        val change = latest - previous
        val floor = ABSOLUTE_FLOORS[key] ?: 0.0
        if (kotlin.math.abs(change) <= floor) return null
        val relative = if (previous == 0.0) Double.POSITIVE_INFINITY else change / kotlin.math.abs(previous)
        val direction = when {
            kotlin.math.abs(relative) < SAME_THRESHOLD_FRACTION -> DeltaDirection.SAME
            BETTER_IS.containsKey(key) && change * BETTER_IS.getValue(key) > 0 -> DeltaDirection.BETTER
            BETTER_IS.containsKey(key) -> DeltaDirection.WORSE
            // A neutral figure (distance, duration): changed, but not better or worse.
            else -> DeltaDirection.NEUTRAL
        }
        return TripDelta(
            comparisonKey = key,
            previous = previous,
            latest = latest,
            change = change,
            direction = direction,
        )
    }
}

/** The result of one comparison. */
data class TripComparisonResult(
    val latest: TripSummary,
    val previous: TripSummary,
    /** Empty when the two trips share no comparable figure. */
    val deltas: List<TripDelta>,
) {
    val isEmpty: Boolean get() = deltas.isEmpty()
}

/** Which way a figure moved. Closed set — an unclassifiable change is a defect, not a fifth case. */
enum class DeltaDirection {
    /** Moved in the direction the metric treats as better. */
    BETTER,

    /** Moved the other way. */
    WORSE,

    /** Moved, but the metric has no better/worse sense (distance, duration). */
    NEUTRAL,

    /** Within the stated "same" band. */
    SAME,
}

/**
 * One field's change, carrying BOTH figures.
 *
 * The delta is never narrated alone: a driver who is told "idle time was higher" is owed the
 * two numbers it came from, and that is why [previous] and [latest] travel with every change.
 */
data class TripDelta(
    /** The same key [AnalyticsFact.key] uses, so the narration and the ledger agree. */
    val comparisonKey: String,
    val previous: Double,
    val latest: Double,
    val change: Double,
    val direction: DeltaDirection,
)