package com.aurocopilot.ui.analytics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.ui.analytics.theme.AuroAlpha
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.analytics.theme.graphSeriesColor
import kotlin.math.roundToInt

/**
 * Driving-patterns rung (ADR-146): the Graphs screen's two pattern charts, drawn from the pure models in
 * DrivingPatterns.kt over the same session series the plotter uses. Each states what it is built from and
 * has a stated empty state; neither is offered when the car does not publish the signals it needs.
 */
@Composable
internal fun DrivingPatternsSection(series: Map<String, MetricSeries>, descriptors: List<MetricDescriptor>) {
    // Guardian F3: the bands and axes are labelled km/h and rpm, so a source in any other unit is not offered.
    val speed = descriptors.firstOrNull { it.id == MetricIds.VEHICLE_SPEED && displayUnit(it.unit) == KMH } ?: return
    val rpm = descriptors.firstOrNull { it.id == MetricIds.ENGINE_RPM && displayUnit(it.unit) == RPM }
    AnalyticsSectionHeader(R.string.analytics_patterns_header)
    if (rpm != null) SpeedRpmCard(pairSpeedWithRpm(series[speed.id], series[rpm.id], speed, rpm))
    SpeedBandsCard(speedBandTime(series[speed.id], speed))
}

// ---------------------------------------------------------------------- engine speed against road speed

@Composable
private fun SpeedRpmCard(pairs: SpeedRpmPairs) {
    InsightCard(Modifier.testTag(SPEED_RPM_TEST_TAG)) {
        Text(stringResource(R.string.analytics_patterns_rpm_title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface)
        if (pairs.points.size < MIN_SCATTER_POINTS) {
            Text(stringResource(R.string.analytics_patterns_rpm_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@InsightCard
        }
        val xAxis = niceAxis(0.0, pairs.points.maxOf { it.speedKmh }.coerceAtLeast(1.0))
        val yAxis = niceAxis(0.0, pairs.points.maxOf { it.rpm }.coerceAtLeast(1.0))
        val measurer = rememberTextMeasurer()
        val labelStyle = TextStyle(color = AuroColors.Outline, fontSize = 16.sp)
        val dot = graphSeriesColor(0)
        val grid = AuroColors.Outline.copy(alpha = AuroAlpha.TINT)
        val kmh = stringResource(R.string.analytics_unit_kmh)
        val rpmUnit = stringResource(R.string.analytics_unit_rpm)
        val described = stringResource(R.string.analytics_patterns_rpm_a11y, pairs.points.size)
        Canvas(Modifier.fillMaxWidth().height(SCATTER_HEIGHT).semantics { contentDescription = described }) {
            val left = 56.dp.toPx()
            val bottom = 30.dp.toPx()
            val plotW = size.width - left - 8.dp.toPx()
            val plotH = size.height - bottom - 8.dp.toPx()
            fun x(v: Double) = left + plotW * yFraction(v, xAxis)
            fun y(v: Double) = 8.dp.toPx() + plotH * (1f - yFraction(v, yAxis))
            yAxis.ticks.forEach { t ->
                drawLine(grid, Offset(left, y(t)), Offset(left + plotW, y(t)), strokeWidth = 1f)
                val l = measurer.measure(formatNumber(t, MetricDataType.INT), labelStyle)
                drawText(l, topLeft = Offset(left - l.size.width - 6.dp.toPx(), y(t) - l.size.height / 2f))
            }
            xAxis.ticks.forEach { t ->
                val l = measurer.measure(formatNumber(t, MetricDataType.INT), labelStyle)
                drawText(l, topLeft = Offset(x(t) - l.size.width / 2f, size.height - bottom + 4.dp.toPx()))
            }
            pairs.points.forEach { p -> drawCircle(dot.copy(alpha = 0.55f), radius = 3.dp.toPx(), center = Offset(x(p.speedKmh), y(p.rpm))) }
            drawCircle(dot, radius = 5.dp.toPx(), center = Offset(x(pairs.points.last().speedKmh), y(pairs.points.last().rpm)), style = Stroke(2.dp.toPx()))
        }
        Text(stringResource(R.string.analytics_patterns_rpm_axes, kmh, rpmUnit), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(R.string.analytics_patterns_rpm_caption, formatNumber(PAIR_TOLERANCE_MS / 1000.0, MetricDataType.FLOAT), pairs.points.size, pairs.unpaired, pairs.reverse),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------- time at each speed

@Composable
private fun SpeedBandsCard(time: SpeedBandTime?) {
    InsightCard(Modifier.testTag(SPEED_BANDS_TEST_TAG)) {
        Text(stringResource(R.string.analytics_patterns_bands_title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface)
        if (time == null) {
            Text(stringResource(R.string.analytics_patterns_bands_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@InsightCard
        }
        val bar = graphSeriesColor(1)
        SpeedBand.entries.forEach { band ->
            val share = time.share(band)
            val label = bandLabel(band)
            val percent = (share * 100).roundToInt()
            val value = stringResource(R.string.analytics_patterns_bands_value, percent, durationText((time.millisByBand[band] ?: 0L) / 1000))
            Row(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M),
            ) {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.width(BAND_LABEL_WIDTH))
                Box(Modifier.weight(1f).height(14.dp).clip(RoundedCornerShape(7.dp)).background(AuroColors.GaugeTrack)) {
                    if (share > 0) Box(Modifier.fillMaxWidth(share.toFloat().coerceIn(0.02f, 1f)).height(14.dp).background(bar, RoundedCornerShape(7.dp)))
                }
                Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(BAND_VALUE_WIDTH))
            }
        }
        Text(
            stringResource(
                R.string.analytics_patterns_bands_caption,
                durationText(time.totalMillis / 1000),
                durationText(time.spanMillis / 1000),
                MAX_READING_WEIGHT_MS / 1000,
                durationText(time.reverseMillis / 1000),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun bandLabel(band: SpeedBand): String = when (band) {
    SpeedBand.STOPPED -> stringResource(R.string.analytics_patterns_band_stopped)
    SpeedBand.OVER_100 -> stringResource(R.string.analytics_patterns_band_over, band.fromKmh.roundToInt())
    else -> stringResource(R.string.analytics_patterns_band_range, band.fromKmh.roundToInt(), band.toKmh!!.roundToInt())
}

private const val KMH = "km/h"
private const val RPM = "rpm"

const val SPEED_RPM_TEST_TAG: String = "patterns-speed-rpm"
const val SPEED_BANDS_TEST_TAG: String = "patterns-speed-bands"

/** Fewer pairs than this is not a pattern; the card says so instead of drawing two dots. */
const val MIN_SCATTER_POINTS: Int = 5
private val SCATTER_HEIGHT = 220.dp
private val BAND_LABEL_WIDTH = 136.dp
private val BAND_VALUE_WIDTH = 150.dp
