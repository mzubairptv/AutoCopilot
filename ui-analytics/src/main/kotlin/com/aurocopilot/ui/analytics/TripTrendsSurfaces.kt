package com.aurocopilot.ui.analytics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Trip-trends and favourites rung: the per-trip trend chart, the trip detail view, and the pin toggle.
 */

/**
 * One figure across the recent trips as bars, oldest to newest. A trip without the figure leaves an
 * empty slot with a small marker at the baseline — a gap, never a zero-height "value". Every chart
 * states how many of its trips carry the figure.
 */
@Composable
internal fun TripTrendCard(trips: List<TripSummary>) {
    val offered = offeredTrendMetrics(trips)
    var chosen by rememberSaveable { mutableStateOf(TripTrendMetric.SCORE) }
    if (chosen !in offered) chosen = TripTrendMetric.SCORE
    val trend = tripTrend(trips, chosen)
    val unit = trendUnitRes(chosen)?.let { stringResource(it) }

    Card(
        modifier = Modifier.fillMaxWidth().testTag(TRIP_TREND_TEST_TAG),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Column(Modifier.fillMaxWidth().padding(AuroSpacing.L), verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                offered.forEach { metric ->
                    val label = stringResource(trendMetricLabelRes(metric))
                    val m = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("trend-${metric.name.lowercase()}")
                    if (metric == chosen) Button(onClick = { chosen = metric }, modifier = m) { Text(label) }
                    else OutlinedButton(onClick = { chosen = metric }, modifier = m) { Text(label) }
                }
            }
            if (trend.values.isEmpty()) {
                Text(stringResource(R.string.analytics_trend_no_trips), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            val present = trend.values.filterNotNull()
            // ADR-142 (guardian F2): recorded history in the plotted-series palette, not the live-status colour.
            val accent = com.aurocopilot.ui.analytics.theme.graphSeriesColor(0)
            val track = AuroColors.GaugeTrack
            val noValue = stringResource(R.string.analytics_trend_no_value)
            val described = stringResource(
                R.string.analytics_trend_a11y,
                stringResource(trendMetricLabelRes(chosen)),
                trend.values.joinToString(stringResource(R.string.analytics_list_separator)) { v ->
                    v?.let { formatNumber(it, MetricDataType.FLOAT) + (unit?.let { u -> " $u" } ?: "") } ?: noValue
                },
            )
            // ADR-142: a per-trip total (distance) stays a bar per trip; a rate or a score is a line, so
            // the shape reads as a trend. Both keep gaps and zeros apart; the words below say which is which.
            if (chosen != TripTrendMetric.DISTANCE) {
                TrendLineChart(chosen, trend.values, Modifier.semantics { contentDescription = described })
            } else Canvas(
                modifier = Modifier.fillMaxWidth().height(CHART_HEIGHT).semantics {
                    contentDescription = described
                },
            ) {
                val slots = trend.values.size
                val slotWidth = size.width / slots
                val barWidth = slotWidth * 0.6f
                val mark = 4.dp.toPx()
                trendBars(trend.values).forEachIndexed { i, bar ->
                    val left = i * slotWidth + (slotWidth - barWidth) / 2f
                    when (bar.kind) {
                        // No value: a grey baseline mark.
                        TrendBarKind.GAP -> drawRect(track, topLeft = Offset(left, size.height - mark), size = Size(barWidth, mark))
                        // A real zero: an accent baseline line — never confused with "no value".
                        TrendBarKind.ZERO -> drawRect(accent, topLeft = Offset(left, size.height - mark / 2f), size = Size(barWidth, mark / 2f))
                        TrendBarKind.VALUE -> {
                            val h = bar.heightFraction * size.height
                            drawRoundRect(
                                accent,
                                topLeft = Offset(left, size.height - h),
                                size = Size(barWidth, h),
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()),
                            )
                        }
                    }
                }
            }
            Text(
                stringResource(if (chosen == TripTrendMetric.DISTANCE) R.string.analytics_trend_axis else R.string.analytics_trend_axis_line),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (present.isNotEmpty()) {
                fun shown(v: Double) = formatNumber(v, if (chosen == TripTrendMetric.SCORE) MetricDataType.INT else MetricDataType.FLOAT) + (unit?.let { " $it" } ?: "")
                Text(
                    stringResource(R.string.analytics_trend_range, shown(present.min()), shown(present.max()), shown(present.last())),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                stringResource(R.string.analytics_trend_coverage, trend.withValue, trend.values.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One recorded trip in full: when it started, every measured figure, and its score breakdown. */
@Composable
internal fun TripDetail(trip: TripSummary, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag(TRIP_DETAIL_TEST_TAG), verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
        OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget)) {
            Text(stringResource(R.string.analytics_trip_detail_back))
        }
        Text(
            stringResource(
                R.string.analytics_trip_detail_started,
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(trip.startTime),
            ),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        TripSummaryCard(trip = trip, isInProgress = trip.isInProgress, titleOverride = stringResource(R.string.analytics_trip_detail_title))
        DrivingInsightsCard(trip.drivingScore)
    }
}

/** Pin / unpin a signal from its detail view; refusals are stated, not swallowed. */
@Composable
internal fun PinToggle(controller: PinnedSignalsController, metricId: String) {
    val pins by controller.pins.collectAsState()
    val problem by controller.problem.collectAsState()
    val pinned = metricId in pins.pinnedMetricIds
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val io = LocalStoreDispatcher.current
    val toggle: () -> Unit = { scope.launch(io) { controller.toggle(metricId) } }
    Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
        val m = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(PIN_TOGGLE_TEST_TAG)
        if (pinned) OutlinedButton(onClick = toggle, modifier = m) { Text(stringResource(R.string.analytics_unpin)) }
        else Button(onClick = toggle, modifier = m) { Text(stringResource(R.string.analytics_pin)) }
    }
    problem?.let { p ->
        Text(
            when (p) {
                PinProblem.TooMany -> stringResource(R.string.analytics_pin_too_many, com.aurocopilot.domain.analytics.DashboardPreferences.MAX_PINS)
                is PinProblem.SaveFailed -> stringResource(R.string.analytics_pin_save_failed, p.cause)
                is PinProblem.Load -> stringResource(R.string.analytics_pin_load_problem, stringResource(storeProblemRes(p.kind)))
            },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("pin-problem"),
        )
    }
}

const val TRIP_TREND_TEST_TAG: String = "trip-trend"
const val TRIP_DETAIL_TEST_TAG: String = "trip-detail"
const val PIN_TOGGLE_TEST_TAG: String = "pin-toggle"
const val PINNED_SECTION_TEST_TAG: String = "pinned-signals"
private val CHART_HEIGHT = 160.dp

/** The localised sentence for a store problem kind; exhaustive over the closed set. */
internal fun storeProblemRes(kind: com.aurocopilot.domain.analytics.StoreProblem): Int = when (kind) {
    com.aurocopilot.domain.analytics.StoreProblem.UNREADABLE -> R.string.analytics_store_unreadable
    com.aurocopilot.domain.analytics.StoreProblem.UNSUPPORTED_VERSION -> R.string.analytics_store_unsupported_version
    com.aurocopilot.domain.analytics.StoreProblem.ENTRIES_SKIPPED -> R.string.analytics_store_entries_skipped
}
