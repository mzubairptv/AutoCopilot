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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.MetricIds

/**
 * Non-diagnostic vehicle health card (post-Sprint-27 extension rung). Displays data
 * availability and provenance — no fault claims, because no diagnostic-code source exists
 * on this platform and the card says so explicitly. A source that is absent reads as
 * UNAVAILABLE, never as "all good".
 */
@Composable
fun VehicleHealthCard(
    health: VehicleHealthModel,
    modifier: Modifier = Modifier,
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
                text = stringResource(R.string.analytics_health),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface, // ADR-090: a title is not a verdict
            )

            Text(
                text = listOf(
                    pluralStringResource(R.plurals.analytics_health_fresh, health.freshCount, health.freshCount),
                    pluralStringResource(R.plurals.analytics_health_stale, health.staleCount, health.staleCount),
                    pluralStringResource(R.plurals.analytics_health_no_data, health.noDataCount, health.noDataCount),
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!health.hasIssues) {
                Text(
                    text = stringResource(R.string.analytics_health_no_issues),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            } else {
                health.entries
                    .filter { it.status != HealthStatus.FRESH }
                    .take(ISSUE_LIST_LIMIT)
                    .forEach { entry ->
                        HealthIssueRow(entry)
                    }
            }

            if (!health.diagnosticSourceAvailable) {
                Text(
                    text = stringResource(R.string.analytics_health_diagnostics_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }

            // The English diagnostic string never reaches the screen: the closed kind is localised, and
            // a problem of unknown kind gets a generic localised sentence.
            if (health.tripHistoryProblem != null || health.tripHistoryProblemKind != null) {
                Text(
                    text = stringResource(
                        R.string.analytics_health_trip_history_problem,
                        stringResource(tripHistoryProblemRes(health.tripHistoryProblemKind)),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun HealthIssueRow(entry: HealthEntry) {
    val label = when (entry.key) {
        MetricIds.DERIVED_DRIVING_SCORE -> stringResource(R.string.analytics_driving_score)
        else -> metricLabelRes(entry.key)?.let { stringResource(it) } ?: entry.labelFallback
    }
    val status = when (entry.status) {
        HealthStatus.STALE -> stringResource(R.string.analytics_stale)
        HealthStatus.NO_DATA -> stringResource(R.string.analytics_no_data)
        HealthStatus.FRESH -> stringResource(R.string.analytics_health_no_issues)
    }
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
            text = entry.reason ?: status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

/** The issue list is capped so a vehicle with many absent signals cannot fill the screen. */
private const val ISSUE_LIST_LIMIT: Int = 6

/** The localised sentence for a trip-history problem; null (unknown kind) gets the generic one. */
/** The stated trip-history failure, for the pages that would otherwise show an empty list (UI audit F02). */
@Composable
internal fun TripHistoryProblemLine(
    kind: com.aurocopilot.domain.analytics.TripHistoryProblem?,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
) {
    Text(
        text = stringResource(R.string.analytics_health_trip_history_problem, stringResource(tripHistoryProblemRes(kind))),
        style = style,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag(TRIP_HISTORY_PROBLEM_TEST_TAG),
    )
}

internal const val TRIP_HISTORY_PROBLEM_TEST_TAG: String = "trip-history-problem"

internal fun tripHistoryProblemRes(kind: com.aurocopilot.domain.analytics.TripHistoryProblem?): Int = when (kind) {
    com.aurocopilot.domain.analytics.TripHistoryProblem.UNREADABLE -> R.string.analytics_trips_file_unreadable
    com.aurocopilot.domain.analytics.TripHistoryProblem.UNSUPPORTED_VERSION -> R.string.analytics_trips_file_unsupported
    com.aurocopilot.domain.analytics.TripHistoryProblem.ENTRIES_SKIPPED -> R.string.analytics_trips_file_skipped
    com.aurocopilot.domain.analytics.TripHistoryProblem.SAVE_FAILED -> R.string.analytics_trips_file_save_failed
    null -> R.string.analytics_trips_file_problem
}
