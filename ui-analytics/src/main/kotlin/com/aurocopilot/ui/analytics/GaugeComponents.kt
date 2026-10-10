package com.aurocopilot.ui.analytics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.analytics.theme.categoryColor

/**
 * OBD-UI plan P2: a radial gauge for one metric with a stated [GaugeScale].
 *
 * Honesty rules, in the drawing itself: the arc is filled only when [status] carries a value
 * (an UNSUPPORTED / WAITING / UNAVAILABLE metric shows an empty track and its status text, never a
 * zero); the numeric value and unit are always printed (the arc is never the only carrier); a value
 * outside the drawing range pins the arc and says "beyond scale". There is no animation — a gauge
 * that sweeps costs a moving driver attention and adds nothing a number does not say.
 */
@Composable
fun RadialGauge(
    descriptor: MetricDescriptor,
    scale: GaugeScale,
    reading: MetricValue?,
    status: DataStatus,
    modifier: Modifier = Modifier,
) {
    val display = (reading as? MetricValue.Success)?.value
        ?.let { it as? Value.NumberValue }
        ?.let { displayNumber(it.v, descriptor.unit) }
        ?.takeIf { status.hasValue() }
    val fraction = display?.let { gaugeFraction(it.value, scale) }
    val accent = categoryColor(descriptor.category)
    val label = metricLabel(descriptor)
    val valueText = display?.let { formatNumber(it.value, descriptor.dataType) }
    val unitText = displayUnit(descriptor.unit)
    val statusText = stringResource(dataStatusLabelRes(status))

    Card(
        modifier = modifier.semantics {
            contentDescription = listOfNotNull(label, valueText?.let { v -> "$v ${unitText.orEmpty()}" }, statusText)
                .joinToString(", ")
        },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(AuroSpacing.L),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AuroSpacing.S),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(modifier = Modifier.size(GAUGE_SIZE), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.size(GAUGE_SIZE)) {
                    val stroke = GAUGE_STROKE.toPx()
                    val inset = stroke / 2f
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    drawArc(
                        color = AuroColors.GaugeTrack,
                        startAngle = START_ANGLE,
                        sweepAngle = SWEEP_ANGLE,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                    if (fraction != null && fraction > 0f) {
                        drawArc(
                            color = accent,
                            startAngle = START_ANGLE,
                            sweepAngle = SWEEP_ANGLE * fraction,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round),
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = valueText ?: DASH,
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    unitText?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (display != null && isBeyondScale(display.value, scale)) {
                Text(
                    text = stringResource(R.string.analytics_gauge_beyond_scale),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            DataStatusChip(status)
        }
    }
}

/**
 * A horizontal bar gauge — for percentages (fuel, load, throttle) where an arc is wasted space.
 * The same honesty rules as [RadialGauge].
 */
@Composable
fun LinearGauge(
    descriptor: MetricDescriptor,
    scale: GaugeScale,
    reading: MetricValue?,
    status: DataStatus,
    modifier: Modifier = Modifier,
) {
    val display = (reading as? MetricValue.Success)?.value
        ?.let { it as? Value.NumberValue }
        ?.let { displayNumber(it.v, descriptor.unit) }
        ?.takeIf { status.hasValue() }
    val fraction = display?.let { gaugeFraction(it.value, scale) } ?: 0f
    val accent = categoryColor(descriptor.category)
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(AuroSpacing.L), verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                Text(
                    text = metricLabel(descriptor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = display?.let { formatNumber(it.value, descriptor.dataType) + (it.unit?.let { u -> " $u" } ?: "") } ?: DASH,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Box(
                modifier = Modifier.fillMaxWidth().height(BAR_HEIGHT)
                    .background(AuroColors.GaugeTrack, RoundedCornerShape(AuroShape.ChipRadius)),
            ) {
                if (fraction > 0f) {
                    Box(
                        modifier = Modifier.fillMaxWidth(fraction).height(BAR_HEIGHT)
                            .background(accent, RoundedCornerShape(AuroShape.ChipRadius)),
                    )
                }
            }
            DataStatusChip(status)
        }
    }
}

private val GAUGE_SIZE = 148.dp
private val GAUGE_STROKE = 12.dp
private val BAR_HEIGHT = 12.dp
private const val START_ANGLE = 135f
private const val SWEEP_ANGLE = 270f
