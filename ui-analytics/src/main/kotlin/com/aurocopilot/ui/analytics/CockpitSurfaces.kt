package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import java.time.Instant
import kotlinx.coroutines.delay

/**
 * OBD-UI plan P3/P4: the cockpit's vehicle surfaces — Live, Diagnostics, Trips — built from the
 * dashboard's existing cards plus the gauges and tiles. Like [AnalyticsDashboard] they read the
 * state holder's ports only, collect each flow once, and hand plain data to the cards.
 *
 * Every value is drawn with its [DataStatus]; a metric the vehicle does not publish is listed as
 * "not available to this app", never drawn as zero. Unless the car is PARKED, Live shows only the
 * glance tiles: no gauges and no charts ([liveShowsFullView]).
 */
@Composable
fun LiveSurface(uiState: AnalyticsUiState, modifier: Modifier = Modifier, pins: PinnedSignalsController? = null) {
    val readings by uiState.latestReadings.collectAsState()
    val series by uiState.series.collectAsState()
    val drivingMode by uiState.drivingMode.collectAsState()
    val descriptors = uiState.availableMetrics
    val now = rememberTickingNow()
    val status = { d: MetricDescriptor -> dataStatusOf(true, readings[d.id], uiState.dataOrigin, now) }
    val aggregates by uiState.aggregates.collectAsState()
    // Dashboard-features rung: the tile the driver opened (by id, so it survives recreation).
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    DrivingModeLayout(drivingMode = drivingMode, modifier = modifier.testTag(LIVE_SURFACE_TEST_TAG)) {
        if (descriptors.isEmpty()) {
            SectionScaffold(R.string.analytics_all_signals, stringResource(R.string.analytics_no_signals)) {}
            return@DrivingModeLayout
        }
        if (!liveShowsFullView(drivingMode)) {
            SectionScaffold(R.string.analytics_glance, null) {
                TileGrid(glanceMetrics(descriptors), readings, status, columns = MAX_GLANCE_TILES)
            }
            return@DrivingModeLayout
        }
        // A detail is a parked-only reading surface: it opens only from the full view above.
        val selected = descriptors.firstOrNull { it.id == selectedId }
        if (selected != null) {
            SensorDetail(
                descriptor = selected,
                reading = readings[selected.id],
                status = status(selected),
                aggregate = aggregates[selected.id],
                series = series[selected.id],
                origin = uiState.dataOrigin,
                now = now,
                onBack = { selectedId = null },
                pinAction = pins?.let { p -> { PinToggle(p, selected.id) } },
            )
            return@DrivingModeLayout
        }

        // ADR-167: a signal stands once on this page: pinned, else as a dial, else as a tile. The tiles' lines are the
        // last two minutes; the full charts are one tab away.
        val spark = { d: MetricDescriptor -> if (chartableMetrics(listOf(d)).isEmpty()) null else sparkline(series[d.id], now.toEpochMilli()) }
        val pinnedShown = pins?.pins?.collectAsState()?.value?.pinnedMetricIds.orEmpty().toSet()

        // Favourites rung: the driver's pinned signals first (parked view only; the driving glance
        // above stays the fixed safety set). A pin of a signal this car does not offer shows nothing
        // but is counted, so it never silently disappears.
        if (pins != null) {
            val pinProblem = pins.problem.collectAsState().value
            if (pinProblem is PinProblem.Load) {
                Text(
                    stringResource(R.string.analytics_pin_load_problem, stringResource(storeProblemRes(pinProblem.kind))),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("pin-load-problem"),
                )
            }
            val pinnedIds = pins.pins.collectAsState().value.pinnedMetricIds
            if (pinnedIds.isNotEmpty()) {
                val pinned = pinnedIds.mapNotNull { id -> descriptors.firstOrNull { it.id == id } }
                SectionScaffold(R.string.analytics_pinned, null, Modifier.testTag(PINNED_SECTION_TEST_TAG)) {
                    if (pinned.isNotEmpty()) {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            TileGrid(pinned, readings, status, columns = if (maxWidth >= WIDE_LAYOUT) 3 else 2, onOpen = { selectedId = it }, spark = spark)
                        }
                    }
                    val absent = pinnedIds.size - pinned.size
                    if (absent > 0) {
                        Text(
                            stringResource(R.string.analytics_pinned_absent, absent),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        val gauges = gaugeMetrics(descriptors.filter { it.id !in pinnedShown })
        if (gauges.isNotEmpty()) {
            SectionScaffold(R.string.analytics_gauges, null) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val perRow = if (maxWidth >= FOUR_DIALS_WIDTH) MAX_GAUGES else 2
                    Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                        gauges.chunked(perRow).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                                row.forEach { d ->
                                    val scale = gaugeScaleFor(d) ?: return@forEach
                                    RadialGauge(d, scale, readings[d.id], status(d), Modifier.weight(1f), onClick = { selectedId = d.id })
                                }
                                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }

        val rest = descriptors.filter { it.id !in pinnedShown && it !in gauges }
        SectionScaffold(if (rest.size == descriptors.size) R.string.analytics_all_signals else R.string.analytics_other_signals, null) {
            val discoveredIds = descriptors.map { it.id }.toSet()
            val known = KNOWN_VEHICLE_METRICS.size
            Text(
                // Pluralised on the TOTAL, which is the noun the sentence counts ("of N known signals").
                text = pluralStringResource(
                    R.plurals.analytics_signals_summary,
                    known,
                    KNOWN_VEHICLE_METRICS.count { it in discoveredIds },
                    known,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                TileGrid(rest, readings, status, columns = if (maxWidth >= WIDE_LAYOUT) 3 else 2, onOpen = { selectedId = it }, spark = spark)
            }
            val missing = unsupportedMetricIds(discoveredIds)
            if (missing.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                    DataStatusChip(DataStatus.UNSUPPORTED)
                    Text(
                        // Every known signal has a label (CockpitPresentationTest), so no raw id is shown.
                        text = missing.mapNotNull { id -> metricLabelRes(id)?.let { stringResource(it) } }
                            .joinToString(stringResource(R.string.analytics_list_separator)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TileGrid(
    metrics: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    status: (MetricDescriptor) -> DataStatus,
    columns: Int,
    onOpen: ((String) -> Unit)? = null,
    spark: (MetricDescriptor) -> List<SparkPoint>? = { null },
) {
    Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
        metrics.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                row.forEach { d ->
                    MetricTile(d, readings[d.id], status(d), Modifier.weight(1f), onClick = onOpen?.let { open -> { open(d.id) } }, spark = spark(d))
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Diagnostics: one health report, the car's own warnings, and the stored codes (or the stated reason there are none). */
@Composable
fun DiagnosticsSurface(uiState: AnalyticsUiState, modifier: Modifier = Modifier, maintenance: MaintenanceController? = null) {
    val diagnostics by uiState.diagnostics.collectAsState()
    val readings by uiState.latestReadings.collectAsState()
    val tripHistoryProblem by uiState.tripHistoryProblem.collectAsState()
    val tripHistoryProblemKind by uiState.tripHistoryProblemKind.collectAsState()
    val drivingMode by uiState.drivingMode.collectAsState()
    val descriptors = uiState.availableMetrics
    val now = rememberTickingNow()

    val maintenanceLog = maintenance?.log?.collectAsState()?.value
    val report = healthReport(
        descriptors, readings, uiState.dataOrigin, now, diagnostics,
        maintenanceLog?.items.orEmpty().map {
            com.aurocopilot.domain.analytics.maintenanceStatus(it, currentOdometerKm(readings, now), java.time.LocalDate.now())
        },
        tripFileProblem = tripHistoryProblem != null || tripHistoryProblemKind != null,
    )

    DrivingModeLayout(drivingMode = drivingMode, modifier = modifier.testTag(DIAGNOSTICS_SURFACE_TEST_TAG)) {
        // ADR-167: one report with one count, then the evidence it summarises: the car's own warnings, then its codes.
        val warnings = warningLines(descriptors, readings, uiState.dataOrigin, now)
        ReportAndWarnings(
            report = {
                HealthReportCard(report, signalGaps(descriptors, readings, uiState.dataOrigin, now)) {
                    if (tripHistoryProblem != null || tripHistoryProblemKind != null) TripHistoryProblemLine(tripHistoryProblemKind)
                }
            },
            warnings = {
                SectionScaffold(R.string.analytics_warnings, if (warnings.isEmpty()) stringResource(R.string.analytics_warnings_no_signals) else null) {
                    Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) { warnings.forEach { WarningRow(it) } }
                }
            },
        )
        val reading = diagnostics
        val empty = when (reading) {
            null -> stringResource(R.string.analytics_dtc_no_source)
            // ACR-O1 (ADR-091): each reason in its own words — "allow Bluetooth" and "the car did not
            // answer" are different facts with different fixes, and neither is "no codes".
            is DiagnosticsReading.NotAvailable -> stringResource(diagnosticsUnavailableRes(reading.reason))
            is DiagnosticsReading.Codes -> if (reading.codes.isEmpty()) stringResource(R.string.analytics_dtc_none) else null
            // EV telemetry is not a code list: it carries no proper "empty DTC" answer of its own.
            is DiagnosticsReading.EvTelemetry -> null
        }
        SectionScaffold(R.string.analytics_diagnostics, empty, content = {
            if (reading is DiagnosticsReading.Codes) {
                reading.codes.forEach { DtcRow(it, reading.origin, status = dtcStatus(reading.origin, reading.timestamp, now)) }
                Text(
                    text = stringResource(R.string.analytics_dtc_meaning_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } // a codes cast on any other member was the fail-open read the previous draft had
        })
        // ACR-D2 (ADR-119): pending codes are their own list — detected once, not confirmed — and only
        // from an adapter that was asked. Null is "could not be read", never "none pending".
        if (reading is DiagnosticsReading.Codes && reading.origin == VehicleDataOrigin.OBD_ADAPTER) {
            val pending = reading.pendingCodes
            SectionScaffold(
                R.string.analytics_dtc_pending_title,
                when {
                    pending == null -> stringResource(R.string.analytics_dtc_pending_unread)
                    pending.isEmpty() -> stringResource(R.string.analytics_dtc_pending_none)
                    else -> null
                },
                content = {
                    pending?.forEach {
                        DtcRow(it, reading.origin, modifier = Modifier.testTag("dtc-pending-${it.code}"), status = dtcStatus(reading.origin, reading.timestamp, now))
                    }
                },
            )
            // The VIN is shown MASKED (manufacturer code and last four only) and never stored here.
            reading.vin?.let { vin ->
                Text(
                    text = stringResource(R.string.analytics_vin, com.aurocopilot.domain.analytics.Vin.masked(vin)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("obd-vin"),
                )
            }
        }
        // ACR-O1 (guardian, ADR-091): an adapter reading is a SNAPSHOT the driver asked for — it says
        // when it was read and turns stale like every other reading, so a list (or "no codes") read
        // hours ago is never presented as a current fact.
        if (reading is DiagnosticsReading.Codes && reading.origin == VehicleDataOrigin.OBD_ADAPTER) {
            Text(
                text = updatedText(reading.timestamp, now),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("dtc-read-at"),
            )
        }
        // EV telemetry rung 3 (ADR-085): after the report and its evidence,
        // before the surface terminates. The four EV metrics are plain vehicle readings —
        // the surface renders what arrived and never computes or fills a value.
        val evBatteryLevel by uiState.evBatteryLevel.collectAsState()
        val evChargePortConnected by uiState.evChargePortConnected.collectAsState()
        val evBatteryCapacity by uiState.evBatteryCapacity.collectAsState()
        val evChargeRate by uiState.evInstantaneousChargeRate.collectAsState()
        val evDescriptors = mapOf(
            MetricIds.EV_BATTERY_LEVEL to evBatteryLevel,
            MetricIds.EV_CHARGE_PORT_CONNECTED to evChargePortConnected,
            MetricIds.EV_BATTERY_CAPACITY to evBatteryCapacity,
            MetricIds.EV_INSTANTANEOUS_CHARGE_RATE to evChargeRate,
        )
        if (evDescriptors.any { (_, reading) -> reading is MetricValue.Success }) {
            SectionScaffold(R.string.analytics_ev_telemetry, null) {
                Column(modifier = Modifier.fillMaxWidth().padding(AuroSpacing.M)) {
                    evDescriptors.forEach { (id, reading) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = AuroSpacing.Xs),
                            horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                                Text(
                                    text = stringResource(metricLabelRes(id)!!),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (reading is MetricValue.Success) {
                                    Text(
                                        text = evReadingText(id, reading, uiState.availableMetrics),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            // ADR-094: the same status rule as every other surface — SIMULATED on a
                            // simulated build, stale/waiting stated — never a blanket "Live".
                            DataStatusChip(
                                dataStatusOf(
                                    discovered = uiState.availableMetrics.any { it.id == id },
                                    reading = reading,
                                    origin = uiState.dataOrigin,
                                    now = now,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The report beside the warnings where the page is wide enough, above them where it is not. */
@Composable
private fun ReportAndWarnings(report: @Composable () -> Unit, warnings: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= WIDE_LAYOUT) {
            Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.Xl)) {
                androidx.compose.foundation.layout.Box(Modifier.weight(3f)) { report() }
                androidx.compose.foundation.layout.Box(Modifier.weight(2f)) { warnings() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                report()
                warnings()
            }
        }
    }
}

/** One vehicle-raised warning: its name, what the vehicle says, and the value's status. */
@Composable
private fun WarningRow(line: WarningLine) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("warning-${line.metricId}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(AuroSpacing.L),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                Text(
                    text = warningLabelRes(line.metricId)?.let { stringResource(it) } ?: line.metricId,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(
                        when (line.state) {
                            WarningState.ACTIVE -> R.string.analytics_warning_active
                            WarningState.CLEAR -> R.string.analytics_warning_clear
                            WarningState.UNKNOWN -> R.string.analytics_warning_unknown
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (line.state == WarningState.ACTIVE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DataStatusChip(line.status)
        }
    }
}

/** One stored code: the code, its system and definer — and, on simulated data, the demo statement. */
@Composable
fun DtcRow(
    code: TroubleCode,
    origin: VehicleDataOrigin,
    modifier: Modifier = Modifier,
    // ADR-135 (guardian N7): no default. One read "LIVE" for any origin but SIMULATED, INFO_ONLY included; callers pass dtcStatus.
    status: DataStatus,
) {
    Card(
        modifier = modifier.fillMaxWidth().testTag(dtcTestTag(code)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(AuroSpacing.L),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L),
        ) {
            Text(
                text = code.code,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                Text(
                    text = stringResource(
                        R.string.analytics_dtc_kind,
                        stringResource(dtcSystemLabelRes(code.system)),
                        stringResource(if (code.isManufacturerSpecific) R.string.analytics_dtc_manufacturer else R.string.analytics_dtc_generic),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (origin == VehicleDataOrigin.SIMULATED) {
                    Text(
                        text = stringResource(R.string.analytics_dtc_demo),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            DataStatusChip(status)
        }
    }
}

/**
 * Trips: the totals as four tiles, distance per day beside moving vs idle, the open or latest trip, the per-trip trend, driving habits, the recent trips, and the score breakdown (ADR-142).
 * [today] and [zone] decide which calendar days the distance chart shows; tests pin them.
 */
@Composable
fun TripsSurface(
    uiState: AnalyticsUiState,
    modifier: Modifier = Modifier,
    today: () -> java.time.LocalDate = { java.time.LocalDate.now() },
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    val currentTrip by uiState.currentTrip.collectAsState()
    val recentTrips by uiState.recentTrips.collectAsState()
    val latestScore by uiState.latestScore.collectAsState()
    val drivingMode by uiState.drivingMode.collectAsState()
    val trip = currentTrip ?: recentTrips.firstOrNull()
    val historyProblem by uiState.tripHistoryProblem.collectAsState()
    val historyProblemKind by uiState.tripHistoryProblemKind.collectAsState()
    val tripHistoryFailed = historyProblem != null || historyProblemKind != null
    // Trip-trends rung: the recorded trip the driver opened (by id, so it survives recreation).
    var openedTripId by rememberSaveable { mutableStateOf<String?>(null) }

    DrivingModeLayout(drivingMode = drivingMode, modifier = modifier.testTag(TRIPS_SURFACE_TEST_TAG)) {
        // Its own driving gate, not only the shell's rail lock: trip history, the detail view and the
        // charts are parked reading surfaces wherever this surface is hosted. UNKNOWN locks too.
        if (!liveShowsFullView(drivingMode)) {
            SectionScaffold(R.string.analytics_trip_summary, stringResource(R.string.analytics_trips_parked_only)) {}
            return@DrivingModeLayout
        }
        val opened = recentTrips.firstOrNull { it.tripId.toString() == openedTripId }
        if (opened != null) {
            TripDetail(opened, onBack = { openedTripId = null })
            return@DrivingModeLayout
        }
        // Dashboard-features rung, as tiles since ADR-142: totals over the recorded trips (the open trip excluded).
        // UI audit F02: a history that could not be read is stated, and is never shown as "0 trips".
        if (tripHistoryFailed) TripHistoryProblemLine(historyProblemKind)
        if (tripHistoryFailed && recentTrips.isEmpty()) {
            currentTrip?.let {
                SectionScaffold(R.string.analytics_trip_summary, null) { TripSummaryCard(trip = it, isInProgress = it.isInProgress) }
            }
            // Without a score the card would say "No scored trip yet", which nobody can know here.
            if (latestScore != null) {
                AnalyticsSectionHeader(R.string.analytics_insights)
                DrivingInsightsCard(latestScore)
            }
            return@DrivingModeLayout
        }
        // ADR-168: the totals, the week and the latest trip carry their own titles; the page needs no heading above each.
        TripKpiRow(tripTotals(recentTrips))
        // ADR-142: distance per day and moving vs idle, side by side when the window is wide enough.
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val day = today()
            if (maxWidth >= WIDE_LAYOUT) {
                Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                    DailyDistanceCard(recentTrips, day, zone, Modifier.weight(3f).fillMaxHeight())
                    TimeSplitCard(recentTrips, Modifier.weight(2f).fillMaxHeight())
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                    DailyDistanceCard(recentTrips, day, zone)
                    TimeSplitCard(recentTrips)
                }
            }
        }
        if (trip == null) {
            SectionScaffold(R.string.analytics_trip_summary, stringResource(R.string.analytics_trip_none)) {}
        } else {
            TripSummaryCard(trip = trip, isInProgress = trip.isInProgress)
        }
        AnalyticsSectionHeader(R.string.analytics_trend_header)
        TripTrendCard(recentTrips)
        HabitsCard(recentTrips)
        val older = recentTrips.filter { it.tripId != trip?.tripId }.take(RECENT_TRIP_ROWS)
        SectionScaffold(R.string.analytics_recent_trips, if (older.isEmpty()) stringResource(R.string.analytics_trips_none) else null) {
            Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                older.forEach { t -> RecentTripRow(t, zone, onOpen = { openedTripId = t.tripId.toString() }) }
            }
        }
        AnalyticsSectionHeader(R.string.analytics_insights)
        DrivingInsightsCard(latestScore)
    }
}

/** One recorded trip: when it started, distance and time, and its score as a coloured badge. */
@Composable
private fun RecentTripRow(trip: TripSummary, zone: java.time.ZoneId, onOpen: () -> Unit) {
    val distance = trip.distanceKm?.let { stringResource(R.string.analytics_distance_km, formatNumber(it, MetricDataType.FLOAT)) } ?: DASH
    val duration = trip.durationSeconds?.let { durationText(it) } ?: DASH
    val started = chromeDateTime(trip.startTime, zone)
    val overall = trip.drivingScore?.overall
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().heightIn(min = AuroShape.MinTouchTarget).testTag("trip-row-${trip.tripId}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = RoundedCornerShape(AuroShape.CardRadius),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = AuroSpacing.L, vertical = AuroSpacing.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                Text(stringResource(R.string.analytics_trip_headline, distance, duration), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(started, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // ADR-144: the shared badge (ADR-142 D6's rules, one implementation).
            if (overall != null) ScoreBadge(overall)
        }
    }
}

/**
 * Guardian F2: the "now" every status is judged against, re-read every [NOW_TICK_MS]. Without it a
 * vehicle that stops sending values would never trigger a recomposition, and a value past
 * [STALE_AFTER] would keep its "Live" chip indefinitely.
 */
@Composable
internal fun rememberTickingNow(): Instant {
    val now by produceState(Instant.now()) {
        while (true) {
            delay(NOW_TICK_MS)
            value = Instant.now()
        }
    }
    return now
}

/** Stable per-code test tag for the device and Maestro flows. */
fun dtcTestTag(code: TroubleCode): String = "dtc-${code.code}"

/**
 * ACR-O1 (guardian, ADR-091): a stored code's data status — simulated codes say so; an adapter
 * reading is LIVE only while fresh and STALE after [STALE_AFTER], like every other reading.
 */
fun dtcStatus(origin: VehicleDataOrigin, readAt: java.time.Instant, now: java.time.Instant): DataStatus = when (origin) {
    VehicleDataOrigin.SIMULATED -> DataStatus.SIMULATED
    VehicleDataOrigin.OBD_ADAPTER -> if (isStale(readAt, now)) DataStatus.STALE else DataStatus.LIVE
    VehicleDataOrigin.PLATFORM -> DataStatus.LIVE
    // ADR-135: an INFO_ONLY graph has no diagnostics source, so no code carries this origin; never LIVE.
    VehicleDataOrigin.INFO_ONLY -> DataStatus.UNAVAILABLE
}

/** ACR-O1 (ADR-091): the words for each reason a source has no codes to give. */
fun diagnosticsUnavailableRes(reason: com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason): Int = when (reason) {
    com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason.NO_APP_LEVEL_API -> R.string.analytics_dtc_not_available
    com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE -> R.string.analytics_dtc_obd_unreachable
    com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason.OBD_PERMISSION_NEEDED -> R.string.analytics_dtc_obd_permission
    com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason.OBD_NO_RESPONSE -> R.string.analytics_dtc_obd_no_response
    com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE -> R.string.analytics_dtc_obd_unreadable
}

/**
 * EV telemetry rung 3 (ADR-085): the reading the EV row shows. When the metric was
 * discovered, the descriptor's own rendering path ([successText] / the closed display
 * conversions) decides the text — the surface never re-derives a unit. A reading that
 * arrived without a descriptor (discovery ran cold) still renders its honest value, never
 * a fabricated unit beside it.
 */
@Composable
private fun evReadingText(
    metricId: String,
    reading: MetricValue.Success,
    descriptors: List<MetricDescriptor>,
): String {
    val descriptor = descriptors.firstOrNull { it.id == metricId }
    if (descriptor != null) {
        return readingText(reading.value, descriptor)
    }
    return when (val value = reading.value) {
        is Value.NumberValue -> formatNumber(value.v, MetricDataType.FLOAT)
        is Value.BooleanValue -> stringResource(if (value.v) R.string.analytics_on else R.string.analytics_off)
        is Value.StringValue -> value.v
        Value.NullValue -> "—"
    }
}

const val LIVE_SURFACE_TEST_TAG: String = "live-surface"
const val DIAGNOSTICS_SURFACE_TEST_TAG: String = "diagnostics-surface"
const val TRIPS_SURFACE_TEST_TAG: String = "trips-surface"
private const val RECENT_TRIP_ROWS = 5
/** ADR-165: 760, not 900, which no real window reached once the rail and Android's bars were taken off. */
internal val WIDE_LAYOUT = 760.dp

/** Four dials side by side fit from here: the page is 572 dp wide on the 1024x768 display. */
private val FOUR_DIALS_WIDTH = 520.dp
