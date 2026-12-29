package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Pure presentation transforms for the analytics dashboard. Deliberately free of Compose
 * and Android types so every formula and conversion here is unit-testable on the JVM — the
 * chart cards only draw what these functions return.
 */

/** One point of a live metric series (epoch millis, raw value). */
data class MetricPoint(val timestampEpochMs: Long, val value: Double)

/** A bounded live series for one metric, in the metric's SOURCE unit. */
data class MetricSeries(
    val metricId: String,
    val unit: String?,
    val points: List<MetricPoint>,
)

/** Direction arrow shown next to a current value, derived from the rolling aggregates. */
enum class TrendDirection { UP, DOWN, STABLE }

/** Coarse relative-time buckets for the "updated …" line; wording lives in resources. */
enum class RelativeUnit { JUST_NOW, SECONDS, MINUTES, HOURS, DAYS }

/** A relative-time statement: [amount] is meaningful for every unit except JUST_NOW. */
data class RelativeUpdate(val unit: RelativeUnit, val amount: Long)

/** How good a driving score is — thresholds are stated here, not tuned in the UI. */
enum class ScoreBand { EXCELLENT, GOOD, FAIR, POOR }

/** A number converted into the unit the dashboard displays it in. */
data class DisplayNumber(val value: Double, val unit: String?)

/**
 * Conversions from the source unit the vehicle layer delivers to the unit the dashboard
 * shows. Only conversions that a REAL source needs are listed: AAOS `PERF_VEHICLE_SPEED`
 * delivers m/s, the dashboard shows km/h (m/s → km/h × 3.6). A unit with no conversion is
 * passed through untouched — never silently reinterpreted.
 */
fun displayNumber(raw: Double, sourceUnit: String?): DisplayNumber = when (sourceUnit) {
    "m/s" -> DisplayNumber(raw * MPS_TO_KPH, "km/h")
    // Fuel/range/oil rung: AOSP RANGE_REMAINING is metres; a range is read in km.
    "m" -> DisplayNumber(raw / 1000.0, "km")
    // ADR-094: AOSP energy and charge-rate units, read at a human scale.
    "Wh" -> DisplayNumber(raw / 1000.0, "kWh")
    "mW" -> DisplayNumber(raw / 1_000_000.0, "kW")
    else -> DisplayNumber(raw, sourceUnit)
}

/** The display unit for a source unit (the unit half of [displayNumber], without a value). */
fun displayUnit(sourceUnit: String?): String? = when (sourceUnit) {
    "m/s" -> "km/h"
    "m" -> "km"
    "Wh" -> "kWh"
    "mW" -> "kW"
    else -> sourceUnit
}

/** m/s → km/h, named so the tests that pin the conversion read the same way. */
const val MPS_TO_KPH: Double = 3.6

/**
 * The unit a metric bound to an ENUM-CODED vehicle property carries. A code is not a
 * quantity: it is never charted, averaged or given a trend arrow, only labelled.
 */
const val ENUM_CODE_UNIT: String = "code"

/**
 * Closed decode table for AAOS `GEAR_SELECTION` (AOSP `VehicleGear`), which travels the VHAL
 * as an integer code.
 *
 * ADR-097: the values are the platform's own `android.car.VehicleGear` (API-35 jar): NEUTRAL 1,
 * REVERSE 2, PARK 4, DRIVE 8, FIRST 16 … NINTH 4096. Until ADR-097 this table was shifted one bit
 * (N 2, R 4, P 8, D 16 …), taken from the "[2, 4, 8, 16, 32, 64]" supported-values list the
 * 2026-10-03 pass attributed to the gear — which was IMPACT_DETECTED's impact-location flags
 * (ADR-094). On a real car PARK displayed "R" and DRIVE displayed "P". A code that is not in the
 * table must still not become a gear (aaos-monitor coerces unknowns to Drive; that stays rejected).
 *
 * Lookup returns null for anything else — the caller renders "unrecognised code N". That is
 * the whole point: an open enum here would be a fabrication wearing a label.
 */
object GearLabels {

    /** AOSP `VehicleGear` codes — the platform jar's values (ADR-097). */
    const val NEUTRAL: Long = 1
    const val REVERSE: Long = 2
    const val PARK: Long = 4
    const val DRIVE: Long = 8
    const val FIRST: Long = 16
    const val SECOND: Long = 32
    const val THIRD: Long = 64
    const val FOURTH: Long = 128
    const val FIFTH: Long = 256
    const val SIXTH: Long = 512
    const val SEVENTH: Long = 1024
    const val EIGHTH: Long = 2048
    const val NINTH: Long = 4096

    private val LABELS: Map<Long, String> = mapOf(
        NEUTRAL to "N",
        REVERSE to "R",
        PARK to "P",
        DRIVE to "D",
        FIRST to "1st",
        SECOND to "2nd",
        THIRD to "3rd",
        FOURTH to "4th",
        FIFTH to "5th",
        SIXTH to "6th",
        SEVENTH to "7th",
        EIGHTH to "8th",
        NINTH to "9th",
    )

    /** Every code this table knows — the completeness test asserts against exactly this set. */
    val knownCodes: Set<Long> get() = LABELS.keys

    /** The label for [code], or null when the code is not a gear this platform knows. */
    fun labelFor(code: Double): String? =
        // A non-integer or NaN is not a gear code (audit DC-3) and is never truncated into one.
        if (code.isNaN() || code % 1.0 != 0.0) null else LABELS[code.toLong()]
}

/**
 * Display rounding: integral data types print whole numbers; floats keep one decimal, or
 * two below 1 (small units) and none at/above 100 (kilometre-scale values). Deterministic
 * and locale-independent (dot decimal separator) — the vehicle surface is not a document.
 */
fun formatNumber(value: Double, dataType: MetricDataType): String = when {
    dataType == MetricDataType.INT -> value.roundToLongString()
    abs(value) >= 100.0 -> value.roundToLongString()
    abs(value) >= 1.0 -> (kotlin.math.round(value * 10.0) / 10.0).stripTrailingZero()
    else -> (kotlin.math.round(value * 100.0) / 100.0).stripTrailingZero()
}

/** Five digits and more are grouped (62,400), as on a car's own odometer read-out; "3000" rpm stays as it is. */
private fun Double.roundToLongString(): String {
    val whole = kotlin.math.round(this).toLong()
    return if (abs(whole) >= 10_000) String.format(java.util.Locale.ROOT, "%,d", whole) else whole.toString()
}

private fun Double.stripTrailingZero(): String {
    val text = this.toString()
    return if (text.endsWith(".0")) text.dropLast(2) else text
}

/**
 * Trend from the rolling aggregates: UP/DOWN when the current value differs from the window
 * average by more than 10% of the window's range, STABLE otherwise; null without numeric
 * history (no invented arrow).
 */
fun displayTrend(current: Double, aggregate: MetricAggregates?): TrendDirection? {
    if (aggregate == null) return null
    val threshold = (aggregate.max - aggregate.min) * TREND_RANGE_FRACTION
    if (threshold <= 0.0) return TrendDirection.STABLE
    val delta = current - aggregate.avg
    return when {
        delta > threshold -> TrendDirection.UP
        delta < -threshold -> TrendDirection.DOWN
        else -> TrendDirection.STABLE
    }
}

private const val TREND_RANGE_FRACTION: Double = 0.1

/**
 * Relative-time bucket for a timestamp: < 10 s is JUST_NOW, < 60 s SECONDS, < 60 min
 * MINUTES, < 24 h HOURS, otherwise DAYS. Negative deltas (clock skew) read as JUST_NOW.
 */
fun relativeUpdate(timestamp: Instant, now: Instant): RelativeUpdate {
    val seconds = Duration.between(timestamp, now).seconds
    return when {
        seconds < 10 -> RelativeUpdate(RelativeUnit.JUST_NOW, 0)
        seconds < 60 -> RelativeUpdate(RelativeUnit.SECONDS, seconds)
        seconds < 3600 -> RelativeUpdate(RelativeUnit.MINUTES, seconds / 60)
        seconds < 86_400 -> RelativeUpdate(RelativeUnit.HOURS, seconds / 3600)
        else -> RelativeUpdate(RelativeUnit.DAYS, seconds / 86_400)
    }
}

/** A live reading older than this is presented as stale. */
val STALE_AFTER: Duration = Duration.ofMinutes(5)

/** Whether a reading's timestamp is old enough to be flagged stale. */
fun isStale(timestamp: Instant, now: Instant): Boolean =
    Duration.between(timestamp, now) >= STALE_AFTER

/**
 * Uniform downsampling for drawing: keeps every stride-th point plus the LAST point (the
 * current value must never be dropped), so a chart canvas receives at most [maxPoints]
 * points regardless of the recorded series length.
 */
fun downsample(points: List<MetricPoint>, maxPoints: Int): List<MetricPoint> {
    require(maxPoints >= 2) { "downsample needs at least 2 points, was: $maxPoints" }
    if (points.size <= maxPoints) return points
    val stride = (points.size + maxPoints - 1) / maxPoints
    val sampled = points.filterIndexed { index, _ -> index % stride == 0 }
    val last = points.last()
    return if (sampled.lastOrNull() != last) sampled + last else sampled
}

/** Score bands, stated once: ≥85 EXCELLENT, ≥70 GOOD, ≥50 FAIR, below POOR. */
fun scoreBand(score: Double): ScoreBand = when {
    score >= SCORE_BAND_EXCELLENT_FROM -> ScoreBand.EXCELLENT
    score >= SCORE_BAND_GOOD_FROM -> ScoreBand.GOOD
    score >= SCORE_BAND_FAIR_FROM -> ScoreBand.FAIR
    else -> ScoreBand.POOR
}

/**
 * Metrics whose numeric history is worth a sparkline (vehicle-sourced numeric metrics).
 *
 * An ENUM-CODED metric is INT but is NOT a quantity: charting gear selection would draw a
 * meaningless slope between codes, so it is excluded here rather than in the chart itself.
 */
fun chartableMetrics(descriptors: List<MetricDescriptor>): List<MetricDescriptor> =
    descriptors.filter {
        (it.dataType == MetricDataType.FLOAT || it.dataType == MetricDataType.INT) &&
            it.unit != ENUM_CODE_UNIT
    }

/** Whether a trend arrow means anything for this metric (never for an enum-coded signal). */
fun isQuantifiable(descriptor: MetricDescriptor): Boolean = descriptor.unit != ENUM_CODE_UNIT

/**
 * Fuel/range/oil rung (bug fix): every code-valued signal used to be decoded with the GEAR table, so
 * ignition ON (code 4) read as "R" and an oil level as a gear letter. Each code signal now names its
 * own closed table; a code no table knows stays "unrecognised", never a neighbouring name.
 */
enum class CodeTable { GEAR, IGNITION, OIL_LEVEL }

/** The table a code-valued metric is decoded with; null = no table (shown as an unrecognised code). */
fun codeTableFor(metricId: String): CodeTable? = when (metricId) {
    com.aurocopilot.domain.analytics.MetricIds.GEAR_SELECTION -> CodeTable.GEAR
    com.aurocopilot.domain.analytics.MetricIds.IGNITION_STATE -> CodeTable.IGNITION
    com.aurocopilot.domain.analytics.MetricIds.ENGINE_OIL_LEVEL -> CodeTable.OIL_LEVEL
    else -> null
}

/** AOSP VehicleIgnitionState: UNDEFINED 0, LOCK 1, OFF 2, ACC 3, ON 4, START 5. */
fun ignitionLabelRes(code: Long): Int? = when (code) {
    0L -> R.string.analytics_ignition_undefined
    1L -> R.string.analytics_ignition_lock
    2L -> R.string.analytics_ignition_off
    3L -> R.string.analytics_ignition_acc
    4L -> R.string.analytics_ignition_on
    5L -> R.string.analytics_ignition_start
    else -> null
}

/** AOSP VehicleOilLevel: CRITICALLY_LOW 0, LOW 1, NORMAL 2, HIGH 3, ERROR 4. */
fun oilLevelLabelRes(code: Long): Int? = when (code) {
    0L -> R.string.analytics_oil_critically_low
    1L -> R.string.analytics_oil_low
    2L -> R.string.analytics_oil_normal
    3L -> R.string.analytics_oil_high
    4L -> R.string.analytics_oil_error
    else -> null
}

/** The score at which each band starts; below the last is POOR. */
internal const val SCORE_BAND_EXCELLENT_FROM: Double = 85.0
internal const val SCORE_BAND_GOOD_FROM: Double = 70.0
internal const val SCORE_BAND_FAIR_FROM: Double = 50.0
