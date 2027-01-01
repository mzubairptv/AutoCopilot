package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.analytics.MaintenanceDistance
import com.aurocopilot.domain.analytics.MaintenanceDue
import com.aurocopilot.domain.analytics.MaintenanceStatus
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.analytics.maintenanceStatus
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.launch

/**
 * Dashboard-features rung: the sensor detail view, the health report, the trip-computer totals and
 * the driver's maintenance schedule. Like the other cockpit surfaces these read ports and pure
 * models only; the maintenance surface's only writer is [MaintenanceController].
 */

private val cardShape = RoundedCornerShape(AuroShape.CardRadius)

/** The shared card frame every dashboard feature uses: full width, low-emphasis surface, standard padding. */
@Composable
internal fun FeatureCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = cardShape,
    ) {
        Column(Modifier.fillMaxWidth().padding(AuroSpacing.L), verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) { content() }
    }
}

/** One line of card text: [strong] for a title, [muted] for secondary detail; plain body text otherwise. */
@Composable
internal fun Line(text: String, modifier: Modifier = Modifier, strong: Boolean = false, muted: Boolean = false) {
    Text(
        text = text,
        style = if (strong) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.bodyMedium,
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    )
}

// ---------------------------------------------------------------------- sensor detail

/** Where a value comes from, stated in words on the detail view. */
private fun originLabelRes(origin: VehicleDataOrigin?): Int = when (origin) {
    VehicleDataOrigin.PLATFORM -> R.string.analytics_detail_source_platform
    VehicleDataOrigin.SIMULATED -> R.string.analytics_detail_source_simulated
    VehicleDataOrigin.OBD_ADAPTER -> R.string.analytics_detail_source_obd
    VehicleDataOrigin.INFO_ONLY -> R.string.analytics_detail_source_info_only
    null -> R.string.analytics_detail_source_undeclared
}

/**
 * One signal in full: its value and unit, status, when it was read, where it came from, the
 * five-minute min/avg/max the repository holds (when it holds any) and its live chart.
 */
@Composable
internal fun SensorDetail(
    descriptor: MetricDescriptor,
    reading: MetricValue?,
    status: DataStatus,
    aggregate: MetricAggregates?,
    series: MetricSeries?,
    origin: VehicleDataOrigin?,
    now: Instant,
    onBack: () -> Unit,
    pinAction: (@Composable () -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().testTag(SENSOR_DETAIL_TEST_TAG), verticalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
        OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget)) {
            Text(stringResource(R.string.analytics_detail_back))
        }
        pinAction?.invoke()
        FeatureCard {
            Line(metricLabel(descriptor), strong = true)
            val success = (reading as? MetricValue.Success)?.takeIf { status.hasValue() }
            Text(
                text = success?.let { readingText(it.value, descriptor) } ?: DASH,
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            DataStatusChip(status)
            reading?.let { Line(updatedText(it.timestamp, now), muted = true) }
            when (reading) {
                is MetricValue.Unavailable -> Line(stringResource(R.string.analytics_unavailable, reading.reason), muted = true)
                is MetricValue.Error -> Line(stringResource(R.string.analytics_unavailable, reading.error.type.name.lowercase().replace('_', ' ')), muted = true)
                else -> Unit
            }
            Line(stringResource(originLabelRes(origin)), muted = true)
            if (aggregate != null && isQuantifiable(descriptor)) {
                val unit = displayUnit(descriptor.unit)?.let { " $it" }.orEmpty()
                fun shown(v: Double) = formatNumber(displayNumber(v, descriptor.unit).value, descriptor.dataType) + unit
                Line(stringResource(R.string.analytics_detail_window, shown(aggregate.min), shown(aggregate.avg), shown(aggregate.max), aggregate.count.toInt()))
            } else {
                Line(stringResource(R.string.analytics_detail_window_none), muted = true)
            }
        }
        if (chartableMetrics(listOf(descriptor)).isNotEmpty()) {
            GraphCard(descriptor = descriptor, series = series ?: MetricSeries(descriptor.id, descriptor.unit, emptyList()), modifier = Modifier.fillMaxWidth())
        }
    }
}

// ---------------------------------------------------------------------- health report

/** The one-glance health summary: vehicle-raised warnings, stored codes, data freshness and service due — each stated, never inferred. */
@Composable
internal fun HealthReportCard(report: HealthReport, gaps: SignalGaps = SignalGaps(emptyList(), emptyList()), problems: @Composable () -> Unit = {}) {
    FeatureCard(Modifier.testTag(HEALTH_REPORT_TEST_TAG)) {
        Text(stringResource(R.string.analytics_report_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(healthHeadlineRes(report.headline)),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface, // ADR-090: a headline is not a verdict colour
            modifier = Modifier.testTag("health-headline-${report.headline.name.lowercase()}").semantics { heading() },
        )
        Line(
            if (report.warningSignals == 0) stringResource(R.string.analytics_report_warnings_none_offered)
            else stringResource(R.string.analytics_report_warnings, report.activeWarnings, report.warningSignals),
        )
        Line(report.storedCodes?.let { stringResource(R.string.analytics_report_codes, it) } ?: stringResource(R.string.analytics_report_codes_unavailable))
        Line(stringResource(R.string.analytics_report_signals, report.freshSignals, report.staleSignals, report.missingSignals))
        // The signals behind the last two figures, by name.
        val separator = stringResource(R.string.analytics_list_separator)
        if (gaps.stale.isNotEmpty()) Line(stringResource(R.string.analytics_report_stale_names, gaps.stale.map { metricLabel(it) }.joinToString(separator)), muted = true)
        if (gaps.missing.isNotEmpty()) Line(stringResource(R.string.analytics_report_missing_names, gaps.missing.map { metricLabel(it) }.joinToString(separator)), muted = true)
        problems()
        if (report.servicesOverdue + report.servicesDueSoon > 0) {
            Line(stringResource(R.string.analytics_report_services, report.servicesOverdue, report.servicesDueSoon))
        }
        Line(stringResource(R.string.analytics_report_scope), muted = true)
    }
}

// ---------------------------------------------------------------------- trip computer

// ---------------------------------------------------------------------- maintenance

/**
 * The driver's maintenance schedule: their own items with their due state, a form to add one, and
 * the service log. Reached only through the rail, which the ADR-075 lock offers only while PARKED —
 * so the text fields are never shown to a moving driver.
 */
@Composable
fun MaintenanceSurface(
    controller: MaintenanceController,
    uiState: AnalyticsUiState?,
    modifier: Modifier = Modifier,
    today: () -> LocalDate = { LocalDate.now() },
) {
    val log by controller.log.collectAsState()
    val problem by controller.problem.collectAsState()
    val readings = uiState?.latestReadings?.collectAsState()?.value.orEmpty()
    val now = rememberTickingNow()
    val odometer = currentOdometerKm(readings, now)
    val statuses = log.items.map { maintenanceStatus(it, odometer, today()) }
    // Store writes run off the main thread, one at a time (LocalStoreDispatcher).
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val io = LocalStoreDispatcher.current

    // Guardian F6: fail-closed by construction — an unmeasured mode is UNKNOWN (locks like DRIVING),
    // and the text-entry form appears only when the lock allows text input, not merely via the rail.
    val mode = uiState?.drivingMode?.collectAsState()?.value ?: com.aurocopilot.domain.UxMode.UNKNOWN
    val formAllowed = com.aurocopilot.ui.drivingSurfaceLockFor(mode).textInput

    DrivingModeLayout(drivingMode = mode, modifier = modifier.testTag(MAINTENANCE_SURFACE_TEST_TAG)) {
        problem?.let { issue ->
            Text(
                when (issue) {
                    is StoreIssue.Load -> stringResource(R.string.analytics_service_problem, stringResource(storeProblemRes(issue.kind)))
                    is StoreIssue.SaveFailed -> stringResource(R.string.analytics_service_save_failed, issue.cause)
                },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("service-problem"),
            )
        }
        Line(
            odometer?.let { stringResource(R.string.analytics_service_odometer, formatNumber(it, MetricDataType.FLOAT)) }
                ?: stringResource(R.string.analytics_service_odometer_none),
            muted = true,
        )
        SectionScaffold(R.string.analytics_service_schedule, if (statuses.isEmpty()) stringResource(R.string.analytics_service_empty) else null) {
            statuses.forEach { status ->
                MaintenanceRow(
                    status,
                    onDone = { scope.launch(io) { controller.markServiced(status.item.id, odometer) } },
                    onDelete = { scope.launch(io) { controller.delete(status.item.id) } },
                    mayRemove = formAllowed,
                )
            }
        }
        Line(stringResource(R.string.analytics_service_own_intervals), muted = true)
        if (formAllowed) AddMaintenanceForm(onAdd = { input -> kotlinx.coroutines.withContext(io) { controller.add(input) } }) else Line(stringResource(R.string.analytics_service_form_locked), muted = true)
        SectionScaffold(R.string.analytics_service_history, if (log.history.isEmpty()) stringResource(R.string.analytics_service_history_empty) else null) {
            log.history.take(HISTORY_ROWS).forEach { record ->
                Line(
                    record.odometerKm?.let { stringResource(R.string.analytics_service_record_km, record.itemName, chromeDate(record.date), formatNumber(it, MetricDataType.FLOAT)) }
                        ?: stringResource(R.string.analytics_service_record, record.itemName, chromeDate(record.date)),
                )
            }
        }
    }
}

private fun dueLabelRes(status: MaintenanceStatus): Int = when (status.due) {
    MaintenanceDue.OVERDUE -> R.string.analytics_service_overdue
    MaintenanceDue.DUE_SOON -> R.string.analytics_service_due_soon
    MaintenanceDue.OK -> R.string.analytics_service_ok
    null -> R.string.analytics_service_unknown
}

/**
 * One service item: its name and due state, the figures behind it, and ONE button. Removing it is behind "More" and asks
 * first (UI audit F15). "Due soon" wears the caveat amber, "Overdue" the failure red; both always as words too.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MaintenanceRow(status: MaintenanceStatus, onDone: () -> Unit, onDelete: () -> Unit, mayRemove: Boolean) {
    var menuOpen by rememberSaveable(status.item.id.toString()) { mutableStateOf(false) }
    var asking by rememberSaveable(status.item.id.toString()) { mutableStateOf(false) }
    FeatureCard(Modifier.testTag("service-${status.item.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                Line(status.item.name, strong = true)
                Text(
                    stringResource(dueLabelRes(status)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = when (status.due) {
                        MaintenanceDue.OVERDUE -> MaterialTheme.colorScheme.error
                        MaintenanceDue.DUE_SOON -> com.aurocopilot.ui.analytics.theme.AuroColors.Caveat
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.testTag("service-due-${(status.due?.name ?: "unknown").lowercase()}"),
                )
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.Xl)) {
                    status.kmRemaining?.let {
                        Line(
                            if (it >= 0) stringResource(R.string.analytics_service_km_left, formatNumber(it, MetricDataType.FLOAT))
                            else stringResource(R.string.analytics_service_km_over, formatNumber(-it, MetricDataType.FLOAT)),
                            muted = true,
                        )
                    }
                    status.daysRemaining?.let {
                        Line(
                            if (it >= 0) stringResource(R.string.analytics_service_days_left, it) else stringResource(R.string.analytics_service_days_over, -it),
                            muted = true,
                        )
                    }
                    Line(stringResource(R.string.analytics_service_last, chromeDate(status.item.lastServiceDate)), muted = true)
                }
                if (status.distance == MaintenanceDistance.UNKNOWN) Line(stringResource(R.string.analytics_service_km_unknown), muted = true)
            }
            Button(onClick = onDone, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget)) { Text(stringResource(R.string.analytics_service_mark_done)) }
            if (mayRemove) {
                val more = stringResource(R.string.analytics_service_more, status.item.name)
                androidx.compose.foundation.layout.Box {
                    OutlinedButton(
                        onClick = { menuOpen = true },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                        modifier = Modifier.size(AuroShape.MinTouchTarget).testTag("service-more-${status.item.id}").semantics { contentDescription = more },
                    ) { Text("⋯", style = MaterialTheme.typography.titleLarge) }
                    androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.analytics_service_delete), style = MaterialTheme.typography.bodyMedium) },
                            onClick = { menuOpen = false; asking = true },
                            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("service-remove"),
                        )
                    }
                }
            }
        }
    }
    if (asking && mayRemove) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.analytics_service_remove_title, status.item.name)) },
            text = { Text(stringResource(R.string.analytics_service_remove_text), style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(onClick = { asking = false; onDelete() }, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("service-remove-confirm")) {
                    Text(stringResource(R.string.analytics_service_delete))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { asking = false }, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("service-remove-keep")) {
                    Text(stringResource(R.string.analytics_service_keep))
                }
            },
        )
    }
}

@Composable
private fun AddMaintenanceForm(onAdd: suspend (MaintenanceInput.Valid) -> Boolean) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var km by rememberSaveable { mutableStateOf("") }
    var months by rememberSaveable { mutableStateOf("") }
    var lastKm by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<MaintenanceInputError?>(null) }
    FeatureCard(Modifier.testTag(MAINTENANCE_FORM_TEST_TAG)) {
        Line(stringResource(R.string.analytics_service_add_title), strong = true)
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.analytics_service_field_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("service-field-name"))
        Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
            OutlinedTextField(value = km, onValueChange = { km = it }, label = { Text(stringResource(R.string.analytics_service_field_km)) }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.weight(1f).testTag("service-field-km"))
            OutlinedTextField(value = months, onValueChange = { months = it }, label = { Text(stringResource(R.string.analytics_service_field_months)) }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.weight(1f).testTag("service-field-months"))
            OutlinedTextField(value = lastKm, onValueChange = { lastKm = it }, label = { Text(stringResource(R.string.analytics_service_field_last_km)) }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.weight(1f).testTag("service-field-last-km"))
        }
        error?.let { Text(stringResource(inputErrorRes(it)), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("service-form-error")) }
        Button(
            onClick = {
                when (val parsed = parseMaintenanceInput(name, km, months, lastKm)) {
                    is MaintenanceInput.Invalid -> error = parsed.error
                    is MaintenanceInput.Valid -> scope.launch {
                        // The save runs off-main; the form clears back on the main thread only on success.
                        if (onAdd(parsed)) {
                            name = ""; km = ""; months = ""; lastKm = ""; error = null
                        }
                    }
                }
            },
            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("service-add"),
        ) { Text(stringResource(R.string.analytics_service_add)) }
    }
}

/** The string that explains each maintenance-form refusal to the driver. */
internal fun inputErrorRes(error: MaintenanceInputError): Int = when (error) {
    MaintenanceInputError.NAME_MISSING -> R.string.analytics_service_error_name
    MaintenanceInputError.NAME_TOO_LONG -> R.string.analytics_service_error_name_long
    MaintenanceInputError.NO_INTERVAL -> R.string.analytics_service_error_interval
    MaintenanceInputError.BAD_DISTANCE -> R.string.analytics_service_error_km
    MaintenanceInputError.BAD_MONTHS -> R.string.analytics_service_error_months
    MaintenanceInputError.BAD_ODOMETER -> R.string.analytics_service_error_last_km
}

const val SENSOR_DETAIL_TEST_TAG: String = "sensor-detail"
const val HEALTH_REPORT_TEST_TAG: String = "health-report"
const val TRIP_TOTALS_TEST_TAG: String = "trip-totals"
const val MAINTENANCE_SURFACE_TEST_TAG: String = "maintenance-surface"
const val MAINTENANCE_FORM_TEST_TAG: String = "maintenance-form"
private const val HISTORY_ROWS = 10
