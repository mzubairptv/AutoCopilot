package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDescriptor
import java.time.Instant

/**
 * Small shared building blocks for the analytics cards. Kept package-internal so the cards
 * stay thin and the label/formatting rules live in exactly one place (per language, via
 * resources).
 */

/** Section header for the dashboard's overview → metrics → trip → charts → insights → health flow. */
@Composable
internal fun AnalyticsSectionHeader(titleRes: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(titleRes),
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 2.dp),
    )
}

/** Localized metric label; falls back to the descriptor's own label for unknown ids. */
@Composable
internal fun metricLabel(descriptor: MetricDescriptor): String =
    metricLabelRes(descriptor.id)?.let { stringResource(it) } ?: descriptor.label

/** Localized "updated …" line; appends the stale marker once a reading ages past [STALE_AFTER]. */
@Composable
internal fun updatedText(timestamp: Instant, now: Instant): String {
    val update = relativeUpdate(timestamp, now)
    val base = when (update.unit) {
        RelativeUnit.JUST_NOW -> stringResource(R.string.analytics_updated_just_now)
        RelativeUnit.SECONDS -> stringResource(R.string.analytics_updated_seconds, update.amount)
        RelativeUnit.MINUTES -> stringResource(R.string.analytics_updated_minutes, update.amount)
        RelativeUnit.HOURS -> stringResource(R.string.analytics_updated_hours, update.amount)
        RelativeUnit.DAYS -> stringResource(R.string.analytics_updated_days, update.amount)
    }
    return if (isStale(timestamp, now)) "$base — ${stringResource(R.string.analytics_stale)}" else base
}

/** Duration in the display convention: seconds under a minute, else minutes, else h + min. */
@Composable
internal fun durationText(seconds: Long): String = when {
    seconds < 60 -> stringResource(R.string.analytics_duration_seconds, seconds)
    seconds < 3600 -> stringResource(R.string.analytics_duration_minutes, seconds / 60)
    else -> stringResource(
        R.string.analytics_duration_hours,
        seconds / 3600,
        (seconds % 3600) / 60,
    )
}

/** Category accent colors — one palette shared by the metric cards and the sparklines. */
internal fun categoryAccentColor(category: MetricCategory): Color = when (category) {
    MetricCategory.POWERTRAIN -> Color(0xFFEF5350)
    MetricCategory.ENERGY -> Color(0xFF66BB6A)
    MetricCategory.HVAC -> Color(0xFF64B5F6)
    MetricCategory.AUDIO -> Color(0xFFBA68C8)
    MetricCategory.CHASSIS -> Color(0xFFFFA726)
    MetricCategory.TRIP -> Color(0xFF4DB6AC)
    MetricCategory.ENVIRONMENT -> Color(0xFF81C784)
    MetricCategory.OTHER -> Color(0xFF9E9E9E)
}
