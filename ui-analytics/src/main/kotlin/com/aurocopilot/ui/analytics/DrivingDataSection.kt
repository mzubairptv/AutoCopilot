package com.aurocopilot.ui.analytics

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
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
import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ArchiveStatus
import com.aurocopilot.domain.analytics.DRIVING_DATA_CHOICES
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

    Line(stringResource(R.string.analytics_driving_data_title), strong = true)
    Line(stringResource(R.string.analytics_driving_data_explain), muted = true)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
        FilterChip(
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
            FilterChip(
                selected = policy.drivingData == p,
                enabled = controlsAllowed,
                onClick = {
                    scope.launch(io) {
                        if (retention.set(policy.copy(drivingData = p))) {
                            sweeper?.sweep()
                            refresh++
                        }
                    }
                },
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
            // Guardian G3: turned off with data still kept — say it stays until erased.
            if (policy.drivingData == null) {
                Line(stringResource(R.string.analytics_driving_data_off_kept), modifier = Modifier.testTag("driving-data-off-kept"))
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
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val count = withContext(io) { archive.erase() }
                        erased = count
                        if (count > 0) withContext(io) { activity?.record(ActivityKind.DATA_ERASED, null, null, null) }
                        refresh++
                    }
                },
                modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("driving-data-erase"),
            ) { Text(stringResource(R.string.analytics_driving_data_erase)) }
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
}

/** Bytes as the driver reads them (decimal KB/MB, one decimal for MB). */
internal fun sizeText(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1_000_000.0)
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes B"
}
