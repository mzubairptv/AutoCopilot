package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.analytics.MetricValue

/**
 * Typed views over the analytics layer, for a deterministic narrator.
 *
 * These exist so the reply path never round-trips through a string key. The wire-shaped
 * `Map<String, Value>` answers are right for a model or a tool; they are the WRONG shape for
 * code that renders text, because a missing key and a key holding a string both look like
 * "something that is not a number", and that is exactly how a narrator ends up printing
 * `null` where a driver expects a figure.
 *
 * Every field is nullable only where the analytics layer genuinely has nothing, and in that
 * case the companion reason explains why. Nothing here ever substitutes a default.
 */

/** One discovered metric with its latest reading. */
data class MetricStatus(
    val id: String,
    /** The unit the SOURCE delivers (SI where the source is SI) — never a display unit. */
    val unit: String?,
    /** Success / Unavailable / Error, or null when nothing has been recorded at all. */
    val reading: MetricValue?,
    /** Seconds since the reading, when there is a reading. */
    val ageSeconds: Long?,
) {
    /** True when the source supplied a usable number. */
    val hasValue: Boolean get() = reading is MetricValue.Success

    /** Why there is no value, or null when there is one. */
    val unavailableReason: String?
        get() = when (val reading = reading) {
            null -> "no reading recorded yet"
            is MetricValue.Unavailable -> reading.reason
            is MetricValue.Error -> "read failed (${reading.error.type.name})"
            is MetricValue.Success -> null
        }
}

/**
 * Aggregates over one metric's window.
 *
 * Nulls mean "the window holds nothing"; the narrator decides how many samples make a
 * series worth narrating (see `AnalyticsNarrator.MIN_TREND_SAMPLES`), so the threshold
 * lives with the code that words it rather than being guessed on here.
 */
data class SeriesSummary(
    val metricId: String,
    val count: Long,
    val min: Double?,
    val max: Double?,
    val avg: Double?,
)

/** Totals over a period. Nulls mean "no completed trip in this period produced one". */
data class PeriodSummary(
    val tripCount: Int,
    val totalDistanceKm: Double?,
    val totalDurationSeconds: Long?,
    val totalIdleSeconds: Long,
)

/**
 * Data health. Explicitly about whether the DATA is present and fresh.
 *
 * There is no diagnostic field, and adding one would need a real source: the platform has no
 * DTC reader on the AAOS image, and answering "is my engine healthy?" from telemetry would be
 * a claim the data cannot support (Phase 15).
 */
data class HealthSummary(
    val freshCount: Int,
    val staleCount: Int,
    val noDataCount: Int,
    val tripHistoryProblem: String?,
) {
    val totalCount: Int get() = freshCount + staleCount + noDataCount
}