package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.DriverRosterBook
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.analytics.maintenanceStatus
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroIcons
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.analytics.theme.AuroType
import com.aurocopilot.ui.analytics.theme.statusColor
import java.time.Instant
import java.time.ZoneId

/** Where the overview's links lead — the shell maps these to its destinations. */
enum class OverviewLink { LIVE, DIAGNOSTICS, TRIPS, ACTIVITY }

const val OVERVIEW_SURFACE_TEST_TAG: String = "overview-surface"
const val CAR_SCENE_TEST_TAG: String = "car-scene"
/** Stable test tag for each Home "open" link. */
fun overviewLinkTestTag(link: OverviewLink): String = "overview-open-${link.name.lowercase()}"
/** One tag per part of the car. */
fun carPartTestTag(part: CarPart): String = "car-part-${part.name.lowercase()}"

/**
 * Home: the car, lit where it is telling us something, with its readings around it; under it the health headline (the
 * same [healthReport] Diagnostics shows) and the trip. Those fill the window without scrolling. The last 7 days and the
 * latest activity follow below.
 *
 * It computes no figure of its own. While the mode is restrictive only the glance readings and the warnings are shown.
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
    /** The driver's service list: Diagnostics counts it in the health headline, so Home must too. */
    maintenance: MaintenanceController? = null,
) {
    val readings by uiState.latestReadings.collectAsState()
    val drivingMode by uiState.drivingMode.collectAsState()
    val currentTrip by uiState.currentTrip.collectAsState()
    val recentTrips by uiState.recentTrips.collectAsState()
    val historyProblem by uiState.tripHistoryProblem.collectAsState()
    val historyProblemKind by uiState.tripHistoryProblemKind.collectAsState()
    val diagnostics by uiState.diagnostics.collectAsState()
    val services = maintenance?.log?.collectAsState()?.value?.items.orEmpty()
    val descriptors = uiState.availableMetrics
    val now = rememberTickingNow()
    val full = liveShowsFullView(drivingMode)
    val entries = activity?.entries?.collectAsState()?.value.orEmpty()
    val profiles = roster?.roster?.collectAsState()?.value?.profiles.orEmpty()

    BoxWithConstraints(modifier.testTag(OVERVIEW_SURFACE_TEST_TAG)) {
        // The first screen is exactly the window: the panels take what their words need and the car gets the rest.
        val firstScreen = if (constraints.hasBoundedHeight) maxHeight.coerceIn(FIRST_SCREEN_MIN_HEIGHT, FIRST_SCREEN_MAX_HEIGHT) else FIRST_SCREEN_MAX_HEIGHT
        DrivingModeLayout(drivingMode = drivingMode) {
            val glance = glanceMetrics(descriptors).map { it.id }.toSet()
            val parts = carParts(descriptors, readings, uiState.dataOrigin, now).filter { full || it.metricId in glance }
            val lines = warningLines(descriptors, readings, uiState.dataOrigin, now)
            val report = healthReport(
                descriptors, readings, uiState.dataOrigin, now, diagnostics,
                services.map { maintenanceStatus(it, currentOdometerKm(readings, now), today()) },
                tripFileProblem = historyProblem != null || historyProblemKind != null,
            )
            Column(Modifier.height(firstScreen), verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                if (descriptors.isEmpty()) {
                    DarkCar(
                        stringResource(if (uiState.dataOrigin == VehicleDataOrigin.INFO_ONLY) R.string.analytics_scene_no_vehicle else R.string.analytics_no_signals),
                        Modifier.weight(1f),
                    )
                } else {
                    CarWithReadings(parts, readings, now, Modifier.weight(1f), if (full) ({ onOpen(OverviewLink.LIVE) }) else null)
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                    HealthPanel(report.takeIf { full }, lines, Modifier.weight(1f).fillMaxHeight(), if (full) ({ onOpen(OverviewLink.DIAGNOSTICS) }) else null)
                    if (full) {
                        TripPanel(
                            trip = currentTrip ?: recentTrips.firstOrNull(),
                            historyFailed = historyProblem != null || historyProblemKind != null,
                            historyProblemKind = historyProblemKind,
                            zone = zone,
                            today = today(),
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            onOpen = { onOpen(OverviewLink.TRIPS) },
                        )
                    }
                }
            }

            if (!full) return@DrivingModeLayout

            if (recentTrips.isNotEmpty()) DailyDistanceCard(recentTrips, today(), zone)

            if (activity != null) {
                SectionScaffold(
                    R.string.analytics_home_activity,
                    if (entries.isEmpty()) stringResource(R.string.analytics_home_activity_none) else null,
                    action = if (entries.isNotEmpty()) ({
                        TextButton(
                            onClick = { onOpen(OverviewLink.ACTIVITY) },
                            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(overviewLinkTestTag(OverviewLink.ACTIVITY)),
                        ) { Text(stringResource(overviewLinkRes(OverviewLink.ACTIVITY)), style = MaterialTheme.typography.labelLarge) }
                    }) else null,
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
}

/** Who is driving, for Home's header. */
@Composable
fun ActiveDriver(roster: DriverRosterBook, modifier: Modifier = Modifier) {
    val active = roster.roster.collectAsState().value.active
    Text(
        active?.let { stringResource(R.string.analytics_home_driver, it.name) } ?: stringResource(R.string.analytics_home_no_driver),
        style = MaterialTheme.typography.labelMedium,
        color = if (active == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.testTag("overview-driver"),
    )
}

/** The unlit car and the reason there is nothing to light it. */
@Composable
fun DarkCar(reason: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().testTag(CAR_SCENE_TEST_TAG), horizontalAlignment = Alignment.CenterHorizontally) {
        CarScene(emptyList(), null, Modifier.fillMaxWidth().weight(1f))
        Text(
            reason,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = AuroSpacing.L, start = AuroSpacing.L, end = AuroSpacing.L),
        )
    }
}

@Composable
private fun CarWithReadings(
    parts: List<PartReading>,
    readings: Map<String, MetricValue>,
    now: Instant,
    modifier: Modifier,
    onOpen: (() -> Unit)?,
) {
    val (above, below) = parts.partition { it.part.ordinal < CarPart.ENERGY.ordinal }
    Column(modifier.fillMaxWidth().testTag(CAR_SCENE_TEST_TAG)) {
        ReadingRow(above, readings, now)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            CarScene(parts, parts.firstOrNull { it.part == CarPart.ENERGY }?.let { energyFraction(it, readings[it.metricId]) }, Modifier.fillMaxSize())
            if (onOpen != null) OpenArea(OverviewLink.LIVE, AuroShape.CardRadius, onOpen)
        }
        ReadingRow(below, readings, now)
    }
}

@Composable
private fun ReadingRow(parts: List<PartReading>, readings: Map<String, MetricValue>, now: Instant) {
    // Over the drawing: its light spills past its own box.
    Row(Modifier.fillMaxWidth().zIndex(1f), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
        parts.forEachIndexed { i, part ->
            val align = when {
                i == 0 -> Alignment.Start
                i == parts.lastIndex -> Alignment.End
                else -> Alignment.CenterHorizontally
            }
            Reading(part, readings[part.metricId], now, align)
        }
    }
}

/** One reading: the value over its name and its data status. With no value, the status stands where the value would. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RowScope.Reading(part: PartReading, reading: MetricValue?, now: Instant, align: Alignment.Horizontal) {
    val descriptor = part.descriptor
    val value = (reading as? MetricValue.Success)?.takeIf { part.light != PartLight.DARK && descriptor != null }
    Column(
        Modifier.weight(1f).heightIn(min = READING_ROW_HEIGHT).semantics(mergeDescendants = true) {}.testTag(carPartTestTag(part.part)),
        horizontalAlignment = align,
    ) {
        if (value != null && descriptor != null) {
            Text(
                readingText(value.value, descriptor),
                style = AuroType.Reading,
                color = when {
                    part.light == PartLight.DIM -> MaterialTheme.colorScheme.onSurfaceVariant
                    part.warned -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // One height for every value: an Urdu word falls back to a taller font and pushed its name down.
                modifier = Modifier.height(with(LocalDensity.current) { AuroType.Reading.lineHeight.toDp() }).wrapContentHeight(unbounded = true),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S, align),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PartName(part)
                StatusWord(part.status, if (part.light == PartLight.DIM) updatedText(value.timestamp, now) else stringResource(dataStatusLabelRes(part.status)))
            }
        } else {
            PartName(part)
            Text(
                stringResource(dataStatusLabelRes(part.status)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.testTag(dataStatusTestTag(part.status)),
                textAlign = if (align == Alignment.Start) TextAlign.Start else if (align == Alignment.End) TextAlign.End else TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PartName(part: PartReading) = Text(
    stringResource(carPartLabelRes(part)),
    style = MaterialTheme.typography.labelMedium,
    color = if (part.warned) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1,
)

@Composable
private fun StatusWord(status: DataStatus, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag(dataStatusTestTag(status))) {
        Box(Modifier.size(7.dp).background(statusColor(status), CircleShape))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The health headline in Diagnostics' own words, and under it the reasons for it. A car that offers neither warnings nor
 * codes is not "nothing reported"; it says only that. With no [report] (a restrictive mode) only the vehicle's own
 * warnings are stated.
 */
@Composable
private fun HealthPanel(report: HealthReport?, lines: List<WarningLine>, modifier: Modifier, onOpen: (() -> Unit)?) {
    val warnings = warningHeadline(lines)
    val alarm = report?.headline == HealthHeadline.ATTENTION
    val codes = report?.storedCodes ?: 0
    val nothingToAsk = report?.headline == HealthHeadline.NOTHING_REPORTED && report.warningSignals == 0 && report.storedCodes == null
    Panel(modifier, OverviewLink.DIAGNOSTICS, onOpen) {
        if (report != null && !nothingToAsk) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            Icon(
                AuroIcons.Diagnostics,
                contentDescription = null,
                tint = if (alarm) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Text(
                stringResource(healthHeadlineRes(report.headline)),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (alarm) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("overview-health-headline-${report.headline.name.lowercase()}"),
            )
        }
        if (codes > 0) {
            Text(
                stringResource(R.string.analytics_report_codes, codes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("overview-stored-codes"),
            )
            if (warnings != WarningHeadline.REPORTED) return@Panel
        }
        if (report?.headline == HealthHeadline.REVIEW && warnings != WarningHeadline.SOME_UNKNOWN) {
            val signals = report.staleSignals > 0 || report.missingSignals > 0
            // Only the trip file: the trip panel beside this one states it.
            if (!signals && report.servicesDueSoon == 0) return@Panel
            Text(
                if (signals) stringResource(R.string.analytics_report_signals, report.freshSignals, report.staleSignals, report.missingSignals)
                else stringResource(R.string.analytics_report_services, report.servicesOverdue, report.servicesDueSoon),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("overview-review-reason"),
            )
            return@Panel
        }
        val raised = lines.filter { it.state == WarningState.ACTIVE }.map { line -> warningLabelRes(line.metricId)?.let { stringResource(it) } ?: line.metricId }
        Text(
            text = when (warnings) {
                WarningHeadline.NO_WARNING_SIGNALS -> stringResource(R.string.analytics_home_warnings_none_offered)
                WarningHeadline.REPORTED -> stringResource(R.string.analytics_home_warnings_reported, raised.joinToString(stringResource(R.string.analytics_list_separator)))
                WarningHeadline.SOME_UNKNOWN -> stringResource(R.string.analytics_home_warnings_unknown)
                WarningHeadline.NOTHING_REPORTED -> stringResource(R.string.analytics_home_warnings_nothing)
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (warnings == WarningHeadline.REPORTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("overview-warning-headline-${warnings.name.lowercase()}"),
        )
    }
}

/** The trip in progress, else the latest one. A history that could not be read says so; it is never "no trips". */
@Composable
private fun TripPanel(
    trip: TripSummary?,
    historyFailed: Boolean,
    historyProblemKind: com.aurocopilot.domain.analytics.TripHistoryProblem?,
    zone: ZoneId,
    today: java.time.LocalDate,
    modifier: Modifier,
    onOpen: () -> Unit,
) {
    Panel(modifier, OverviewLink.TRIPS, onOpen.takeIf { trip != null }) {
        if (historyFailed) TripHistoryProblemLine(historyProblemKind, MaterialTheme.typography.labelSmall)
        if (trip == null) {
            if (!historyFailed) Text(stringResource(R.string.analytics_home_trip_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Panel
        }
        Row(Modifier.fillMaxWidth().testTag(TRIP_GLANCE_TEST_TAG), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                    Text(
                        stringResource(if (trip.isInProgress) R.string.analytics_trip_in_progress else R.string.analytics_trip_latest),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        modifier = Modifier.alignByBaseline(),
                    )
                    if (!trip.isInProgress) {
                        Text(
                            chromeShortDate(trip.startTime.atZone(zone).toLocalDate(), today),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L)) {
                    listOf(
                        trip.distanceKm?.let { stringResource(R.string.analytics_distance_km, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH,
                        trip.durationSeconds?.let { durationText(it) } ?: DASH,
                    ).forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1) }
                }
            }
            trip.drivingScore?.overall?.let { ScoreBadge(it) }
        }
    }
}

/** A panel: raised when it opens something, flat when it only says something. */
@Composable
private fun Panel(modifier: Modifier, link: OverviewLink, onOpen: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(AuroShape.CardRadius)
    Box(modifier.heightIn(min = PANEL_MIN_HEIGHT).clip(shape).background(if (onOpen != null) AuroColors.SurfaceRaised else AuroColors.Surface)) {
        if (onOpen != null) OpenArea(link, AuroShape.CardRadius, onOpen)
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth().padding(horizontal = AuroSpacing.L, vertical = AuroSpacing.S),
            verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs),
            content = content,
        )
    }
}

/** The press area under a panel's words: its own button, named for where it leads, so the words are still read one by one. */
@Composable
private fun BoxScope.OpenArea(link: OverviewLink, radius: androidx.compose.ui.unit.Dp, onOpen: () -> Unit) {
    val label = stringResource(overviewLinkRes(link))
    Box(
        Modifier
            .matchParentSize()
            .clip(RoundedCornerShape(radius))
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = label }
            .testTag(overviewLinkTestTag(link)),
    )
}

private val PANEL_MIN_HEIGHT = 96.dp
private val READING_ROW_HEIGHT = 62.dp
private val FIRST_SCREEN_MIN_HEIGHT = 330.dp
private val FIRST_SCREEN_MAX_HEIGHT = 560.dp
