package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.TripSummary

/**
 * Trip summary card (post-Sprint-27 extension rung). One trip's recorded facts — distance,
 * duration, speeds, idle time, event counts, score — with an explicit dash for every field
 * that was not measured (an in-progress trip legitimately has some). The card never
 * substitutes 0 for "not measured".
 */
@Composable
fun TripSummaryCard(
    trip: TripSummary,
    isInProgress: Boolean,
    modifier: Modifier = Modifier,
    /** Trip-detail rung: overrides the "Latest trip" title when the card shows an older trip. */
    titleOverride: String? = null,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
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
                text = titleOverride ?: stringResource(
                    if (isInProgress) R.string.analytics_trip_in_progress else R.string.analytics_trip_latest,
                ),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface, // ADR-090: a title is not a verdict
            )
            TripRow(
                label = stringResource(R.string.analytics_distance),
                value = trip.distanceKm?.let { stringResource(R.string.analytics_distance_km, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH,
            )
            TripRow(
                label = stringResource(R.string.analytics_duration),
                value = trip.durationSeconds?.let { durationText(it) } ?: DASH,
            )
            TripRow(
                label = stringResource(R.string.analytics_avg_speed),
                value = trip.avgSpeedKph?.let { stringResource(R.string.analytics_speed_kph, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH,
            )
            TripRow(
                label = stringResource(R.string.analytics_max_speed),
                value = trip.maxSpeedKph?.let { stringResource(R.string.analytics_speed_kph, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH,
            )
            TripRow(
                label = stringResource(R.string.analytics_idle_time),
                value = trip.idleSeconds?.let { durationText(it) } ?: DASH,
            )
            TripRow(
                label = stringResource(R.string.analytics_hard_accelerations),
                value = trip.hardAccelerationEvents?.toString() ?: DASH,
            )
            TripRow(
                label = stringResource(R.string.analytics_hard_brakings),
                value = trip.hardBrakingEvents?.toString() ?: DASH,
            )
            trip.drivingScore?.overall?.let { score ->
                TripRow(
                    label = stringResource(R.string.analytics_driving_score),
                    value = "${formatNumber(score, MetricDataType.INT)} / 100",
                )
            }
        }
    }
}

@Composable
private fun TripRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** The one dash used for every unmeasured field, so "missing" looks the same everywhere. */
internal const val DASH: String = "—"
