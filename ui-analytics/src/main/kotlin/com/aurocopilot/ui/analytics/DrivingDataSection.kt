package com.aurocopilot.ui.analytics

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ArchiveStatus
import com.aurocopilot.domain.analytics.DRIVING_DATA_CHOICES
import com.aurocopilot.domain.analytics.DrivingSignalGroup
import com.aurocopilot.domain.analytics.DrivingSignalLimit
import com.aurocopilot.domain.analytics.RetentionBook
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionSweeper
import com.aurocopilot.domain.analytics.SampleArchive
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** ACR-D1 (ADR-118): how one CSV export ended, as the shell reports it back. */
data class DrivingDataExportOutcome(val rows: Int, val unreadableChunks: Int, val failure: String? = null)

/**
 * ACR-D1: the user-initiated export. [start] opens the system's save dialog (the driver picks the
 * destination; the app holds no storage permission and sends nothing anywhere) for `from <= t < to`;
 * [outcome] is the last export's result.
 */
class DrivingDataExport(
    val start: (from: Instant, to: Instant) -> Unit,
    val outcome: StateFlow<DrivingDataExportOutcome?>,
)

/**
 * ACR-D1 (ADR-118): the driving-data section of Data and privacy. OFF unless the driver chooses a
 * period; then what is kept (minutes, size, since when), what the cap removed, a stated write failure,
 * erase (key and files) and the CSV export. Controls follow the driving-mode lock like the rest.
 */
@Composable
internal fun DrivingDataSection(
    retention: RetentionBook,
    sweeper: RetentionSweeper?,
    archive: SampleArchive,
    export: DrivingDataExport?,
    activity: ActivityBook?,
    controlsAllowed: Boolean,
    clock: () -> Instant = { Instant.now() },
) {
    val policy by retention.policy.collectAsState()
    val scope = rememberCoroutineScope()
    val io = LocalStoreDispatcher.current
    var refresh by remember { mutableIntStateOf(0) }
    var erased by remember { mutableStateOf<Int?>(null) }
    val status by produceState<ArchiveStatus?>(null, policy, refresh) {
        value = withContext(io) { runCatching { archive.status() }.getOrNull() }
    }
    val exported = export?.outcome?.collectAsState()?.value

    // ADR-168: a shorter period deletes at once, so with readings kept (or not yet counted) it asks first.
    var shorter by remember(controlsAllowed) { mutableStateOf<RetentionPeriod?>(null) }
    fun keepFor(p: RetentionPeriod) {
        scope.launchConfirmed {
            withContext(io) { if (retention.set(retention.policy.value.copy(drivingData = p))) sweeper?.sweep() }
            refresh++
        }
    }
    shorter?.let { p -> ShorterPeriodDialog(p, "driving-data-${p.days}", onConfirm = { keepFor(p) }, onDismiss = { shorter = null }) }

    Line(stringResource(R.string.analytics_driving_data_title), strong = true)
    Line(stringResource(R.string.analytics_driving_data_explain), muted = true)
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
        ChoiceChip(
            selected = policy.drivingData == null,
            enabled = controlsAllowed,
            // Guardian G3: off drops the minute being collected — nothing more is written after opt-out.
            onClick = {
                scope.launch(io) {
                    if (retention.set(policy.copy(drivingData = null))) {
                        archive.discardPending()
                        refresh++
                    }
                }
            },
            label = { Text(stringResource(R.string.analytics_driving_data_off)) },
            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driving-data-off"),
        )
        DRIVING_DATA_CHOICES.forEach { p: RetentionPeriod ->
            ChoiceChip(
                selected = policy.drivingData == p,
                enabled = controlsAllowed,
                onClick = { if (p.days < policy.drivingDataKeptFor.days && status?.anythingKept != false) shorter = p else keepFor(p) },
                label = { Text(pluralStringResource(R.plurals.analytics_data_days, p.days.toInt(), p.days.toInt())) },
                modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driving-data-${p.days}"),
            )
        }
    }
    status?.let { s ->
        if (s.chunks > 0) {
            Line(
                pluralStringResource(R.plurals.analytics_driving_data_kept, s.chunks, s.chunks, sizeText(s.sizeBytes)),
                muted = true,
                modifier = Modifier.testTag("driving-data-kept"),
            )
            // ACR-D5 (ADR-141): turned off with data still kept — say how long it stays.
            if (policy.drivingData == null) {
                Line(
                    stringResource(R.string.analytics_driving_data_off_kept, policy.drivingDataKeptFor.days.toInt()),
                    modifier = Modifier.testTag("driving-data-off-kept"),
                )
            }
        } else {
            Line(stringResource(R.string.analytics_driving_data_none), muted = true, modifier = Modifier.testTag("driving-data-kept"))
        }
        if (s.evictedForCap > 0) {
            ProblemLine(stringResource(R.string.analytics_driving_data_capped, s.evictedForCap), "driving-data-capped")
        }
        s.lastWriteFailure?.let { ProblemLine(stringResource(R.string.analytics_driving_data_write_failed, it), "driving-data-write-failed") }
        if (s.setAside > 0) {
            ProblemLine(pluralStringResource(R.plurals.analytics_driving_data_set_aside, s.setAside, s.setAside), "driving-data-set-aside")
        }
    }
    if (controlsAllowed && status?.anythingKept == true) {
        Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                export?.takeIf { (status?.chunks ?: 0) > 0 }?.let { e ->
                    OutlinedButton(
                        onClick = { val now = clock(); e.start(now.minus(Duration.ofDays(1)), now.plusSeconds(1)) },
                        modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driving-data-export-day"),
                    ) { Text(stringResource(R.string.analytics_driving_data_export_day)) }
                    OutlinedButton(
                        onClick = { e.start(Instant.EPOCH, clock().plusSeconds(1)) },
                        modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driving-data-export-all"),
                    ) { Text(stringResource(R.string.analytics_driving_data_export_all)) }
                }
            }
            AskFirstButton(
                action = stringResource(R.string.analytics_driving_data_erase),
                title = stringResource(R.string.analytics_driving_data_erase_title),
                text = stringResource(R.string.analytics_driving_data_erase_text),
                tag = "driving-data-erase",
            ) {
                scope.launchConfirmed {
                    val count = withContext(io) { archive.erase() }
                    erased = count
                    if (count > 0) withContext(io) { activity?.record(ActivityKind.DATA_ERASED, null, null, null) }
                    refresh++
                }
            }
        }
    }
    erased?.let { Line(pluralStringResource(R.plurals.analytics_driving_data_erased, it, it), modifier = Modifier.testTag("driving-data-erased")) }
    exported?.let { o ->
        val text = when {
            o.failure != null -> stringResource(R.string.analytics_driving_data_export_failed, o.failure)
            o.unreadableChunks > 0 -> stringResource(R.string.analytics_driving_data_exported_partial, o.rows, o.unreadableChunks)
            else -> stringResource(R.string.analytics_driving_data_exported, o.rows)
        }
        Line(text, modifier = Modifier.testTag("driving-data-exported"))
    }
    // ACR-D5 (ADR-141): last, so the common actions above stay near the top of the card.
    if (policy.drivingData != null || status?.anythingKept == true) {
        Line(stringResource(R.string.analytics_driving_signal_title), strong = true)
        Line(stringResource(R.string.analytics_driving_signal_explain), muted = true)
        DrivingSignalGroup.entries.forEach { group ->
            SignalLimitRow(group, policy.drivingSignalLimits[group], controlsAllowed) { limit ->
                scope.launch(io) {
                    val current = retention.policy.value
                    val limits = if (limit == null) current.drivingSignalLimits - group else current.drivingSignalLimits + (group to limit)
                    // Guardian F2: saved only. Deletion cannot be undone, so a mistaken tap can be changed back until the next cleanup.
                    if (retention.set(current.copy(drivingSignalLimits = limits))) refresh++
                }
            }
        }
    }
}

/** ACR-D5: one signal group's limit. "Same as above" is the absence of a limit, not a period of its own. */
@Composable
private fun SignalLimitRow(
    group: DrivingSignalGroup,
    selected: DrivingSignalLimit?,
    enabled: Boolean,
    choose: (DrivingSignalLimit?) -> Unit,
) {
    val groupLabel = stringResource(signalGroupLabel(group))
    val same = stringResource(R.string.analytics_driving_signal_same)
    Line(groupLabel)
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
        ChoiceChip(
            selected = selected == null,
            enabled = enabled,
            onClick = { choose(null) },
            label = { Text(same) },
            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driving-signal-${group.name}-same").semantics { contentDescription = "$groupLabel: $same" },
        )
        DrivingSignalLimit.entries.forEach { limit ->
            val days = pluralStringResource(R.plurals.analytics_data_days, limit.days, limit.days)
            ChoiceChip(
                selected = selected == limit,
                enabled = enabled,
                onClick = { choose(limit) },
                label = { Text(days) },
                modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driving-signal-${group.name}-${limit.days}").semantics { contentDescription = "$groupLabel: $days" },
            )
        }
    }
}

private fun signalGroupLabel(group: DrivingSignalGroup): Int = when (group) {
    DrivingSignalGroup.MOVEMENT -> R.string.analytics_driving_signal_movement
    DrivingSignalGroup.ENGINE -> R.string.analytics_driving_signal_engine
    DrivingSignalGroup.FUEL -> R.string.analytics_driving_signal_fuel
    DrivingSignalGroup.CABIN -> R.string.analytics_driving_signal_cabin
    DrivingSignalGroup.OTHER -> R.string.analytics_driving_signal_other
}

/** Bytes as the driver reads them (decimal KB/MB, one decimal for MB). */
internal fun sizeText(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1_000_000.0)
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes B"
}
