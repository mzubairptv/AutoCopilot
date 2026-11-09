package com.aurocopilot.ui.analytics

import com.aurocopilot.ui.analytics.theme.AuroAlpha
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.ui.analytics.theme.AuroCardBorder
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.analytics.theme.categoryColor
import com.aurocopilot.ui.analytics.theme.statusColor

/**
 * OBD-UI plan P2: the status chip — a dot AND the status word. The word is the carrier; the dot is
 * a redundant cue, so the chip reads correctly in monochrome, for colour-blind drivers, and to a
 * screen reader.
 */
@Composable
fun DataStatusChip(status: DataStatus, modifier: Modifier = Modifier) {
    val color = statusColor(status)
    Row(
        modifier = modifier
            .background(color.copy(alpha = AuroAlpha.TINT), CircleShape)
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag(dataStatusTestTag(status)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(modifier = Modifier.size(7.dp).background(color, CircleShape))
        Text(
            text = stringResource(dataStatusLabelRes(status)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Stable test tag per status, for the JVM-free device and Maestro flows. */
fun dataStatusTestTag(status: DataStatus): String = "data-status-${status.name.lowercase()}"

/**
 * OBD-UI plan P2: a compact grid tile for one metric — label, value (or the status, never a fake
 * zero), and the status chip. The value formatting is [TelemetryCard]'s, so a tile and a card can
 * never print the same reading two ways.
 */
@Composable
fun MetricTile(
    descriptor: MetricDescriptor,
    reading: MetricValue?,
    status: DataStatus,
    modifier: Modifier = Modifier,
    /** Dashboard-features rung: opens the signal's detail view; null = a read-only tile. */
    onClick: (() -> Unit)? = null,
) {
    val tileModifier = modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(metricTileTestTag(descriptor.id))
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    val shape = RoundedCornerShape(AuroShape.CardRadius)
    if (onClick != null) {
        Card(onClick = onClick, modifier = tileModifier, colors = colors, shape = shape, border = AuroCardBorder) { MetricTileBody(descriptor, reading, status) }
    } else {
        Card(modifier = tileModifier, colors = colors, shape = shape, border = AuroCardBorder) { MetricTileBody(descriptor, reading, status) }
    }
}

/** Stable per-metric tile tag (the detail-view tests and flows open a tile by it). */
fun metricTileTestTag(metricId: String): String = "metric-tile-$metricId"

@Composable
private fun MetricTileBody(descriptor: MetricDescriptor, reading: MetricValue?, status: DataStatus) {
    run {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = AuroSpacing.L, vertical = AuroSpacing.M), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                    // The category's identity hue (never a status): a small dot beside the name.
                    Box(Modifier.size(8.dp).background(categoryColor(descriptor.category), CircleShape))
                    Text(
                        text = metricLabel(descriptor),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val success = (reading as? MetricValue.Success)?.takeIf { status.hasValue() }
                Text(
                    text = success?.let { s ->
                        successText(s.value, descriptor) + (numberUnit(s.value, descriptor)?.let { " $it" } ?: "")
                    } ?: DASH,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                DataStatusChip(status)
            }
        }
    }
}

/**
 * OBD-UI plan P2: every section renders through this — a title and EITHER its content or a stated
 * empty line. A section never collapses to nothing, so "no data" is distinguishable from "not wired".
 */
@Composable
fun SectionScaffold(
    titleRes: Int,
    emptyText: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
        AnalyticsSectionHeader(titleRes)
        if (emptyText != null) {
            Text(
                text = emptyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(AuroSpacing.Xs),
            )
        } else {
            content()
        }
    }
}
