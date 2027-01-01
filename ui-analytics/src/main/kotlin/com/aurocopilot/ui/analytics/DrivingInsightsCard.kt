package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.ui.analytics.theme.scoreBandColor
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.MetricDataType
import kotlin.math.roundToInt

/**
 * Driving insights card (post-Sprint-27 extension rung): the latest trip's score with its
 * component breakdown. Every component's number comes from the deterministic engine; a
 * component without data shows its reason instead of a score, and the overall line states
 * how much of the weighted score had data ([DrivingScore.coverage]).
 *
 * The component FORMULA text (`DrivingScoreComponent.formula`) is deliberately not rendered
 * here — it is English engine text for the agent-facing queries, not dashboard chrome.
 */
@Composable
fun DrivingInsightsCard(
    score: DrivingScore?,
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.analytics_driving_score),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface, // ADR-090: a title is not a verdict
            )

            val overallScore = score?.overall
            when {
                score == null -> Text(
                    text = stringResource(R.string.analytics_score_no_trip),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                overallScore == null -> Text(
                    text = stringResource(
                        R.string.analytics_score_unavailable,
                        score.unavailableReason
                            ?: stringResource(R.string.analytics_insights_no_components),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    // `overallScore` is a LOCAL val smart-cast non-null by the branch above
                    // (`score.overall` itself is a cross-module property and cannot be).
                    val band = scoreBand(overallScore)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = formatNumber(overallScore, MetricDataType.INT),
                            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Medium),
                            color = readableOnDark(bandColor(band)), // the band colours are fills, too dark for text here
                        )
                        Text(
                            text = "/ 100",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(scoreBandLabelRes(band)),
                            style = MaterialTheme.typography.labelLarge,
                            color = readableOnDark(bandColor(band)),
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.analytics_score_coverage,
                            (score.coverage * 100.0).roundToInt(),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }

            score?.components?.forEach { component ->
                ScoreComponentRow(component)
            }
        }
    }
}

@Composable
private fun ScoreComponentRow(component: DrivingScoreComponent) {
    val label = componentLabelRes(component.id)?.let { stringResource(it) } ?: component.label
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                text = component.score?.let { formatNumber(it, MetricDataType.INT) } ?: DASH,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val score = component.score
        if (score != null) {
            ScoreBar(fraction = (score / 100.0).toFloat().coerceIn(0f, 1f), color = bandColor(scoreBand(score)))
            component.detail?.let { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        } else {
            Text(
                text = component.unavailableReason ?: DASH,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun ScoreBar(fraction: Float, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .height(6.dp)
                .background(color, RoundedCornerShape(3.dp)),
        )
    }
}

/** Band colors: green → blue → amber → red, aligned with the band labels. */
private fun bandColor(band: ScoreBand): Color = scoreBandColor(band)
