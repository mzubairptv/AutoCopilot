package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import java.time.Instant

/**
 * The analytics dashboard (post-Sprint-27 extension rung): Vehicle overview → Current
 * metrics → Trip summary → Live charts → Driving insights → Vehicle health.
 *
 * Composition discipline (the performance requirement): the state holder's flows are
 * collected ONCE here, and each card receives plain data — a telemetry sample recomposes
 * the card that shows it and the charts that plot it, never the whole dashboard. Every
 * section renders an explicit empty/waiting state instead of collapsing, so "no data yet"
 * is distinguishable from "not wired".
 *
 * The dashboard reads ports only ([AnalyticsUiState]); it never touches a vehicle API and
 * holds no business logic.
 */
@Composable
fun AnalyticsDashboard(
    uiState: AnalyticsUiState,
    modifier: Modifier = Modifier,
) {
    val readings by uiState.latestReadings.collectAsState()
    val series by uiState.series.collectAsState()
    val aggregates by uiState.aggregates.collectAsState()
    val currentTrip by uiState.currentTrip.collectAsState()
    val recentTrips by uiState.recentTrips.collectAsState()
    val latestScore by uiState.latestScore.collectAsState()
    val tripHistoryProblem by uiState.tripHistoryProblem.collectAsState()
    val tripHistoryProblemKind by uiState.tripHistoryProblemKind.collectAsState()
    val drivingMode by uiState.drivingMode.collectAsState()

    val descriptors = uiState.availableMetrics
    val now = Instant.now()
    val trip = currentTrip ?: recentTrips.firstOrNull()
    val health = remember(descriptors, readings, latestScore, tripHistoryProblem, tripHistoryProblemKind) {
        buildVehicleHealth(descriptors, readings, latestScore, tripHistoryProblem, Instant.now(), tripHistoryProblemKind = tripHistoryProblemKind)
    }

    DrivingModeLayout(drivingMode = drivingMode, modifier = modifier) {
        if (descriptors.isEmpty()) {
            Text(
                text = stringResource(R.string.analytics_no_signals),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp),
            )
        } else {
            AnalyticsSectionHeader(R.string.analytics_overview)
            OverviewCard(drivingMode = drivingMode, trip = trip, score = latestScore)

            AnalyticsSectionHeader(R.string.analytics_current_metrics)
            if (readings.isEmpty()) {
                Text(
                    text = stringResource(R.string.analytics_waiting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(4.dp),
                )
            } else {
                MetricsSection(
                    descriptors = descriptors,
                    readings = readings,
                    aggregates = aggregates,
                    now = now,
                )
            }

            AnalyticsSectionHeader(R.string.analytics_trip_summary)
            if (trip == null) {
                Text(
                    text = stringResource(R.string.analytics_trip_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(4.dp),
                )
            } else {
                TripSummaryCard(trip = trip, isInProgress = trip.isInProgress)
            }

            AnalyticsSectionHeader(R.string.analytics_live_charts)
            ChartsSection(descriptors = descriptors, series = series)

            AnalyticsSectionHeader(R.string.analytics_insights)
            DrivingInsightsCard(latestScore)

            AnalyticsSectionHeader(R.string.analytics_health)
            VehicleHealthCard(health)
        }
    }
}

@Composable
private fun MetricsSection(
    descriptors: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    aggregates: Map<String, MetricAggregates>,
    now: Instant,
) {
    val grouped = descriptors.groupBy { it.category }
    for (category in MetricCategory.entries) {
        val metrics = grouped[category] ?: continue
        Text(
            text = stringResource(categoryLabelRes(category)),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        )
        for (descriptor in metrics) {
            val reading = readings[descriptor.id]
            TelemetryCard(
                descriptor = descriptor,
                reading = reading,
                trend = trendFor(reading, descriptor, aggregates[descriptor.id]),
                now = now,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Charts for every chartable metric the vehicle published; states that there is nothing to chart rather than drawing empty axes. */
@Composable
internal fun ChartsSection(
    descriptors: List<MetricDescriptor>,
    series: Map<String, MetricSeries>,
) {
    val chartable = chartableMetrics(descriptors)
    if (chartable.isEmpty()) {
        Text(
            text = stringResource(R.string.analytics_no_signals),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(4.dp),
        )
    } else {
        for (descriptor in chartable) {
            GraphCard(
                descriptor = descriptor,
                series = series[descriptor.id] ?: MetricSeries(descriptor.id, descriptor.unit, emptyList()),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Overview: the driving mode, the latest trip's headline, and the current score band. */
@Composable
private fun OverviewCard(
    drivingMode: UxMode,
    trip: TripSummary?,
    score: DrivingScore?,
) {
    val modeRes = when (drivingMode) {
        UxMode.DRIVING -> R.string.analytics_mode_driving
        UxMode.UNKNOWN -> R.string.analytics_mode_unknown
        UxMode.PARKED -> R.string.analytics_mode_parked
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(modeRes),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface, // ADR-090: a title is not a verdict
            )
            val tripText = if (trip != null) {
                tripHeadline(trip)
            } else {
                stringResource(R.string.analytics_trip_none)
            }
            Text(
                text = tripText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val overall = score?.overall
            Text(
                text = if (overall != null) {
                    stringResource(R.string.analytics_driving_score) + ": " +
                        formatNumber(overall, MetricDataType.INT) + " / 100 · " +
                        stringResource(scoreBandLabelRes(scoreBand(overall)))
                } else {
                    stringResource(R.string.analytics_score_no_trip)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun tripHeadline(trip: TripSummary): String {
    val distance = trip.distanceKm?.let { stringResource(R.string.analytics_distance_km, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH
    val duration = trip.durationSeconds?.let { durationText(it) } ?: DASH
    return "$distance · $duration"
}

private fun trendFor(
    reading: MetricValue?,
    descriptor: MetricDescriptor,
    aggregate: MetricAggregates?,
): TrendDirection? {
    if (!isQuantifiable(descriptor)) return null
    val success = reading as? MetricValue.Success ?: return null
    val number = success.value as? Value.NumberValue ?: return null
    return displayTrend(displayNumber(number.v, descriptor.unit).value, aggregate)
}
