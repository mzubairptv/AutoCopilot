package com.aurocopilot.ui.analytics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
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
import com.aurocopilot.ui.analytics.theme.AuroAlpha
import com.aurocopilot.ui.analytics.theme.AuroCardBorder
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.analytics.theme.animatedFraction
import com.aurocopilot.ui.analytics.theme.categoryColor
import kotlin.math.cos
import kotlin.math.sin

/**
 * OBD-UI plan P2: a radial gauge for one metric with a stated [GaugeScale].
 *
 * Honesty rules, in the drawing itself: the arc is filled only when [status] carries a value
 * (an UNSUPPORTED / WAITING / UNAVAILABLE metric shows an empty track and its status text, never a
 * zero); the numeric value and unit are always printed (the arc is never the only carrier); a value
 * outside the drawing range pins the arc and says "beyond scale".
 *
 * Redesign rung (ADR-102): a graduated dial — minor/major ticks, the scale's two ends printed under
 * the arc, a gradient fill in the metric's category hue with a soft glow and an end marker. The fill
 * eases to a new reading ONLY while parked ([animatedFraction]); while driving it jumps, as before.
 * The ticks are graduations of the drawing range, not a normal band: no warning zone is drawn,
 * because no sourced threshold exists in this project.
 */
@Composable
fun RadialGauge(
    descriptor: MetricDescriptor,
    scale: GaugeScale,
    reading: MetricValue?,
    status: DataStatus,
    modifier: Modifier = Modifier,
    /** Opens the signal's detail view, as a tile does; null = a read-only dial. */
    onClick: (() -> Unit)? = null,
) {
    val display = (reading as? MetricValue.Success)?.value
        ?.let { it as? Value.NumberValue }
        ?.let { displayNumber(it.v, descriptor.unit) }
        ?.takeIf { status.hasValue() }
    val fraction = display?.let { gaugeFraction(it.value, scale) }
    val drawn by animatedFraction(fraction ?: 0f, label = "gauge-${descriptor.id}")
    val accent = categoryColor(descriptor.category)
    val label = metricLabel(descriptor)
    val valueText = display?.let { formatNumber(it.value, descriptor.dataType) }
    val unitText = displayUnit(descriptor.unit)
    val statusText = stringResource(dataStatusLabelRes(status))
    val beyond = if (display != null && isBeyondScale(display.value, scale)) stringResource(R.string.analytics_gauge_beyond_scale) else null

    Card(
        modifier = modifier
            .testTag(metricTileTestTag(descriptor.id))
            .clip(RoundedCornerShape(AuroShape.CardRadius))
            .then(if (onClick != null) Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick) else Modifier)
            .semantics {
                contentDescription = listOfNotNull(label, valueText?.let { v -> "$v ${unitText.orEmpty()}" }, beyond, statusText)
                    .joinToString(", ")
            },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(AuroShape.CardRadius),
        border = AuroCardBorder,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Four dials in a row are narrower than a full-size dial on the 1024 dp displays.
            val dial = minOf(GAUGE_SIZE, maxWidth - AuroSpacing.M * 2)
            val compact = dial < COMPACT_DIAL
            Column(
                modifier = Modifier.fillMaxWidth().padding(AuroSpacing.M),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AuroSpacing.S),
            ) {
                Text(
                    text = label,
                    // One step smaller than a tile's name, so "Coolant temperature" is whole in a row of four.
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Two lines for every dial of a narrow row, so a long name is whole and the dials stay level.
                    minLines = if (compact) 2 else 1,
                    maxLines = if (compact) 2 else 1,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(modifier = Modifier.size(dial), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.size(dial)) {
                        val stroke = GAUGE_STROKE.toPx()
                        val tickRoom = TICK_ROOM.toPx()
                        val inset = stroke / 2f + tickRoom
                        val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
                        val topLeft = Offset(inset, inset)
                        val radius = arcSize.width / 2f
                        val c = center

                        // Graduations just outside the track: TICKS minor steps, every MAJOR_EVERY-th long.
                        for (i in 0..TICKS) {
                            val major = i % MAJOR_EVERY == 0
                            val angle = Math.toRadians((START_ANGLE + SWEEP_ANGLE * i / TICKS).toDouble())
                            val outer = radius + stroke / 2f + tickRoom * 0.9f
                            val inner = outer - if (major) tickRoom * 0.75f else tickRoom * 0.4f
                            val reached = fraction != null && drawn * TICKS >= i
                            drawLine(
                                color = if (reached) accent.copy(alpha = 0.85f) else AuroColors.Outline.copy(alpha = if (major) 0.55f else 0.3f),
                                start = Offset(c.x + inner * cos(angle).toFloat(), c.y + inner * sin(angle).toFloat()),
                                end = Offset(c.x + outer * cos(angle).toFloat(), c.y + outer * sin(angle).toFloat()),
                                strokeWidth = if (major) 2.5f else 1.5f,
                                cap = StrokeCap.Round,
                            )
                        }
                        drawArc(
                            color = AuroColors.GaugeTrack,
                            startAngle = START_ANGLE,
                            sweepAngle = SWEEP_ANGLE,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round),
                        )
                        if (fraction != null && drawn > 0f) {
                            // The gradient runs along the arc: rotate so the sweep gradient's 0° is the
                            // arc's start, then the stops are plain fractions of a turn.
                            rotate(START_ANGLE, c) {
                                // The round cap reaches a little BEFORE 0°, where a sweep gradient wraps to
                                // its last stop — so the last stop is the dim one too, and the start reads clean.
                                val brush = Brush.sweepGradient(
                                    0f to accent.copy(alpha = 0.35f),
                                    (SWEEP_ANGLE / 360f) * drawn.coerceAtLeast(0.05f) to accent,
                                    0.97f to accent,
                                    1f to accent.copy(alpha = 0.35f),
                                    center = c,
                                )
                                // Soft glow under the fill.
                                drawArc(
                                    color = accent.copy(alpha = AuroAlpha.TINT),
                                    startAngle = 0f,
                                    sweepAngle = SWEEP_ANGLE * drawn,
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = arcSize,
                                    style = Stroke(width = stroke * 2.1f, cap = StrokeCap.Round),
                                )
                                drawArc(
                                    brush = brush,
                                    startAngle = 0f,
                                    sweepAngle = SWEEP_ANGLE * drawn,
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = arcSize,
                                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                                )
                            }
                            val endAngle = Math.toRadians((START_ANGLE + SWEEP_ANGLE * drawn).toDouble())
                            val end = Offset(c.x + radius * cos(endAngle).toFloat(), c.y + radius * sin(endAngle).toFloat())
                            drawCircle(color = AuroColors.OnSurface, radius = stroke * 0.32f, center = end)
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = valueText ?: DASH,
                            style = (if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge).copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        unitText?.let {
                            Text(leftToRightHere(it), style = MaterialTheme.typography.labelLarge, color = accent.copy(alpha = 0.9f))
                        }
                    }
                    // The drawing range's two ends, under the arc's open bottom.
                    // UI audit F05: the arc never mirrors, as on a real instrument, so its ends must not either.
                    val ends = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = if (compact) 0.dp else AuroSpacing.L)
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
                    ) {
                        Row(modifier = ends, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(formatNumber(scale.min, descriptor.dataType), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                            Text(formatNumber(scale.max, descriptor.dataType), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
                if (beyond != null) {
                    Text(
                        text = beyond,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                DataStatusChip(status)
            }
        }
    }
}

private val GAUGE_SIZE = 168.dp
private val GAUGE_STROKE = 13.dp
private val TICK_ROOM = 9.dp
private val COMPACT_DIAL = 140.dp
private const val START_ANGLE = 135f
private const val SWEEP_ANGLE = 270f
private const val TICKS = 30
private const val MAJOR_EVERY = 5
