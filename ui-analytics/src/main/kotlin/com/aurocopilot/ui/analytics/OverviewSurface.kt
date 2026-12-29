package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.DriverRosterBook
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import java.time.ZoneId

/** Where the overview's "Open" links lead — the shell maps these to its rail destinations. */
enum class OverviewLink { LIVE, DIAGNOSTICS, TRIPS, ACTIVITY }

const val OVERVIEW_SURFACE_TEST_TAG: String = "overview-surface"
/** Stable test tag for each Home "open" link. */
fun overviewLinkTestTag(link: OverviewLink): String = "overview-open-${link.name.lowercase()}"

/**
 * ADR-090: the Home overview — one glance at the car: the driver, the speed gauge and the key
 * signals (each with its data status), the vehicle-raised warnings headline (scoped, never "all
 * clear"), the current or latest trip, and the latest activity. It computes no figure of its own; while
 * the mode is restrictive it shows the glance set and the warnings only.
 *
 * ADR-144: while parked, a charted tile also draws its last two minutes as a shape ([sparkline], a
 * presentation of the live series, not a new figure), the trip is a compact strip, and the last 7 days'
 * distance (ADR-142's chart) follows it. The "See all …" links sit in their section headers.
 */
@Composable
fun OverviewSurface(
    uiState: AnalyticsUiState,
    modifier: Modifier = Modifier,
    roster: DriverRosterBook? = null,
    activity: ActivityBook? = null,
    onOpen: (OverviewLink) -> Unit = {},
    zone: ZoneId = ZoneId.systemDefault(),
    /** ADR-144: which calendar days the distance chart shows; tests pin it. */
    today: () -> java.time.LocalDate = { java.time.LocalDate.now() },
) {
    val readings by uiState.latestReadings.collectAsState()
    val drivingMode by uiState.drivingMode.collectAsState()
    val currentTrip by uiState.currentTrip.collectAsState()
    val recentTrips by uiState.recentTrips.collectAsState()
    val historyProblem by uiState.tripHistoryProblem.collectAsState()
    val historyProblemKind by uiState.tripHistoryProblemKind.collectAsState()
    val series by uiState.series.collectAsState()
    val descriptors = uiState.availableMetrics
    val now = rememberTickingNow()
    val status = { d: com.aurocopilot.domain.analytics.MetricDescriptor -> dataStatusOf(true, readings[d.id], uiState.dataOrigin, now) }
    val full = liveShowsFullView(drivingMode)
    val driver = roster?.roster?.collectAsState()?.value?.active
    val entries = activity?.entries?.collectAsState()?.value.orEmpty()
    val profiles = roster?.roster?.collectAsState()?.value?.profiles.orEmpty()

    // A text link that NAMES where it leads. ADR-144: it sits at the end of its section's header instead
    // of on a row of its own; the 76 dp touch floor holds.
    @Composable
    fun OpenLink(link: OverviewLink) {
        TextButton(
            onClick = { onOpen(link) },
            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(overviewLinkTestTag(link)),
        ) {
            Text(stringResource(overviewLinkRes(link)), style = MaterialTheme.typography.labelLarge)
        }
    }

    DrivingModeLayout(drivingMode = drivingMode, modifier = modifier.testTag(OVERVIEW_SURFACE_TEST_TAG)) {
        if (roster != null) {
            Line(
                driver?.let { stringResource(R.string.analytics_home_driver, it.name) } ?: stringResource(R.string.analytics_home_no_driver),
                muted = driver == null,
                modifier = Modifier.testTag("overview-driver"),
            )
        }

        // At a glance: the hero gauge beside the key tiles (glance set only while driving).
        val hero = overviewHeroGauge(descriptors)
        val tiles = if (full) overviewTiles(descriptors) else glanceMetrics(descriptors).filter { it.id != hero?.id }
        // ADR-144: a tile's two-minute shape, only while parked (the driving glance stays figures only) and
        // only for a quantity worth charting (an enum code has no slope).
        val chartable = chartableMetrics(descriptors).map { it.id }.toSet()
        val nowMs = now.toEpochMilli()
        fun sparkFor(d: com.aurocopilot.domain.analytics.MetricDescriptor) =
            if (full && d.id in chartable) sparkline(series[d.id], nowMs) else null
        SectionScaffold(
            R.string.analytics_home_at_a_glance,
            if (hero == null && tiles.isEmpty()) stringResource(R.string.analytics_no_signals) else null,
            action = if (full) ({ OpenLink(OverviewLink.LIVE) }) else null,
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = maxWidth >= WIDE_LAYOUT
                Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M), verticalAlignment = Alignment.Top) {
                    hero?.let { d ->
                        gaugeScaleFor(d)?.let { scale ->
                            RadialGauge(d, scale, readings[d.id], status(d), Modifier.weight(if (wide) 1f else 1.2f))
                        }
                    }
                    if (tiles.isNotEmpty()) {
                        Column(Modifier.weight(if (wide) 2f else 1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                            tiles.chunked(if (wide) 2 else 1).forEach { row ->
                                // ADR-144: a last, single tile spans its row rather than leaving a hole beside it.
                                Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                                    row.forEach { d -> MetricTile(d, readings[d.id], status(d), Modifier.weight(1f), spark = sparkFor(d)) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Warnings: only what the VEHICLE raises, with a scoped headline.
        val lines = warningLines(descriptors, readings, uiState.dataOrigin, now)
        SectionScaffold(
            R.string.analytics_home_warnings,
            null,
            action = if (full && lines.isNotEmpty()) ({ OpenLink(OverviewLink.DIAGNOSTICS) }) else null,
        ) {
            val headline = warningHeadline(lines)
            // Redesign rung (ADR-102): the headline sits in a card with the diagnostics glyph. The
            // glyph is neutral unless the vehicle REPORTED a warning — no all-clear colour exists.
            androidx.compose.material3.Card(
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(AuroShape.CardRadius),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(AuroSpacing.L),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M),
                ) {
                    androidx.compose.material3.Icon(
                        com.aurocopilot.ui.analytics.theme.AuroIcons.Diagnostics,
                        contentDescription = null,
                        tint = if (headline == WarningHeadline.REPORTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = when (headline) {
                            WarningHeadline.NO_WARNING_SIGNALS -> stringResource(R.string.analytics_home_warnings_none_offered)
                            WarningHeadline.REPORTED -> stringResource(R.string.analytics_home_warnings_reported, lines.count { it.state == WarningState.ACTIVE })
                            WarningHeadline.SOME_UNKNOWN -> stringResource(R.string.analytics_home_warnings_unknown)
                            WarningHeadline.NOTHING_REPORTED -> stringResource(R.string.analytics_home_warnings_nothing)
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (headline == WarningHeadline.REPORTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f).testTag("overview-warning-headline-${headline.name.lowercase()}"),
                    )
                }
            }
        }

        if (!full) return@DrivingModeLayout

        // Trip: the one in progress, else the latest completed one.
        val trip = currentTrip ?: recentTrips.firstOrNull()
        val historyFailed = historyProblem != null || historyProblemKind != null
        // ADR-144: a compact strip (the full list stays on Trips), then the last 7 days' distance.
        SectionScaffold(
            R.string.analytics_home_trip,
            if (trip == null && !historyFailed) stringResource(R.string.analytics_home_trip_none) else null,
            action = if (trip != null) ({ OpenLink(OverviewLink.TRIPS) }) else null,
        ) {
            if (historyFailed) TripHistoryProblemLine(historyProblemKind)
            trip?.let { TripGlanceCard(it, zone) }
        }
        if (recentTrips.isNotEmpty()) DailyDistanceCard(recentTrips, today(), zone)

        if (activity != null) {
            SectionScaffold(
                R.string.analytics_home_activity,
                if (entries.isEmpty()) stringResource(R.string.analytics_home_activity_none) else null,
                action = if (entries.isNotEmpty()) ({ OpenLink(OverviewLink.ACTIVITY) }) else null,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                    entries.take(OVERVIEW_ACTIVITY_ROWS).forEach { entry ->
                        ActivityRow(entry, profiles.firstOrNull { it.id == entry.profileId }?.name, zone)
                    }
                }
            }
        }
    }
}
