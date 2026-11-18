package com.aurocopilot.ui.analytics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.ui.analytics.theme.AuroAlpha
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.analytics.theme.graphSeriesColor
import com.aurocopilot.ui.analytics.theme.scoreBandColor
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle as DateTextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Trip-insights rung (ADR-142): the Trips screen's charts. Each card draws only what the pure models
 * in TripInsights.kt return, states how many trips it covers, and has a stated empty state.
 */

/** The card every insight renders in: the cockpit's raised surface, hairline border and padding. */
@Composable
internal fun InsightCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Column(Modifier.fillMaxWidth().padding(AuroSpacing.L), verticalArrangement = Arrangement.spacedBy(AuroSpacing.S), content = content)
    }
}

/** A card's small heading. */
@Composable
private fun InsightTitle(textRes: Int) {
    Text(
        stringResource(textRes),
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** Secondary card text. */
@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

// ---------------------------------------------------------------------- the four headline tiles

/**
 * The trip computer as four tiles: trips, distance, driving time and average score. A total that no
 * trip carried shows a dash and says so — never a zero.
 */
@Composable
internal fun TripKpiRow(totals: TripTotals) {
    val none = stringResource(R.string.analytics_kpi_none)
    val km = stringResource(R.string.analytics_unit_km)
    BoxWithConstraints(Modifier.fillMaxWidth().testTag(TRIP_TOTALS_TEST_TAG)) {
        val tiles: List<@Composable (Modifier) -> Unit> = listOf(
            { m ->
                KpiTile(m, R.string.analytics_kpi_trips, totals.trips.toString(), null, stringResource(R.string.analytics_kpi_trips_sub), graphSeriesColor(1))
            },
            { m ->
                KpiTile(
                    m, R.string.analytics_kpi_distance,
                    totals.totalKm?.let { formatNumber(it, MetricDataType.FLOAT) } ?: DASH,
                    totals.totalKm?.let { km },
                    if (totals.totalKm != null) stringResource(R.string.analytics_kpi_distance_sub, totals.tripsWithDistance, totals.trips) else none,
                    graphSeriesColor(0),
                )
            },
            { m ->
                KpiTile(
                    m, R.string.analytics_kpi_time,
                    totals.totalSeconds?.let { durationText(it) } ?: DASH,
                    null,
                    if (totals.totalSeconds != null) stringResource(R.string.analytics_kpi_time_sub, totals.tripsWithDuration, totals.trips) else none,
                    graphSeriesColor(2),
                )
            },
            { m ->
                val avg = totals.averageScore
                KpiTile(
                    m, R.string.analytics_kpi_score,
                    avg?.let { formatNumber(it, MetricDataType.INT) } ?: DASH,
                    avg?.let { stringResource(scoreBandLabelRes(scoreBand(it))) },
                    if (avg != null) stringResource(R.string.analytics_kpi_score_sub, totals.scoredTrips, totals.trips) else none,
                    avg?.let { scoreBandColor(scoreBand(it)) } ?: AuroColors.Outline,
                )
            },
        )
        val perRow = if (maxWidth >= KPI_FOUR_ACROSS) 4 else 2
        Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            tiles.chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                    row.forEach { tile -> tile(Modifier.weight(1f).fillMaxHeight()) }
                }
            }
        }
    }
}

@Composable
private fun KpiTile(modifier: Modifier, labelRes: Int, value: String, unit: String?, sub: String?, accent: Color) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Column(Modifier.fillMaxWidth().padding(AuroSpacing.L), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                Box(Modifier.size(10.dp).background(accent, CircleShape))
                Text(stringResource(labelRes), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                Text(value, style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface)
                unit?.let {
                    Text(it, style = MaterialTheme.typography.titleSmall, color = readableOnDark(accent), modifier = Modifier.padding(bottom = AuroSpacing.Xs))
                }
            }
            sub?.let { Muted(it) }
        }
    }
}

// ---------------------------------------------------------------------- distance per day

/** Distance per calendar day over the last week: bars, a ring for "no trip", a grey dash for "no distance". */
@Composable
internal fun DailyDistanceCard(trips: List<TripSummary>, today: LocalDate, zone: ZoneId, modifier: Modifier = Modifier) {
    val days = dailyDistance(trips, today, zone)
    val km = stringResource(R.string.analytics_unit_km)
    // Observable: the day names follow a language switch made while the screen is open.
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val noTrip = stringResource(R.string.analytics_daily_no_trip)
    val noFigure = stringResource(R.string.analytics_daily_no_figure)
    val labels = days.map { it.date.dayOfWeek.getDisplayName(DateTextStyle.SHORT, locale) }
    val dayEntry = stringResource(R.string.analytics_daily_a11y_day)
    val kmValue = stringResource(R.string.analytics_daily_a11y_km)
    val described = stringResource(
        R.string.analytics_daily_a11y,
        days.zip(labels).joinToString(stringResource(R.string.analytics_list_separator)) { (d, label) ->
            val what = when (d.kind) {
                DayDistanceKind.NO_TRIP -> noTrip
                DayDistanceKind.NO_FIGURE -> noFigure
                DayDistanceKind.VALUE -> String.format(locale, kmValue, formatNumber(d.km ?: 0.0, MetricDataType.FLOAT), km)
            }
            String.format(locale, dayEntry, label, what)
        },
    )
    val measurer = rememberTextMeasurer()
    val axisStyle = TextStyle(color = AuroColors.OnSurfaceVariant, fontSize = 12.sp)
    val todayStyle = axisStyle.copy(color = AuroColors.OnSurface, fontWeight = FontWeight.SemiBold)
    val valueStyle = TextStyle(color = AuroColors.OnSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    val maxKm = days.mapNotNull { it.km }.maxOrNull()?.takeIf { it > 0.0 }
    val barColor = graphSeriesColor(0)
    val grid = AuroColors.Outline.copy(alpha = AuroAlpha.TINT)

    InsightCard(modifier.testTag(DAILY_DISTANCE_TEST_TAG)) {
        InsightTitle(R.string.analytics_daily_header)
        if (days.any { it.kind != DayDistanceKind.NO_TRIP }) Canvas(Modifier.fillMaxWidth().height(DAILY_CHART_HEIGHT).semantics { contentDescription = described }) {
            val bottomGutter = 24.dp.toPx()
            val topGutter = 20.dp.toPx()
            val plotH = size.height - bottomGutter - topGutter
            val baseY = topGutter + plotH
            val slot = size.width / days.size
            val barW = slot * 0.5f
            drawLine(grid, Offset(0f, baseY), Offset(size.width, baseY), strokeWidth = 1.dp.toPx())
            drawLine(grid, Offset(0f, topGutter), Offset(size.width, topGutter), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            days.forEachIndexed { i, d ->
                val cx = slot * i + slot / 2f
                when (d.kind) {
                    DayDistanceKind.NO_TRIP -> drawCircle(AuroColors.Outline, radius = 4.dp.toPx(), center = Offset(cx, baseY - 6.dp.toPx()), style = Stroke(1.5.dp.toPx()))
                    DayDistanceKind.NO_FIGURE -> drawLine(
                        AuroColors.Outline, Offset(cx - barW / 2f, baseY - 3.dp.toPx()), Offset(cx + barW / 2f, baseY - 3.dp.toPx()),
                        strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                    )
                    DayDistanceKind.VALUE -> {
                        val dayKm = d.km ?: 0.0
                        val fr = if (maxKm == null) 0f else (dayKm / maxKm).toFloat().coerceIn(0f, 1f)
                        val h = (fr * plotH).coerceAtLeast(2.dp.toPx())
                        drawRoundRect(barColor, topLeft = Offset(cx - barW / 2f, baseY - h), size = Size(barW, h), cornerRadius = CornerRadius(6.dp.toPx()))
                        val text = formatNumber(dayKm, MetricDataType.FLOAT) + if (d.partial) "*" else ""
                        val layout = measurer.measure(text, valueStyle)
                        drawText(layout, topLeft = Offset(cx - layout.size.width / 2f, baseY - h - layout.size.height - 2.dp.toPx()))
                    }
                }
                val layout = measurer.measure(labels[i], if (i == days.lastIndex) todayStyle else axisStyle)
                drawText(layout, topLeft = Offset(cx - layout.size.width / 2f, baseY + 4.dp.toPx()))
            }
        }
        val withValue = days.filter { it.kind == DayDistanceKind.VALUE }
        Text(
            if (withValue.isEmpty()) stringResource(R.string.analytics_daily_week_none)
            else stringResource(
                R.string.analytics_daily_week,
                formatNumber(withValue.sumOf { it.km!! }, MetricDataType.FLOAT),
                days.count { it.kind != DayDistanceKind.NO_TRIP },
                days.size,
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (days.any { it.partial }) Muted(stringResource(R.string.analytics_daily_partial))
        Muted(stringResource(R.string.analytics_daily_caption))
    }
}

// ---------------------------------------------------------------------- moving vs idle

/** Moving and idle time as a ring, with the idle share in its centre and the covered trips stated. */
@Composable
internal fun TimeSplitCard(trips: List<TripSummary>, modifier: Modifier = Modifier) {
    val split = timeSplit(trips)
    InsightCard(modifier.testTag(TIME_SPLIT_TEST_TAG)) {
        InsightTitle(R.string.analytics_split_header)
        if (split == null) {
            Muted(stringResource(R.string.analytics_split_none))
            return@InsightCard
        }
        val fraction = split.idleFraction
        if (fraction == null) {
            Muted(stringResource(R.string.analytics_split_zero))
            Muted(stringResource(R.string.analytics_split_coverage, split.trips, split.ofTrips))
            return@InsightCard
        }
        val percent = (fraction * 100).roundToInt()
        val moving = durationText(split.movingSeconds)
        val idle = durationText(split.idleSeconds)
        val described = stringResource(R.string.analytics_split_a11y, moving, idle, percent.toString())
        val measurer = rememberTextMeasurer()
        val bigStyle = TextStyle(color = AuroColors.OnSurface, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        val smallStyle = TextStyle(color = AuroColors.OnSurfaceVariant, fontSize = 13.sp)
        val idleWord = stringResource(R.string.analytics_split_idle_share)
        val percentText = stringResource(R.string.analytics_split_percent, percent)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L)) {
            Canvas(Modifier.size(RING_SIZE).semantics { contentDescription = described }) {
                val stroke = 16.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val topLeft = Offset(inset, inset)
                val idleSweep = (360f * fraction).toFloat()
                drawArc(SPLIT_MOVING, startAngle = -90f + idleSweep, sweepAngle = 360f - idleSweep, useCenter = false, topLeft = topLeft, size = arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
                if (idleSweep > 0f) {
                    drawArc(SPLIT_IDLE, startAngle = -90f, sweepAngle = idleSweep, useCenter = false, topLeft = topLeft, size = arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
                }
                val big = measurer.measure(percentText, bigStyle)
                val small = measurer.measure(idleWord, smallStyle)
                val total = big.size.height + small.size.height
                drawText(big, topLeft = Offset(center.x - big.size.width / 2f, center.y - total / 2f))
                drawText(small, topLeft = Offset(center.x - small.size.width / 2f, center.y - total / 2f + big.size.height))
            }
            Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                LegendLine(SPLIT_MOVING, stringResource(R.string.analytics_split_moving, moving))
                LegendLine(SPLIT_IDLE, stringResource(R.string.analytics_split_idle, idle))
            }
        }
        Muted(stringResource(R.string.analytics_split_coverage, split.trips, split.ofTrips))
        if (split.skipped > 0) Muted(stringResource(R.string.analytics_split_skipped, split.skipped))
    }
}

@Composable
private fun LegendLine(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
        Box(Modifier.size(12.dp).background(color, RoundedCornerShape(3.dp)))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

// ---------------------------------------------------------------------- habits

/** Hard brakings and accelerations per 100 km, shown only once enough distance is recorded. */
@Composable
internal fun HabitsCard(trips: List<TripSummary>, modifier: Modifier = Modifier) {
    val habits = habitRates(trips)
    InsightCard(modifier.testTag(HABITS_TEST_TAG)) {
        InsightTitle(R.string.analytics_habits_header)
        if (habits == null) {
            Muted(stringResource(R.string.analytics_habits_none))
            return@InsightCard
        }
        val km = formatNumber(habits.km, MetricDataType.FLOAT)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L)) {
            HabitColumn(Modifier.weight(1f), R.string.analytics_hard_brakings, habits.brakingsPer100Km, habits.hardBrakings, km)
            HabitColumn(Modifier.weight(1f), R.string.analytics_hard_accelerations, habits.accelerationsPer100Km, habits.hardAccelerations, km)
        }
        if (!habits.enoughDistance) {
            Muted(stringResource(R.string.analytics_habits_short, formatNumber(MIN_RATE_KM, MetricDataType.INT), km))
        }
        Muted(stringResource(R.string.analytics_habits_coverage, habits.trips, habits.ofTrips))
    }
}

@Composable
private fun HabitColumn(modifier: Modifier, labelRes: Int, rate: Double?, count: Int, km: String) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
        Text(stringResource(labelRes), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rate != null) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                Text(formatNumber(rate, MetricDataType.FLOAT), style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.analytics_habits_per_100), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = AuroSpacing.Xs))
            }
        }
        Text(stringResource(R.string.analytics_habits_counted, count, km), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

// ---------------------------------------------------------------------- the trend line

/**
 * One figure across the recent trips as a line: labelled gridlines, a filled point per trip, a break
 * and a grey ring at the baseline for a trip with no value, and the newest point ringed. A score also
 * marks its band thresholds.
 */
@Composable
internal fun TrendLineChart(metric: TripTrendMetric, values: List<Double?>, modifier: Modifier = Modifier) {
    val axis = trendAxis(metric, values)
    val points = trendPoints(values, axis)
    val runs = trendRuns(points)
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = AuroColors.Outline, fontSize = 11.sp)
    val grid = AuroColors.Outline.copy(alpha = AuroAlpha.TINT)
    val line = graphSeriesColor(0)
    val bands = if (metric == TripTrendMetric.SCORE) {
        listOf(
            SCORE_BAND_EXCELLENT_FROM to stringResource(R.string.analytics_band_excellent),
            SCORE_BAND_GOOD_FROM to stringResource(R.string.analytics_band_good),
            SCORE_BAND_FAIR_FROM to stringResource(R.string.analytics_band_fair),
        )
    } else {
        emptyList()
    }
    val dataType = if (metric == TripTrendMetric.SCORE) MetricDataType.INT else MetricDataType.FLOAT
    Canvas(modifier.fillMaxWidth().height(TREND_CHART_HEIGHT)) {
        val leftGutter = 36.dp.toPx()
        val rightGutter = if (bands.isEmpty()) 8.dp.toPx() else 72.dp.toPx()
        val topPad = 8.dp.toPx()
        val plotW = size.width - leftGutter - rightGutter
        val plotH = size.height - topPad * 2
        fun y(fr: Float) = topPad + plotH * (1f - fr)
        val slot = if (values.size > 1) plotW / (values.size - 1) else 0f
        fun x(i: Int) = if (values.size > 1) leftGutter + slot * i else leftGutter + plotW / 2f

        axis.ticks.forEach { t ->
            val yy = y(yFraction(t, axis))
            drawLine(grid, Offset(leftGutter, yy), Offset(leftGutter + plotW, yy), strokeWidth = 1f)
            val layout = measurer.measure(formatNumber(t, dataType), labelStyle)
            drawText(layout, topLeft = Offset(leftGutter - layout.size.width - 6.dp.toPx(), yy - layout.size.height / 2f))
        }
        bands.forEach { (from, label) ->
            val yy = y(yFraction(from, axis))
            val c = scoreBandColor(scoreBand(from))
            drawLine(c.copy(alpha = 0.6f), Offset(leftGutter, yy), Offset(leftGutter + plotW, yy), strokeWidth = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            val layout = measurer.measure(label, labelStyle.copy(color = AuroColors.OnSurfaceVariant))
            drawText(layout, topLeft = Offset(leftGutter + plotW + 6.dp.toPx(), yy - layout.size.height / 2f))
        }
        runs.forEach { run ->
            val path = Path()
            val fill = Path()
            run.forEachIndexed { k, p ->
                val px = x(p.index)
                val py = y(p.fraction!!)
                if (k == 0) {
                    path.moveTo(px, py)
                    fill.moveTo(px, y(0f))
                    fill.lineTo(px, py)
                } else {
                    path.lineTo(px, py)
                    fill.lineTo(px, py)
                }
            }
            fill.lineTo(x(run.last().index), y(0f))
            fill.close()
            if (run.size > 1) {
                drawPath(fill, Brush.verticalGradient(listOf(line.copy(alpha = 0.28f), Color.Transparent), startY = topPad, endY = y(0f)))
                drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        points.forEach { p ->
            val px = x(p.index)
            if (p.fraction == null) {
                drawCircle(AuroColors.Outline, radius = 4.dp.toPx(), center = Offset(px, y(0f)), style = Stroke(1.5.dp.toPx()))
            } else {
                drawCircle(line, radius = 4.5.dp.toPx(), center = Offset(px, y(p.fraction)))
            }
        }
        points.lastOrNull { it.fraction != null }?.let { p ->
            val c = Offset(x(p.index), y(p.fraction!!))
            drawCircle(line.copy(alpha = 0.25f), radius = 10.dp.toPx(), center = c)
            drawCircle(AuroColors.OnSurface, radius = 3.dp.toPx(), center = c)
        }
    }
}

// ---------------------------------------------------------------------- ADR-144: the trip glance

/**
 * Home's trip strip: the open or latest trip, when it started, four figures in a row and its score
 * badge. A figure the trip did not record is a dash, never a zero; the full list stays on Trips.
 */
@Composable
internal fun TripGlanceCard(trip: TripSummary, zone: ZoneId, modifier: Modifier = Modifier) {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val started = java.time.format.DateTimeFormatter
        .ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT)
        .withLocale(locale)
        .withZone(zone)
        .format(trip.startTime)
    InsightCard(modifier.testTag(TRIP_GLANCE_TEST_TAG)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                Text(
                    stringResource(if (trip.isInProgress) R.string.analytics_trip_in_progress else R.string.analytics_trip_latest),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Muted(started)
            }
            trip.drivingScore?.overall?.let { ScoreBadge(it) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L)) {
            GlanceStat(
                Modifier.weight(1f), R.string.analytics_distance,
                trip.distanceKm?.let { stringResource(R.string.analytics_distance_km, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH,
            )
            GlanceStat(Modifier.weight(1f), R.string.analytics_duration, trip.durationSeconds?.let { durationText(it) } ?: DASH)
            GlanceStat(
                Modifier.weight(1f), R.string.analytics_avg_speed,
                trip.avgSpeedKph?.let { stringResource(R.string.analytics_speed_kph, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH,
            )
            GlanceStat(Modifier.weight(1f), R.string.analytics_idle_time, trip.idleSeconds?.let { durationText(it) } ?: DASH)
        }
    }
}

@Composable
private fun GlanceStat(modifier: Modifier, labelRes: Int, value: String) {
    // Guardian F7: one announcement per figure, and a value too wide for its column ends in an ellipsis.
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
        Text(
            stringResource(labelRes), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        Text(
            value, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/**
 * A driving score as a badge in its band colour, with the band word under it; text that passes 4.5:1 on
 * every band (ADR-142 F5), and one announcement for the badge and its word.
 */
@Composable
internal fun ScoreBadge(overall: Double) {
    val band = scoreBand(overall)
    val fill = scoreBandColor(band)
    val label = stringResource(R.string.analytics_trip_score_line, formatNumber(overall, MetricDataType.INT), stringResource(scoreBandLabelRes(band)))
    Column(
        Modifier.clearAndSetSemantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs),
    ) {
        Box(Modifier.background(fill, RoundedCornerShape(AuroShape.ChipRadius)).padding(horizontal = AuroSpacing.M, vertical = AuroSpacing.Xs)) {
            Text(formatNumber(overall, MetricDataType.INT), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = badgeTextColor(fill))
        }
        Text(stringResource(scoreBandLabelRes(band)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

const val TRIP_GLANCE_TEST_TAG: String = "home-trip-glance"
const val DAILY_DISTANCE_TEST_TAG: String = "trips-daily-distance"
const val TIME_SPLIT_TEST_TAG: String = "trips-time-split"
const val HABITS_TEST_TAG: String = "trips-habits"

private val KPI_FOUR_ACROSS = 760.dp
private val DAILY_CHART_HEIGHT = 190.dp
private val TREND_CHART_HEIGHT = 180.dp
private val RING_SIZE = 132.dp

/** Moving in a plotted-series colour; idle in the neutral token — idling is not a warning, so it takes no verdict colour. */
private val SPLIT_MOVING = graphSeriesColor(1)
private val SPLIT_IDLE = AuroColors.Neutral

/** WCAG contrast ratio between two colours (1 to 21). */
internal fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + CONTRAST_OFFSET) / (minOf(la, lb) + CONTRAST_OFFSET)
}

/** White or near-black text on [background], whichever contrasts more (the FAIR orange needs dark text). */
internal fun badgeTextColor(background: Color): Color =
    if (contrastRatio(Color.White, background) >= contrastRatio(AuroColors.Background, background)) Color.White else AuroColors.Background

private const val CONTRAST_OFFSET: Float = 0.05f

/** An accent lifted toward white so it reads as text on the dark card (the band colours are dark fills). */
internal fun readableOnDark(accent: Color): Color = androidx.compose.ui.graphics.lerp(accent, Color.White, READABLE_LIFT)

private const val READABLE_LIFT: Float = 0.45f
