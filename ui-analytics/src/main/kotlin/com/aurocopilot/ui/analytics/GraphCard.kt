package com.aurocopilot.ui.analytics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.MetricDescriptor

/**
 * Glanceable sparkline for one metric's live series (post-Sprint-27 extension rung). No
 * axes, no animation: current value and min/max in display units, one line, one dot at the
 * newest sample. The window label is DERIVED from the series' own timestamps — it states
 * what was actually plotted, not a promised range.
 *
 * RTL: the time axis mirrors (newest sample at the reading edge), matching how the rest of
 * the shell's surfaces flow under an RTL locale.
 */
@Composable
fun GraphCard(
    descriptor: MetricDescriptor,
    series: MetricSeries,
    modifier: Modifier = Modifier,
) {
    val accent = categoryAccentColor(descriptor.category)
    val surface = MaterialTheme.colorScheme.surface
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    val displayPoints = remember(series.points, descriptor.unit) {
        displayPointsOf(series, descriptor.unit)
    }
    val unit = displayUnit(descriptor.unit)

    Card(
        modifier = modifier
            .fillMaxWidth(),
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = metricLabel(descriptor),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (displayPoints.isNotEmpty()) {
                        Text(
                            text = buildString {
                                append(formatNumber(displayPoints.last().value, descriptor.dataType))
                                unit?.let { append(" ").append(it) }
                            },
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                            color = accent,
                        )
                    }
                }
                if (displayPoints.size >= 2) {
                    val min = displayPoints.minOf { it.value }
                    val max = displayPoints.maxOf { it.value }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        horizontalAlignment = Alignment.End,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.analytics_chart_max,
                                formatNumber(max, descriptor.dataType) + (unit?.let { " $it" } ?: ""),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                        Text(
                            text = stringResource(
                                R.string.analytics_chart_min,
                                formatNumber(min, descriptor.dataType) + (unit?.let { " $it" } ?: ""),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }

            if (displayPoints.size < 2) {
                Text(
                    text = stringResource(R.string.analytics_chart_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp),
                ) {
                    val minY = displayPoints.minOf { it.value }
                    val maxY = displayPoints.maxOf { it.value }
                    val range = (maxY - minY).takeIf { it > 0.0 } ?: 1.0
                    val width = size.width
                    val height = size.height
                    val step = width / (displayPoints.size - 1)

                    val path = Path()
                    val area = Path()
                    displayPoints.forEachIndexed { index, point ->
                        val x = if (isRtl) width - index * step else index * step
                        val normalized = ((point.value - minY) / range).toFloat()
                        val y = height - normalized * height * 0.9f - height * 0.05f
                        if (index == 0) {
                            path.moveTo(x, y)
                            area.moveTo(x, y)
                        } else {
                            path.lineTo(x, y)
                            area.lineTo(x, y)
                        }
                    }

                    // The Compose graphics API has no Path copy constructor, so the fill
                    // area is traced alongside the stroke line and closed on the baseline.
                    area.lineTo(if (isRtl) 0f else width, height)
                    area.lineTo(if (isRtl) width else 0f, height)
                    area.close()
                    drawPath(area, color = accent.copy(alpha = 0.15f), style = Fill)
                    drawPath(path, color = accent, style = Stroke(width = 2.5f, cap = StrokeCap.Round))

                    val last = displayPoints.last()
                    val lastNormalized = ((last.value - minY) / range).toFloat()
                    val lastY = height - lastNormalized * height * 0.9f - height * 0.05f
                    val lastX = if (isRtl) 0f else width
                    drawCircle(color = accent, radius = 6f, center = Offset(lastX, lastY))
                    drawCircle(color = surface, radius = 3f, center = Offset(lastX, lastY))
                }
                val minutes = (
                    (displayPoints.last().timestampEpochMs - displayPoints.first().timestampEpochMs) /
                        MILLIS_PER_MINUTE
                    ).toInt().coerceAtLeast(1)
                Text(
                    text = stringResource(R.string.analytics_chart_range, minutes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Series → display-unit points. Pure and deterministic (the conversion is [displayNumber]);
 * extracted so the transform is testable without Compose.
 */
internal fun displayPointsOf(series: MetricSeries, sourceUnit: String?): List<MetricPoint> =
    series.points.map { point ->
        MetricPoint(
            timestampEpochMs = point.timestampEpochMs,
            value = displayNumber(point.value, sourceUnit).value,
        )
    }

private const val MILLIS_PER_MINUTE: Long = 60_000L
