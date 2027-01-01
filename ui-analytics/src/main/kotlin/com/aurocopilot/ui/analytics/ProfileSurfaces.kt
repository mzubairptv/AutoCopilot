package com.aurocopilot.ui.analytics

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.ActivityEntry
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ActivityOutcome
import com.aurocopilot.domain.analytics.BookIssue
import com.aurocopilot.domain.analytics.DriverProfile
import com.aurocopilot.domain.analytics.DriverRosterBook
import com.aurocopilot.domain.analytics.ProfileLanguage
import com.aurocopilot.domain.analytics.RetentionBook
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionSweeper
import com.aurocopilot.domain.analytics.RosterRefusal
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.drivingSurfaceLockFor
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * ADR-089: the Drivers, Activity and Data-and-privacy surfaces. Everything here reads the
 * :domain-analytics books (single writers that persist before they publish); store I/O runs on the
 * store dispatcher; every form and destructive action is offered only when the driving lock allows
 * text input (an absent mode is UNKNOWN, which locks); every list has a stated empty line.
 */

// ====================================================================== pure presentation

/** The label of an activity kind. */
fun activityKindRes(kind: ActivityKind): Int = when (kind) {
    ActivityKind.VOICE_REQUEST -> R.string.analytics_activity_kind_voice
    ActivityKind.TEXT_REQUEST -> R.string.analytics_activity_kind_text
    ActivityKind.TRIP_RECORDED -> R.string.analytics_activity_kind_trip
    ActivityKind.DRIVER_SWITCHED -> R.string.analytics_activity_kind_driver
    ActivityKind.DATA_PRUNED -> R.string.analytics_activity_kind_pruned
    ActivityKind.DATA_ERASED -> R.string.analytics_activity_kind_erased
}

/** The label of an outcome — VERIFIED reads as done; VERIFIED_CLOSE says it is not what was asked (ADR-133). */
fun activityOutcomeRes(outcome: ActivityOutcome): Int = when (outcome) {
    ActivityOutcome.VERIFIED -> R.string.analytics_activity_outcome_verified
    ActivityOutcome.VERIFIED_CLOSE -> R.string.analytics_activity_outcome_verified_close
    ActivityOutcome.UNVERIFIED -> R.string.analytics_activity_outcome_unverified
    ActivityOutcome.DENIED -> R.string.analytics_activity_outcome_denied
    ActivityOutcome.ANSWERED -> R.string.analytics_activity_outcome_answered
    ActivityOutcome.AWAITING_CONFIRMATION -> R.string.analytics_activity_outcome_confirm
    ActivityOutcome.NOT_HANDLED -> R.string.analytics_activity_outcome_not_handled
}

/** The label of a subject id; null for an id this build has no label for (shown as nothing, never raw). */
fun activitySubjectRes(subject: String?): Int? = when (subject) {
    "set_hvac_temperature" -> R.string.analytics_activity_subject_temperature
    "set_hvac_power" -> R.string.analytics_activity_subject_hvac_power
    "set_fan_speed" -> R.string.analytics_activity_subject_fan
    "set_audio_volume" -> R.string.analytics_activity_subject_volume
    "get_vehicle_state" -> R.string.analytics_activity_subject_state
    "get_vehicle_capabilities" -> R.string.analytics_activity_subject_capabilities
    "get_hvac_state" -> R.string.analytics_activity_subject_hvac_state
    "get_audio_state" -> R.string.analytics_activity_subject_audio_state
    "query_vehicle_analytics" -> R.string.analytics_activity_subject_analytics
    "knowledge" -> R.string.analytics_activity_subject_knowledge
    else -> null
}

/** Whether an outcome is a failure the row should state in the error colour. */
fun activityOutcomeIsFailure(outcome: ActivityOutcome?): Boolean =
    outcome == ActivityOutcome.DENIED || outcome == ActivityOutcome.NOT_HANDLED

/** Entries for one driver (null = everyone), newest first. */
fun activityFor(entries: List<ActivityEntry>, profileId: UUID?): List<ActivityEntry> =
    if (profileId == null) entries else entries.filter { it.profileId == profileId }

/** The string that explains each roster refusal (blank, too long, duplicate name, full, unknown profile). */
fun rosterRefusalRes(reason: RosterRefusal): Int = when (reason) {
    RosterRefusal.NAME_BLANK -> R.string.analytics_drivers_refused_blank
    RosterRefusal.NAME_TOO_LONG -> R.string.analytics_drivers_refused_long
    RosterRefusal.NAME_TAKEN -> R.string.analytics_drivers_refused_taken
    RosterRefusal.ROSTER_FULL -> R.string.analytics_drivers_refused_full
    RosterRefusal.UNKNOWN_PROFILE -> R.string.analytics_drivers_refused_unknown
}

/** The display name of a driver's language, in the current chrome language. */
fun languageRes(language: ProfileLanguage): Int = when (language) {
    ProfileLanguage.EN -> R.string.analytics_drivers_language_en
    ProfileLanguage.UR -> R.string.analytics_drivers_language_ur
}

const val DRIVERS_SURFACE_TEST_TAG: String = "drivers-surface"
const val DRIVERS_FORM_TEST_TAG: String = "drivers-form"
const val ACTIVITY_SURFACE_TEST_TAG: String = "activity-surface"
const val DATA_PRIVACY_TEST_TAG: String = "data-privacy"
/** Stable test tag for one driver row (ids, not names, so tests survive renames). */
fun driverRowTestTag(id: UUID): String = "driver-$id"
/** Stable test tag for one activity row. */
fun activityRowTestTag(id: UUID): String = "activity-$id"
private const val ACTIVITY_ROWS = 50

@Composable
internal fun bookIssueText(issue: BookIssue, loadRes: Int, saveRes: Int, deleteRes: Int = saveRes): String = when (issue) {
    is BookIssue.Load -> stringResource(loadRes, stringResource(storeProblemRes(issue.kind)))
    is BookIssue.SaveFailed -> stringResource(saveRes, issue.cause)
    is BookIssue.DeleteFailed -> stringResource(deleteRes, issue.cause)
}

@Composable
internal fun ProblemLine(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(tag))
}

// ====================================================================== drivers

/**
 * The driver roster — who drives this car, who is driving now, and a form to add one. Switching
 * driver is recorded in the activity log; deleting a driver erases their activity too (and says so
 * before the tap).
 */
@Composable
fun DriversSurface(
    roster: DriverRosterBook,
    activity: ActivityBook?,
    drivingMode: UxMode?,
    modifier: Modifier = Modifier,
    /** ACR-D4 (ADR-128): the car these drivers share, under the roster. */
    footer: @Composable () -> Unit = {},
) {
    val state by roster.roster.collectAsState()
    val issue by roster.issue.collectAsState()
    val mode = drivingMode ?: UxMode.UNKNOWN
    val formAllowed = drivingSurfaceLockFor(mode).textInput
    val scope = rememberCoroutineScope()
    val io = LocalStoreDispatcher.current

    DrivingModeLayout(drivingMode = mode, modifier = modifier.testTag(DRIVERS_SURFACE_TEST_TAG)) {
        issue?.let { ProblemLine(bookIssueText(it, R.string.analytics_drivers_problem, R.string.analytics_drivers_save_failed), "drivers-problem") }
        // ADR-168: no heading, the tab above already says "Drivers".
        if (state.profiles.isEmpty()) {
            Line(stringResource(R.string.analytics_drivers_empty))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                state.profiles.forEach { profile ->
                    DriverRow(
                        profile = profile,
                        active = profile.id == state.activeId,
                        actionsAllowed = formAllowed,
                        onSelect = {
                            scope.launch(io) {
                                if (roster.select(profile.id) == null && roster.active?.id == profile.id) {
                                    activity?.record(ActivityKind.DRIVER_SWITCHED, null, null, profile.id)
                                }
                            }
                        },
                        onDelete = {
                            scope.launchConfirmed {
                                withContext(io) {
                                    if (roster.remove(profile.id) == null && roster.roster.value.profiles.none { it.id == profile.id }) {
                                        activity?.removeForProfile(profile.id)
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
        Line(stringResource(R.string.analytics_drivers_intro), muted = true)
        if (formAllowed) {
            AddDriverForm(onAdd = { name, language -> withContext(io) { roster.add(name, language) } })
        } else {
            Line(stringResource(R.string.analytics_drivers_form_locked), muted = true)
        }
        footer()
    }
}

@Composable
private fun DriverRow(profile: DriverProfile, active: Boolean, actionsAllowed: Boolean, onSelect: () -> Unit, onDelete: () -> Unit) {
    FeatureCard(Modifier.testTag(driverRowTestTag(profile.id))) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AuroSpacing.Xs)) {
                Line(profile.name, strong = true)
                Line(stringResource(languageRes(profile.language)), muted = true)
                if (active) {
                    Text(
                        stringResource(R.string.analytics_drivers_active),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("driver-active"),
                    )
                }
            }
            if (actionsAllowed) {
                if (!active) {
                    Button(onClick = onSelect, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driver-select")) {
                        Text(stringResource(R.string.analytics_drivers_select))
                    }
                }
                RowMoreMenu(
                    name = profile.name,
                    action = stringResource(R.string.analytics_drivers_delete),
                    title = stringResource(R.string.analytics_drivers_delete_title, profile.name),
                    text = stringResource(R.string.analytics_drivers_delete_note),
                    tag = "driver-delete",
                    moreTag = "driver-more-${profile.id}",
                    onConfirm = onDelete,
                )
            }
        }
    }
}

@Composable
private fun AddDriverForm(onAdd: suspend (String, ProfileLanguage) -> RosterRefusal?) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var language by rememberSaveable { mutableStateOf(ProfileLanguage.EN) }
    var refusal by rememberSaveable { mutableStateOf<RosterRefusal?>(null) }
    FeatureCard(Modifier.testTag(DRIVERS_FORM_TEST_TAG)) {
        Line(stringResource(R.string.analytics_drivers_add_title), strong = true)
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.analytics_drivers_field_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("driver-field-name"),
        )
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            ProfileLanguage.entries.forEach { option ->
                ChoiceChip(
                    selected = language == option,
                    onClick = { language = option },
                    label = { Text(stringResource(languageRes(option))) },
                    modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driver-language-${option.name.lowercase()}"),
                )
            }
        }
        refusal?.let { ProblemLine(stringResource(rosterRefusalRes(it)), "driver-form-error") }
        Button(
            onClick = {
                scope.launch {
                    val result = onAdd(name, language)
                    refusal = result
                    if (result == null) name = ""
                }
            },
            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driver-add"),
        ) { Text(stringResource(R.string.analytics_drivers_add)) }
    }
}

// ====================================================================== activity

/** The activity log — what happened, for whom, when; closed values only, filterable by driver. */
@Composable
fun ActivitySurface(
    activity: ActivityBook,
    roster: DriverRosterBook?,
    drivingMode: UxMode?,
    modifier: Modifier = Modifier,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val entries by activity.entries.collectAsState()
    val issue by activity.issue.collectAsState()
    val profiles = roster?.roster?.collectAsState()?.value?.profiles.orEmpty()
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val filterId = filter?.let(UUID::fromString)?.takeIf { id -> profiles.any { it.id == id } }
    val shown = activityFor(entries, filterId)

    DrivingModeLayout(drivingMode = drivingMode ?: UxMode.UNKNOWN, modifier = modifier.testTag(ACTIVITY_SURFACE_TEST_TAG)) {
        issue?.let { ProblemLine(bookIssueText(it, R.string.analytics_activity_problem, R.string.analytics_activity_save_failed), "activity-problem") }
        if (profiles.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                ChoiceChip(
                    selected = filterId == null,
                    onClick = { filter = null },
                    label = { Text(stringResource(R.string.analytics_activity_filter_all)) },
                    modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("activity-filter-all"),
                )
                profiles.forEach { p ->
                    ChoiceChip(
                        selected = filterId == p.id,
                        onClick = { filter = p.id.toString() },
                        label = { Text(p.name) },
                        modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("activity-filter-${p.id}"),
                    )
                }
            }
        }
        if (shown.isEmpty()) {
            Line(stringResource(R.string.analytics_activity_empty))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                Line(stringResource(R.string.analytics_activity_count, shown.size), muted = true)
                shown.take(ACTIVITY_ROWS).forEach { entry ->
                    ActivityRow(entry, profiles.firstOrNull { it.id == entry.profileId }?.name, zone)
                }
            }
        }
        Line(stringResource(R.string.analytics_activity_privacy), muted = true)
    }
}

/** One activity line: what · subject · outcome, then when · who. */
@Composable
fun ActivityRow(entry: ActivityEntry, driverName: String?, zone: ZoneId, modifier: Modifier = Modifier) {
    val what = listOfNotNull(
        stringResource(activityKindRes(entry.kind)),
        activitySubjectRes(entry.subject)?.let { stringResource(it) },
        entry.outcome?.let { stringResource(activityOutcomeRes(it)) },
    ).joinToString(" · ")
    FeatureCard(modifier.testTag(activityRowTestTag(entry.id))) {
        Text(
            what,
            style = MaterialTheme.typography.titleMedium,
            color = if (activityOutcomeIsFailure(entry.outcome)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Line(
            chromeDateTime(entry.at, zone) + " · " + (driverName ?: stringResource(R.string.analytics_activity_unattributed)),
            muted = true,
        )
    }
}

// ====================================================================== data and privacy

/**
 * Data and privacy — the retention periods (the driver's choice from a closed set), the last
 * cleanup's counts, and the erase actions. A policy that could not be read pauses pruning and says
 * so: deleting on a guessed period cannot be undone.
 */
@Composable
fun DataPrivacyCard(
    retention: RetentionBook,
    sweeper: RetentionSweeper?,
    onEraseTrips: (() -> Int)?,
    activity: ActivityBook?,
    drivingMode: UxMode?,
    modifier: Modifier = Modifier,
    /** ACR-D1 (ADR-118): the opt-in driving-data archive (null = this build keeps none). */
    drivingData: com.aurocopilot.domain.analytics.SampleArchive? = null,
    drivingDataExport: DrivingDataExport? = null,
) {
    val policy by retention.policy.collectAsState()
    val issue by retention.issue.collectAsState()
    val report = sweeper?.lastReport?.collectAsState()?.value
    val clockHold = sweeper?.clockHold?.collectAsState()?.value
    val controlsAllowed = drivingSurfaceLockFor(drivingMode ?: UxMode.UNKNOWN).textInput
    val scope = rememberCoroutineScope()
    val io = LocalStoreDispatcher.current
    var erased by remember { mutableStateOf<Int?>(null) }

    fun choose(next: com.aurocopilot.domain.analytics.RetentionPolicy) {
        scope.launchConfirmed { withContext(io) { if (retention.set(next)) sweeper?.sweep() } }
    }

    FeatureCard(modifier.testTag(DATA_PRIVACY_TEST_TAG)) {
        Line(stringResource(R.string.analytics_data_title), strong = true)
        Line(stringResource(R.string.analytics_data_local), muted = true)
        when (val i = issue) {
            is BookIssue.Load -> ProblemLine(stringResource(R.string.analytics_data_paused), "retention-paused")
            is BookIssue.SaveFailed -> ProblemLine(stringResource(R.string.analytics_data_save_failed, i.cause), "retention-save-failed")
            is BookIssue.DeleteFailed -> ProblemLine(stringResource(R.string.analytics_data_save_failed, i.cause), "retention-save-failed")
            null -> Unit
        }
        PeriodRow(R.string.analytics_data_keep_trips, policy.trips, controlsAllowed, "trips") { choose(policy.copy(trips = it)) }
        PeriodRow(R.string.analytics_data_keep_activity, policy.activity, controlsAllowed, "activity") { choose(policy.copy(activity = it)) }
        PeriodRow(R.string.analytics_data_keep_conversation, policy.conversation, controlsAllowed, "conversation") { choose(policy.copy(conversation = it)) }
        Line(
            report?.let {
                if (it.drivingDataChunksRemoved > 0) {
                    stringResource(R.string.analytics_data_last_sweep_driving, it.tripsRemoved, it.activityRemoved, it.conversationTurnsRemoved, it.drivingDataChunksRemoved)
                } else {
                    stringResource(R.string.analytics_data_last_sweep, it.tripsRemoved, it.activityRemoved, it.conversationTurnsRemoved)
                }
            }
                ?: stringResource(R.string.analytics_data_last_sweep_none),
            muted = true,
            modifier = Modifier.testTag("retention-last-sweep"),
        )
        report?.drivingSignalChunksChanged?.takeIf { it > 0 }?.let {
            Line(stringResource(R.string.analytics_data_last_sweep_signals, it), muted = true, modifier = Modifier.testTag("retention-last-sweep-signals"))
        }
        report?.drivingSignalMinutesUnreadable?.takeIf { it > 0 }?.let {
            ProblemLine(stringResource(R.string.analytics_data_sweep_signals_unreadable, it), "retention-sweep-signals-unreadable")
        }
        // ACR-D5 (ADR-141 D3): the date is shown so the driver can judge it. Confirming follows the driving lock.
        clockHold?.let { hold ->
            val shown = hold.clock.atZone(ZoneId.systemDefault()).toLocalDate().toString()
            ProblemLine(stringResource(R.string.analytics_data_sweep_clock_hold, shown), "retention-clock-hold")
            if (controlsAllowed) {
                OutlinedButton(
                    onClick = { scope.launch(io) { sweeper?.confirmClock(hold.clock) } },
                    modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("retention-clock-confirm"),
                ) { Text(stringResource(R.string.analytics_data_sweep_clock_confirm)) }
            }
        }
        report?.failures?.takeIf { it.isNotEmpty() }?.let {
            ProblemLine(stringResource(R.string.analytics_data_sweep_failed, it.joinToString()), "retention-sweep-failed")
        }
        if (controlsAllowed && (onEraseTrips != null || activity != null)) {
            Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                onEraseTrips?.let { erase ->
                    AskFirstButton(
                        action = stringResource(R.string.analytics_data_erase_trips),
                        title = stringResource(R.string.analytics_data_erase_trips_title),
                        text = stringResource(R.string.analytics_data_erase_trips_text),
                        tag = "erase-trips",
                    ) {
                        scope.launchConfirmed {
                            val count = withContext(io) { erase() }
                            erased = count
                            if (count > 0) withContext(io) { activity?.record(ActivityKind.DATA_ERASED, null, null, null) }
                        }
                    }
                }
                activity?.let { book ->
                    AskFirstButton(
                        action = stringResource(R.string.analytics_data_erase_activity),
                        title = stringResource(R.string.analytics_data_erase_activity_title),
                        text = stringResource(R.string.analytics_data_erase_activity_text),
                        tag = "erase-activity",
                    ) { scope.launchConfirmed { erased = withContext(io) { book.clear() } } }
                }
            }
        }
        erased?.let { Line(stringResource(R.string.analytics_data_erased, it), modifier = Modifier.testTag("erased-count")) }
        drivingData?.let { archive ->
            DrivingDataSection(retention, sweeper, archive, drivingDataExport, activity, controlsAllowed)
        }
    }
}

/** The label and its choices on one line where both fit, else the choices under the label. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PeriodRow(labelRes: Int, chosen: RetentionPeriod, enabled: Boolean, tag: String, onChoose: (RetentionPeriod) -> Unit) {
    // ADR-168: a shorter period deletes at once, so it asks first; the question goes when the car moves ([enabled]).
    var shorter by remember(enabled) { mutableStateOf<RetentionPeriod?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.L), itemVerticalAlignment = Alignment.CenterVertically) {
        Line(stringResource(labelRes), Modifier.width(PERIOD_LABEL_WIDTH))
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            RetentionPeriod.entries.forEach { p ->
                ChoiceChip(
                    selected = p == chosen,
                    enabled = enabled,
                    onClick = { if (p.days < chosen.days) shorter = p else onChoose(p) },
                    label = { Text(pluralStringResource(R.plurals.analytics_data_days, p.days.toInt(), p.days.toInt())) },
                    modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("retention-$tag-${p.days}"),
                )
            }
        }
    }
    shorter?.let { p -> ShorterPeriodDialog(p, "retention-$tag-${p.days}", onConfirm = { onChoose(p) }, onDismiss = { shorter = null }) }
}
/** Asks before a shorter period deletes what is older than it. */
@Composable
internal fun ShorterPeriodDialog(period: RetentionPeriod, tag: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AskFirstDialog(
        title = stringResource(R.string.analytics_data_shorter_title, pluralStringResource(R.plurals.analytics_data_days, period.days.toInt(), period.days.toInt())),
        text = stringResource(R.string.analytics_data_shorter_text),
        action = stringResource(R.string.analytics_data_shorter_action),
        tag = tag,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

private val PERIOD_LABEL_WIDTH = 280.dp
