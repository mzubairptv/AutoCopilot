package com.aurocopilot.aaos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aurocopilot.app.ModelStatus
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.drivingSurfaceLockFor
import com.aurocopilot.ui.analytics.AnalyticsDashboard
import com.aurocopilot.ui.analytics.AnalyticsUiState

/**
 * Plan Phase 6: the cockpit's three destinations. COPILOT is the device-proven conversation
 * surface, unchanged, and the launch destination — so every instrumented proof starts exactly
 * where it always did. VEHICLE gives the analytics dashboard the full height instead of a share of
 * the conversation column; SYSTEM states what the car, the model and the knowledge base can do.
 * There are no vehicle controls here by decision (plan J-3: a tap-to-command path is an ACR).
 */
internal enum class ShellDestination { COPILOT, VEHICLE, SYSTEM }

/** Whether the vehicle side is bound — the System surface's first line. */
internal enum class VehicleLink { CONNECTED, CONNECTING, NOT_CONNECTED }

/** What the System surface states; built by the Activity from the bound graph. */
internal data class UiSystemStatus(
    val vehicle: VehicleLink,
    /** The bound graph's DECLARED origin (ADR-072 D2); null = undeclared, stated as plain "connected". */
    val dataOrigin: VehicleDataOrigin?,
    val model: ModelStatus?,
    val knowledgeSections: Int?,
)

/** The status lines, in order. Pure, so the JVM tests pin every mapping. */
internal fun systemStatusLines(status: UiSystemStatus, drivingMode: UxMode): List<LabelSpec> = listOfNotNull(
    when (status.vehicle) {
        VehicleLink.CONNECTING -> LabelSpec(R.string.shell_status_vehicle_connecting)
        VehicleLink.NOT_CONNECTED -> LabelSpec(R.string.shell_status_vehicle_not_connected)
        VehicleLink.CONNECTED -> when (status.dataOrigin) {
            VehicleDataOrigin.PLATFORM -> LabelSpec(R.string.shell_status_vehicle_platform)
            VehicleDataOrigin.SIMULATED -> LabelSpec(R.string.shell_status_vehicle_simulated)
            null -> LabelSpec(R.string.shell_status_vehicle_connected)
        }
    },
    drivingModeLabel(drivingMode),
    status.model?.let(::modelStatusLabel),
    status.knowledgeSections?.let { LabelSpec(R.string.shell_status_knowledge, listOf(it.toString())) }
        ?: LabelSpec(R.string.shell_status_knowledge_unavailable),
)

/** One distinct resource per model state — an absent model never reads as a working one. */
internal fun modelStatusLabel(model: ModelStatus): LabelSpec = when (model) {
    ModelStatus.DEMO_SCRIPT -> LabelSpec(R.string.shell_status_model_demo)
    ModelStatus.LOCAL_SERVER -> LabelSpec(R.string.shell_status_model_server)
    ModelStatus.OVERRIDDEN -> LabelSpec(R.string.shell_status_model_overridden)
    ModelStatus.ON_DEVICE_READY -> LabelSpec(R.string.shell_status_model_ready)
    ModelStatus.ON_DEVICE_NOT_LOADED -> LabelSpec(R.string.shell_status_model_not_loaded)
    ModelStatus.ON_DEVICE_MODEL_ABSENT -> LabelSpec(R.string.shell_status_model_absent)
    ModelStatus.ON_DEVICE_ENGINE_ABSENT -> LabelSpec(R.string.shell_status_model_engine_absent)
    ModelStatus.ON_DEVICE_UNAVAILABLE -> LabelSpec(R.string.shell_status_model_unavailable)
}

/**
 * Plan Phase 6 (guardian F1): the destination actually SHOWN. While the mode is restrictive the
 * rail is not offered and the conversation surface is shown; and whenever something needs the
 * driver — a pending confirmation, a standing turn failure, a memory or vehicle-bind error — the
 * conversation surface is shown too, because that is where those are stated and answered
 * (ADR-064 D2/D3: they are always present). The SELECTED destination is kept, so the driver
 * returns to it once neither holds.
 */
internal fun effectiveDestination(
    selected: ShellDestination,
    drivingMode: UxMode,
    needsAttention: Boolean,
): ShellDestination =
    if (!drivingSurfaceLockFor(drivingMode).navigation || needsAttention) ShellDestination.COPILOT else selected

/** Whether the rail is shown: parked, and nothing needs the driver on the conversation surface. */
internal fun railOffered(drivingMode: UxMode, needsAttention: Boolean): Boolean =
    drivingSurfaceLockFor(drivingMode).navigation && !needsAttention

internal fun destinationLabel(destination: ShellDestination): LabelSpec = when (destination) {
    ShellDestination.COPILOT -> LabelSpec(R.string.shell_nav_copilot)
    ShellDestination.VEHICLE -> LabelSpec(R.string.shell_nav_vehicle)
    ShellDestination.SYSTEM -> LabelSpec(R.string.shell_nav_system)
}

internal const val NAV_RAIL_TEST_TAG = "nav-rail"
internal const val SYSTEM_STATUS_TEST_TAG = "system-status"

/**
 * The cockpit frame: the destination rail and the selected surface. [copilot] is the existing
 * conversation surface; [systemControls] the existing memory/language controls, re-hosted.
 */
@Composable
internal fun CockpitScreen(
    destination: ShellDestination,
    onNavigate: (ShellDestination) -> Unit,
    systemStatus: UiSystemStatus,
    drivingMode: UxMode,
    analyticsUiState: AnalyticsUiState?,
    needsAttention: Boolean,
    copilot: @Composable () -> Unit,
    systemControls: @Composable () -> Unit,
) {
    val shown = effectiveDestination(destination, drivingMode, needsAttention)
    Row(modifier = Modifier.fillMaxSize()) {
        // Guardian N1: offered only when navigating is possible — never a rail whose taps the
        // forced destination would ignore (the dead-control shape P1/P4 removed).
        if (railOffered(drivingMode, needsAttention)) Column(
            modifier = Modifier.fillMaxHeight().width(NAV_RAIL_WIDTH).padding(12.dp).testTag(NAV_RAIL_TEST_TAG),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShellDestination.entries.forEach { item ->
                val label = labelText(destinationLabel(item))
                val chosen = item == shown
                val modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp).semantics { selected = chosen }
                if (chosen) {
                    Button(onClick = { onNavigate(item) }, modifier = modifier) { Text(label) }
                } else {
                    OutlinedButton(onClick = { onNavigate(item) }, modifier = modifier) { Text(label) }
                }
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            when (shown) {
                ShellDestination.COPILOT -> copilot()
                ShellDestination.VEHICLE -> Column(Modifier.fillMaxSize()) {
                    FrameHeader(drivingMode, systemStatus.dataOrigin)
                    VehicleSurface(analyticsUiState, systemStatus.vehicle)
                }
                ShellDestination.SYSTEM -> Column(Modifier.fillMaxSize()) {
                    FrameHeader(drivingMode, systemStatus.dataOrigin)
                    SystemSurface(systemStatus, drivingMode, systemControls)
                }
            }
        }
    }
}

/**
 * Guardian F1/F2: the ambient facts every destination carries — the driving-mode badge (ADR-064 D3)
 * and, on a SIMULATED build, the simulated-data chip (ADR-072 D6), so simulated telemetry never
 * passes for real values on the full-height dashboard.
 */
@Composable
private fun FrameHeader(drivingMode: UxMode, dataOrigin: VehicleDataOrigin?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DrivingModeBadge(drivingMode)
        if (dataOrigin == VehicleDataOrigin.SIMULATED) SimulatedDataChip()
    }
}

@Composable
private fun VehicleSurface(analyticsUiState: AnalyticsUiState?, link: VehicleLink) {
    if (analyticsUiState != null) {
        // Full height: the dashboard scrolls internally (DrivingModeLayout) and gates its own
        // interactions while driving.
        AnalyticsDashboard(uiState = analyticsUiState, modifier = Modifier.fillMaxSize().padding(24.dp))
    } else {
        Text(
            labelText(
                if (link == VehicleLink.CONNECTING) LabelSpec(R.string.shell_status_vehicle_connecting)
                else LabelSpec(R.string.shell_vehicle_unavailable),
            ),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(24.dp),
        )
    }
}

@Composable
private fun SystemSurface(status: UiSystemStatus, drivingMode: UxMode, controls: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth().testTag(SYSTEM_STATUS_TEST_TAG)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(labelText(LabelSpec(R.string.shell_status_title)), style = MaterialTheme.typography.titleMedium)
                systemStatusLines(status, drivingMode).forEach { line ->
                    Text(labelText(line), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        controls()
    }
}

private val NAV_RAIL_WIDTH = 168.dp
