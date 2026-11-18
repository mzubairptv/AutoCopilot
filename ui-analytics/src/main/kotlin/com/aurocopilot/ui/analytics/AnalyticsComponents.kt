package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.categoryColor
import java.time.Instant

/**
 * Small shared building blocks for the analytics cards. Kept package-internal so the cards
 * stay thin and the label/formatting rules live in exactly one place (per language, via
 * resources).
 */

/**
 * Section header for every cockpit surface. UI rung (ADR-090): a short accent bar and the title in
 * the on-surface colour. It used to be drawn in the scheme's `primary`, which in the shell theme was
 * the VERIFIED colour — every section title wore the one colour that means "done and verified".
 * A header is structure, not a verdict, so it now carries none. Marked as a heading for TalkBack.
 */
@Composable
internal fun AnalyticsSectionHeader(titleRes: Int, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Row(
        // ADR-144 (guardian F6): the heading is the TITLE, not the row, now that the row can also hold a link.
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Redesign rung (ADR-102): the bar wears the decorative brand gradient — still structure only.
        Box(
            Modifier
                .size(width = 4.dp, height = 22.dp)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(listOf(AuroColors.BrandStart, AuroColors.BrandEnd)),
                    RoundedCornerShape(2.dp),
                ),
        )
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 12.dp).weight(1f).semantics { heading() },
        )
        // ADR-144: an optional control at the header's end, so a "See all …" link costs no row of its own.
        action?.invoke()
    }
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

/** Category accent colors — the token table (OBD-UI plan P1), shared by cards, tiles and sparklines. */
internal fun categoryAccentColor(category: MetricCategory): Color = categoryColor(category)
