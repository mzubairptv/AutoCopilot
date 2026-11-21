package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricDescriptor

/**
 * Driving-patterns rung (ADR-146): two charts from the recorded readings the app holds, as pure functions.
 *
 * - **Engine speed against road speed**: each speed reading paired with the RPM reading closest in time,
 *   only when the two are within [PAIR_TOLERANCE_MS]. The dots show how engine speed relates to road speed;
 *   no gear is inferred, and a reading without a partner is counted, never filled in.
 * - **One rule for a negative speed** (guardian F2): AAOS reports reverse as a negative speed. A reading at
 *   or below [-REVERSE_FROM_KMH] is reverse — left out of BOTH charts and counted; a smaller negative is
 *   sensor noise around standing still and counts as 0 km/h in both.
 * - **Time at each speed**: the session's time in closed speed bands, each reading weighted by the time to
 *   the next one, capped at [MAX_READING_WEIGHT_MS] so a gap in the recording is never stretched into
 *   minutes of driving.
 */

/** One paired reading, in display units (km/h, rpm). */
data class SpeedRpmPoint(val speedKmh: Double, val rpm: Double)

/** The pairs, how many speed readings found no RPM reading close enough, and how many were reverse. */
data class SpeedRpmPairs(val points: List<SpeedRpmPoint>, val unpaired: Int, val reverse: Int = 0)

/** A speed in km/h under the one negative-speed rule: null for reverse, 0 for noise just below zero. */
internal fun forwardKmh(kmh: Double): Double? = when {
    kmh <= -REVERSE_FROM_KMH -> null
    kmh < 0.0 -> 0.0
    else -> kmh
}

/**
 * Pairs [speed] with [rpm] by time: for each speed reading, the RPM reading nearest in time, if within
 * [toleranceMs]. Values are converted to display units through the same [displayNumber] the plotter uses.
 */
fun pairSpeedWithRpm(
    speed: MetricSeries?,
    rpm: MetricSeries?,
    speedDescriptor: MetricDescriptor,
    rpmDescriptor: MetricDescriptor,
    toleranceMs: Long = PAIR_TOLERANCE_MS,
): SpeedRpmPairs {
    val speeds = speed?.points?.filter { it.value.isFinite() }.orEmpty().sortedBy { it.timestampEpochMs }
    val rpms = rpm?.points?.filter { it.value.isFinite() }.orEmpty().sortedBy { it.timestampEpochMs }
    if (speeds.isEmpty()) return SpeedRpmPairs(emptyList(), 0)
    if (rpms.isEmpty()) return SpeedRpmPairs(emptyList(), speeds.distinctBy { it.timestampEpochMs }.size)
    val points = mutableListOf<SpeedRpmPoint>()
    var unpaired = 0
    var reverse = 0
    var j = 0
    for (s in speeds.distinctBy { it.timestampEpochMs }) {
        val kmh = forwardKmh(displayNumber(s.value, speedDescriptor.unit).value)
        if (kmh == null) {
            reverse++
            continue
        }
        while (j + 1 < rpms.size && rpms[j + 1].timestampEpochMs <= s.timestampEpochMs) j++
        val candidates = listOfNotNull(rpms.getOrNull(j), rpms.getOrNull(j + 1))
        val nearest = candidates.minByOrNull { kotlin.math.abs(it.timestampEpochMs - s.timestampEpochMs) }
        if (nearest == null || kotlin.math.abs(nearest.timestampEpochMs - s.timestampEpochMs) > toleranceMs) {
            unpaired++
        } else {
            points += SpeedRpmPoint(speedKmh = kmh, rpm = displayNumber(nearest.value, rpmDescriptor.unit).value)
        }
    }
    return SpeedRpmPairs(points, unpaired, reverse)
}

/** A closed speed band, in km/h: [fromKmh, toKmh), the last open-ended. */
enum class SpeedBand(val fromKmh: Double, val toKmh: Double?) {
    STOPPED(0.0, 1.0),
    TO_20(1.0, 20.0),
    TO_40(20.0, 40.0),
    TO_60(40.0, 60.0),
    TO_80(60.0, 80.0),
    TO_100(80.0, 100.0),
    OVER_100(100.0, null),
    ;

    fun contains(kmh: Double): Boolean = kmh >= fromKmh && (toKmh == null || kmh < toKmh)
}

/**
 * Time spent in each band, the total the shares are of, and the span of readings it was taken from (guardian
 * F1: the app holds only its most recent readings, so the chart states the span, never "the session").
 */
data class SpeedBandTime(
    val millisByBand: Map<SpeedBand, Long>,
    val totalMillis: Long,
    val fromMs: Long = 0,
    val toMs: Long = 0,
    val reverseMillis: Long = 0,
) {
    /** How long a span of readings the chart covers, oldest to newest. */
    val spanMillis: Long get() = toMs - fromMs

    fun share(band: SpeedBand): Double = if (totalMillis > 0) (millisByBand[band] ?: 0L).toDouble() / totalMillis else 0.0
}

/**
 * The session's time in each [SpeedBand]: a reading counts for the time until the next reading, at most
 * [maxWeightMs]; the newest reading counts for nothing (its duration is not known yet). Null with fewer
 * than two distinct, finite readings — one reading is not a duration.
 */
fun speedBandTime(speed: MetricSeries?, speedDescriptor: MetricDescriptor, maxWeightMs: Long = MAX_READING_WEIGHT_MS): SpeedBandTime? {
    val readings = speed?.points
        ?.filter { it.value.isFinite() }
        ?.sortedBy { it.timestampEpochMs }
        ?.distinctBy { it.timestampEpochMs }
        .orEmpty()
    if (readings.size < 2) return null
    val totals = SpeedBand.entries.associateWith { 0L }.toMutableMap()
    var reverse = 0L
    readings.zipWithNext().forEach { (a, b) ->
        val weight = minOf(b.timestampEpochMs - a.timestampEpochMs, maxWeightMs)
        val kmh = forwardKmh(displayNumber(a.value, speedDescriptor.unit).value)
        if (kmh == null) {
            reverse += weight
            return@forEach
        }
        val band = SpeedBand.entries.first { it.contains(kmh) }
        totals[band] = totals.getValue(band) + weight
    }
    val total = totals.values.sum()
    return if (total > 0) {
        SpeedBandTime(totals, total, readings.first().timestampEpochMs, readings.last().timestampEpochMs, reverse)
    } else {
        null
    }
}

/** How close in time an RPM reading must be to pair with a speed reading. */
const val PAIR_TOLERANCE_MS: Long = 1_500

/** The most time one reading may stand for, so a recording gap is not counted as driving. */
const val MAX_READING_WEIGHT_MS: Long = 5_000

/** A speed at or below minus this, in km/h, is reverse; a smaller negative is noise around standing still. */
const val REVERSE_FROM_KMH: Double = 1.0
