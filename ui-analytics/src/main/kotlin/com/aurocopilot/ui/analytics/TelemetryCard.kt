package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricValue
import java.time.Instant

/**
 * Glanceable card for one metric (post-Sprint-27 extension rung). Three honest states:
 * a value with its freshness, "no data yet", or an explicit unavailable/error reason —
 * never a misleading zero. The card renders a plain data snapshot; it holds no logic
 * beyond formatting and never reads a vehicle API.
 */
@Composable
fun TelemetryCard(
    descriptor: MetricDescriptor,
    reading: MetricValue?,
    trend: TrendDirection?,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    val accent = categoryAccentColor(descriptor.category)
    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 88.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 4.dp, height = 56.dp)
                    .background(accent, RoundedCornerShape(2.dp)),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = metricLabel(descriptor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MetricReading(descriptor = descriptor, reading = reading, trend = trend)
                reading?.let {
                    Text(
                        text = updatedText(it.timestamp, now),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isStale(it.timestamp, now)) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricReading(
    descriptor: MetricDescriptor,
    reading: MetricValue?,
    trend: TrendDirection?,
) {
    when (reading) {
        is MetricValue.Success -> {
            val value = reading.value
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = readingText(value, descriptor),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                trend?.let { TrendIndicator(it) }
            }
        }
        is MetricValue.Unavailable -> Text(
            text = stringResource(R.string.analytics_unavailable, reading.reason),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is MetricValue.Error -> Text(
            text = stringResource(
                R.string.analytics_unavailable,
                reading.error.type.name.lowercase().replace('_', ' '),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        null -> Text(
            text = stringResource(R.string.analytics_no_data),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A successful reading as display text: enum codes decoded through their own table (unknown codes shown as such), numbers formatted with their unit. */
@Composable
internal fun successText(value: Value, descriptor: MetricDescriptor): String {
    // An enum-coded signal reads as a NAME, not a quantity: the code is decoded through the
    // closed table, and a code the table does not know is SHOWN as such rather than
    // rounded into the nearest gear.
    if (descriptor.unit == ENUM_CODE_UNIT && value is Value.NumberValue) {
        // Each code signal is decoded with ITS OWN table (fuel/range/oil rung bug fix: everything
        // used to go through the gear table, so ignition ON read as "R").
        // Audit DC-3: a non-integer (or NaN) code is not truncated into a neighbouring name.
        val code = value.v.takeIf { !it.isNaN() && it % 1.0 == 0.0 }?.toLong()
        val decoded = if (code == null) null else when (codeTableFor(descriptor.id)) {
            CodeTable.GEAR -> GearLabels.labelFor(value.v)
            CodeTable.IGNITION -> ignitionLabelRes(code)?.let { stringResource(it) }
            CodeTable.OIL_LEVEL -> oilLevelLabelRes(code)?.let { stringResource(it) }
            null -> null
        }
        return decoded ?: stringResource(R.string.analytics_unknown_code, formatNumber(value.v, descriptor.dataType))
    }
    return when (value) {
        is Value.NumberValue -> {
            val display = displayNumber(value.v, descriptor.unit)
            formatNumber(display.value, descriptor.dataType)
        }
        is Value.StringValue -> value.v
        is Value.BooleanValue -> stringResource(
            if (value.v) R.string.analytics_on else R.string.analytics_off,
        )
        Value.NullValue -> "—"
    }
}

/**
 * The unit shown next to a numeric value: the descriptor's unit converted for display
 * (m/s → km/h), or nothing for non-numeric values. An enum-coded signal has no unit to
 * show — its label already carries the meaning, and printing "code" beside a gear would
 * be noise.
 */
@Composable
internal fun numberUnit(value: Value, descriptor: MetricDescriptor): String? {
    val number = value as? Value.NumberValue ?: return null
    if (descriptor.unit == ENUM_CODE_UNIT) return null
    return displayNumber(number.v, descriptor.unit).unit
}

/** A reading with its unit. In an Urdu line "22 °C" keeps that order instead of turning into "°C 22". */
@Composable
internal fun readingText(value: Value, descriptor: MetricDescriptor): String {
    val number = successText(value, descriptor)
    val joined = "$number ${numberUnit(value, descriptor) ?: return number}"
    return if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) keepLeftToRight(joined) else joined
}

/** [number] and its [unit], number first on a right-to-left page too. */
@Composable
internal fun amountText(number: String, unit: String?): String = if (unit == null) number else leftToRightHere("$number $unit")

/** A unit or an amount drawn on its own: on a right-to-left page "°C" would otherwise read "C°". */
@Composable
internal fun leftToRightHere(text: String): String =
    if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) keepLeftToRight(text) else text

/** Wraps [text] in a left-to-right isolate (U+2066 … U+2069). */
internal fun keepLeftToRight(text: String): String = "\u2066$text\u2069"

/** Trend arrow: ▲ rising, ▼ falling, ● steady — with a spoken-friendly description. */
@Composable
private fun TrendIndicator(trend: TrendDirection) {
    val (glyph, color) = when (trend) {
        TrendDirection.UP -> "▲" to MaterialTheme.colorScheme.tertiary
        TrendDirection.DOWN -> "▼" to MaterialTheme.colorScheme.error
        TrendDirection.STABLE -> "●" to MaterialTheme.colorScheme.outline
    }
    Text(
        text = " $glyph",
        style = MaterialTheme.typography.titleMedium,
        color = color,
    )
}
