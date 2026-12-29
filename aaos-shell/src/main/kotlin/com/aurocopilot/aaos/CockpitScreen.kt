package com.aurocopilot.aaos

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.aurocopilot.app.ModelStatus
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.drivingSurfaceLockFor
import com.aurocopilot.ui.analytics.DiagnosticsSurface
import com.aurocopilot.ui.analytics.LiveSurface
import com.aurocopilot.ui.analytics.MaintenanceSurface
import com.aurocopilot.ui.analytics.TripsSurface
import com.aurocopilot.ui.analytics.AnalyticsUiState
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroIcons

/**
 * Plan Phase 6, widened by OBD-UI plan P3: the cockpit's five destinations. COPILOT is the
 * device-proven conversation surface, unchanged, and the launch destination — so every instrumented
 * proof starts exactly where it always did. LIVE carries the gauges and every discovered signal with
 * its data status; DIAGNOSTICS the stored codes (or the stated reason there are none) and data
 * health; TRIPS the trip history and the score; SYSTEM states what the car, the model and the
 * knowledge base can do. There are no vehicle controls here by decision (plan J-3: a tap-to-command
 * path is an ACR) — climate and audio appear on LIVE as read-only signals.
 */
internal enum class ShellDestination { COPILOT, HOME, LIVE, GRAPHS, DIAGNOSTICS, TRIPS, SERVICE, ACTIVITY, DRIVERS, SYSTEM }

/**
 * ADR-089: the driver roster, the activity log, the retention policy and its sweep, and the
 * driver's trip erase — the graph's books, held as one value so the surfaces get them together.
 */
internal data class ProfileBooks(
    val roster: com.aurocopilot.domain.analytics.DriverRosterBook?,
    val activity: com.aurocopilot.domain.analytics.ActivityBook?,
    val retention: com.aurocopilot.domain.analytics.RetentionBook?,
    val sweeper: com.aurocopilot.domain.analytics.RetentionSweeper?,
    val eraseTrips: (() -> Int)?,
    /** ADR-092: no activity log because its key has no secure custody — stated, never plaintext. */
    val activityCustodyUnavailable: Boolean = false,
    /** ACR-D4 (ADR-128): the driver's own car; null with no secure custody, and the card says why. */
    val vehicleProfile: com.aurocopilot.domain.analytics.VehicleProfileBook? = null,
    /** ACR-D1 (ADR-118): the opt-in driving-data archive and its user-initiated export. */
    val drivingData: com.aurocopilot.domain.analytics.SampleArchive? = null,
    val drivingDataExport: com.aurocopilot.ui.analytics.DrivingDataExport? = null,
)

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
internal fun systemStatusLines(
    status: UiSystemStatus,
    drivingMode: UxMode,
    /** ADR-136: bench test mode states the OBSERVED unknown and why text input is open anyway. */
    benchMode: Boolean = false,
): List<LabelSpec> = listOfNotNull(
    when (status.vehicle) {
        VehicleLink.CONNECTING -> LabelSpec(R.string.shell_status_vehicle_connecting)
        VehicleLink.NOT_CONNECTED -> LabelSpec(R.string.shell_status_vehicle_not_connected)
        VehicleLink.CONNECTED -> when (status.dataOrigin) {
            VehicleDataOrigin.PLATFORM -> LabelSpec(R.string.shell_status_vehicle_platform)
            VehicleDataOrigin.SIMULATED -> LabelSpec(R.string.shell_status_vehicle_simulated)
            // ACR-H1 (ADR-099): a head unit's whole graph reads the car through the OBD-II adapter.
            VehicleDataOrigin.OBD_ADAPTER -> LabelSpec(R.string.shell_status_vehicle_obd)
            // ADR-135 (ACR-H3): bound, but to no vehicle — said as "unavailable", never as "connected".
            VehicleDataOrigin.INFO_ONLY -> LabelSpec(R.string.shell_status_vehicle_info_only)
            null -> LabelSpec(R.string.shell_status_vehicle_connected)
        }
    },
    // ADR-136: only an observed UNKNOWN gates open in bench mode, so only that line changes — and it still says unknown.
    if (benchMode && drivingMode == UxMode.UNKNOWN) LabelSpec(R.string.shell_status_bench_mode) else drivingModeLabel(drivingMode),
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
    ModelStatus.ON_DEVICE_NOT_ENOUGH_MEMORY -> LabelSpec(R.string.shell_status_model_not_enough_memory)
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

/** The rail label for each destination (bilingual resources via [LabelSpec]). */
internal fun destinationLabel(destination: ShellDestination): LabelSpec = when (destination) {
    ShellDestination.COPILOT -> LabelSpec(R.string.shell_nav_copilot)
    ShellDestination.HOME -> LabelSpec(R.string.shell_nav_home)
    ShellDestination.LIVE -> LabelSpec(R.string.shell_nav_live)
    ShellDestination.GRAPHS -> LabelSpec(R.string.shell_nav_graphs)
    ShellDestination.DIAGNOSTICS -> LabelSpec(R.string.shell_nav_diagnostics)
    ShellDestination.TRIPS -> LabelSpec(R.string.shell_nav_trips)
    ShellDestination.SERVICE -> LabelSpec(R.string.shell_nav_service)
    ShellDestination.ACTIVITY -> LabelSpec(R.string.shell_nav_activity)
    ShellDestination.DRIVERS -> LabelSpec(R.string.shell_nav_drivers)
    ShellDestination.SYSTEM -> LabelSpec(R.string.shell_nav_system)
}

internal const val NAV_RAIL_TEST_TAG = "nav-rail"

/** ADR-090: each destination's glyph (always beside its label, never the only carrier of meaning). */
internal fun destinationIcon(destination: ShellDestination): androidx.compose.ui.graphics.vector.ImageVector = when (destination) {
    ShellDestination.COPILOT -> AuroIcons.Copilot
    ShellDestination.HOME -> AuroIcons.Home
    ShellDestination.LIVE -> AuroIcons.Gauge
    ShellDestination.GRAPHS -> AuroIcons.Graph
    ShellDestination.DIAGNOSTICS -> AuroIcons.Diagnostics
    ShellDestination.TRIPS -> AuroIcons.Trips
    ShellDestination.SERVICE -> AuroIcons.Service
    ShellDestination.ACTIVITY -> AuroIcons.Activity
    ShellDestination.DRIVERS -> AuroIcons.Drivers
    ShellDestination.SYSTEM -> AuroIcons.System
}

/** ADR-090: where an overview "Open" link leads. */
internal fun destinationFor(link: com.aurocopilot.ui.analytics.OverviewLink): ShellDestination = when (link) {
    com.aurocopilot.ui.analytics.OverviewLink.LIVE -> ShellDestination.LIVE
    com.aurocopilot.ui.analytics.OverviewLink.DIAGNOSTICS -> ShellDestination.DIAGNOSTICS
    com.aurocopilot.ui.analytics.OverviewLink.TRIPS -> ShellDestination.TRIPS
    com.aurocopilot.ui.analytics.OverviewLink.ACTIVITY -> ShellDestination.ACTIVITY
}

/** One stable tag per rail item, for the device proofs and the Maestro flows. */
internal fun navItemTestTag(destination: ShellDestination): String = "nav-${destination.name.lowercase()}"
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
    maintenance: com.aurocopilot.ui.analytics.MaintenanceController? = null,
    pins: com.aurocopilot.ui.analytics.PinnedSignalsController? = null,
    profiles: ProfileBooks? = null,
    /** ACR-O1 (ADR-091): the OBD-II adapter card, shown above Diagnostics on a build that has one. */
    obdCard: (@Composable () -> Unit)? = null,
    /**
     * ADR-102: one read-only run of the context graph for the System surface's explorer; null while
     * no graph is bound (the explorer then states that). Called off the main thread.
     */
    contextProbe: ((String) -> com.aurocopilot.app.ContextGraphTrace?)? = null,
    copilot: @Composable () -> Unit,
    systemControls: @Composable () -> Unit,
    /** ACR-D3 (ADR-120): the motion-and-speed card on the System surface (null = no motion source). */
    motionCard: (@Composable () -> Unit)? = null,
    /**
     * ADR-136 (ACR-H4): INFO_ONLY bench test mode (debug only). Only the rail and the shown destination are
     * gated on [uiGateMode]; [drivingMode] stays the OBSERVED mode for everything that reports or uses it —
     * the System status line, each page header (where the bench banner replaces the badge), the motion
     * switch, and every vehicle surface, which keep their own fail-closed gates.
     */
    benchMode: Boolean = false,
) {
    val gateMode = uiGateMode(drivingMode, benchMode)
    val shown = effectiveDestination(destination, gateMode, needsAttention)
    // ADR-102: the frame's own motion switch (the dashboards set theirs in DrivingModeLayout).
    androidx.compose.runtime.CompositionLocalProvider(
        com.aurocopilot.ui.analytics.theme.LocalAuroMotion provides com.aurocopilot.ui.analytics.liveShowsFullView(drivingMode),
        // UI audit F01: no Surface sets this here, and Compose's own default is black, which is unreadable on this background.
        androidx.compose.material3.LocalContentColor provides AuroColors.OnSurface,
    ) {
        // OBD-UI plan P6: test tags become resource ids, so UIAutomator and Maestro flows address the
        // same stable tags the Compose device tests use instead of bilingual on-screen text.
        Row(modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
            // Guardian N1: offered only when navigating is possible — never a rail whose taps the
            // forced destination would ignore (the dead-control shape P1/P4 removed).
            // ADR-090/102: icon-over-label items on a quiet surface, the selection a pill behind the glyph.
            // The 76 dp touch floor is kept and the rail SCROLLS: the measured AAOS window is ~554 dp tall
            // (1408x792 px at density ~1.43), which no ten-item rail at that floor can fit.
            if (railOffered(gateMode, needsAttention)) Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(NAV_RAIL_WIDTH)
                    .background(AuroColors.Surface)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 12.dp)
                    .testTag(NAV_RAIL_TEST_TAG),
                verticalArrangement = Arrangement.spacedBy(RAIL_GAP),
            ) {
                ShellDestination.entries.forEach { item ->
                    RailItem(item, chosen = item == shown, onClick = { onNavigate(item) })
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when (shown) {
                    ShellDestination.COPILOT -> copilot()
                    ShellDestination.HOME -> Column(Modifier.fillMaxSize()) {
                        FrameHeader(shown, drivingMode, systemStatus.dataOrigin, benchMode)
                        if (analyticsUiState != null) {
                            com.aurocopilot.ui.analytics.OverviewSurface(
                                uiState = analyticsUiState,
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                roster = profiles?.roster,
                                activity = profiles?.activity,
                                onOpen = { onNavigate(destinationFor(it)) },
                            )
                        } else {
                            Text(
                                labelText(
                                    if (systemStatus.vehicle == VehicleLink.CONNECTING) LabelSpec(R.string.shell_status_vehicle_connecting)
                                    else LabelSpec(R.string.shell_vehicle_unavailable),
                                ),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                    ShellDestination.LIVE, ShellDestination.GRAPHS, ShellDestination.DIAGNOSTICS, ShellDestination.TRIPS -> Column(Modifier.fillMaxSize()) {
                        FrameHeader(shown, drivingMode, systemStatus.dataOrigin, benchMode)
                        if (shown == ShellDestination.DIAGNOSTICS && obdCard != null) {
                            Box(Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp)) { obdCard() }
                        }
                        VehicleSurface(shown, analyticsUiState, systemStatus.vehicle, maintenance, pins)
                    }
                    ShellDestination.SERVICE -> Column(Modifier.fillMaxSize()) {
                        FrameHeader(shown, drivingMode, systemStatus.dataOrigin, benchMode)
                        if (maintenance != null) {
                            MaintenanceSurface(maintenance, analyticsUiState, Modifier.fillMaxSize().padding(24.dp))
                        } else {
                            Text(labelText(LabelSpec(R.string.shell_service_unavailable)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(24.dp))
                        }
                    }
                    ShellDestination.ACTIVITY -> Column(Modifier.fillMaxSize()) {
                        FrameHeader(shown, drivingMode, systemStatus.dataOrigin, benchMode)
                        val activity = profiles?.activity
                        if (activity != null) {
                            com.aurocopilot.ui.analytics.ActivitySurface(activity, profiles.roster, drivingMode, Modifier.fillMaxSize().padding(24.dp))
                        } else {
                            val reason = if (profiles?.activityCustodyUnavailable == true) R.string.shell_activity_custody_unavailable else R.string.shell_profiles_unavailable
                            Text(labelText(LabelSpec(reason)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(24.dp))
                        }
                    }
                    ShellDestination.DRIVERS -> Column(Modifier.fillMaxSize()) {
                        FrameHeader(shown, drivingMode, systemStatus.dataOrigin, benchMode)
                        val roster = profiles?.roster
                        if (roster != null) {
                            com.aurocopilot.ui.analytics.DriversSurface(roster, profiles.activity, drivingMode, Modifier.fillMaxSize().padding(24.dp)) {
                                val car = profiles.vehicleProfile
                                if (car != null) {
                                    com.aurocopilot.ui.analytics.YourCarCard(car, analyticsUiState, drivingMode)
                                } else if (profiles.activityCustodyUnavailable) {
                                    Text(labelText(LabelSpec(R.string.shell_your_car_custody_unavailable)), style = MaterialTheme.typography.bodyLarge)
                                }
                            }
                        } else {
                            Text(labelText(LabelSpec(R.string.shell_profiles_unavailable)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(24.dp))
                        }
                    }
                    ShellDestination.SYSTEM -> Column(Modifier.fillMaxSize()) {
                        FrameHeader(shown, drivingMode, systemStatus.dataOrigin, benchMode)
                        SystemSurface(systemStatus, drivingMode, benchMode) {
                            AgentGraphCard(contextProbe)
                            systemControls()
                            motionCard?.invoke()
                            profiles?.retention?.let { retention ->
                                com.aurocopilot.ui.analytics.DataPrivacyCard(
                                    retention = retention,
                                    sweeper = profiles.sweeper,
                                    onEraseTrips = profiles.eraseTrips,
                                    activity = profiles.activity,
                                    drivingMode = drivingMode,
                                    drivingData = profiles.drivingData,
                                    drivingDataExport = profiles.drivingDataExport,
                                )
                            }
                        }
                    }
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
private fun FrameHeader(destination: ShellDestination, drivingMode: UxMode, dataOrigin: VehicleDataOrigin?, benchMode: Boolean) {
    // ADR-102: the destination's name heads the page, the ambient facts sit beside it as before.
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(
            labelText(destinationLabel(destination)),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            color = AuroColors.OnSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
            maxLines = 1,
        )
        // ADR-136: on every page in bench test mode, the warning replaces the badge (never "parked").
        if (benchMode) BenchModeBanner() else DrivingModeBadge(drivingMode)
        if (dataOrigin == VehicleDataOrigin.SIMULATED) SimulatedDataChip()
        // ADR-135: an INFO_ONLY build states on every page that no vehicle data exists here.
        if (dataOrigin == VehicleDataOrigin.INFO_ONLY) InfoOnlyChip()
    }
}

@Composable
private fun VehicleSurface(
    destination: ShellDestination,
    analyticsUiState: AnalyticsUiState?,
    link: VehicleLink,
    maintenance: com.aurocopilot.ui.analytics.MaintenanceController?,
    pins: com.aurocopilot.ui.analytics.PinnedSignalsController?,
) {
    if (analyticsUiState != null) {
        // Full height: each surface scrolls internally (DrivingModeLayout) and gates its own
        // content while driving.
        val modifier = Modifier.fillMaxSize().padding(24.dp)
        when (destination) {
            ShellDestination.LIVE -> LiveSurface(analyticsUiState, modifier, pins)
            ShellDestination.GRAPHS -> com.aurocopilot.ui.analytics.GraphsSurface(analyticsUiState, modifier)
            ShellDestination.DIAGNOSTICS -> DiagnosticsSurface(analyticsUiState, modifier, maintenance)
            ShellDestination.TRIPS -> TripsSurface(analyticsUiState, modifier)
            else -> error("not a vehicle surface: $destination")
        }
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
private fun SystemSurface(status: UiSystemStatus, drivingMode: UxMode, benchMode: Boolean, controls: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().testTag(SYSTEM_STATUS_TEST_TAG),
            colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(com.aurocopilot.ui.analytics.theme.AuroShape.CardRadius),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(labelText(LabelSpec(R.string.shell_status_title)), style = MaterialTheme.typography.titleMedium)
                systemStatusLines(status, drivingMode, benchMode).forEach { line ->
                    Text(labelText(line), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        controls()
    }
}

private val NAV_RAIL_WIDTH = 140.dp

/**
 * ADR-090: the gap between rail items (the touch floor stays 76 dp; see CockpitTokensTest).
 * ADR-102: zero, because the selection is now a pill behind the glyph rather than a fill of the
 * whole item, so items need no gap to stay distinct. (The rail scrolls; see the frame's comment.)
 */
internal val RAIL_GAP = 0.dp

/**
 * One rail destination: its glyph over its label. ADR-102: the selection is a pill behind the glyph
 * (the Material 3 rail pattern). It eases in only when [com.aurocopilot.ui.analytics.theme.LocalAuroMotion]
 * allows (parked), the same switch every other surface uses, so a later change to when the rail is
 * offered cannot bring motion back for a moving driver. The whole 76 dp item stays the target.
 */
@Composable
private fun RailItem(item: ShellDestination, chosen: Boolean, onClick: () -> Unit) {
    val label = labelText(destinationLabel(item))
    val target = if (chosen) AuroColors.AccentContainer else androidx.compose.ui.graphics.Color.Transparent
    val pill = if (com.aurocopilot.ui.analytics.theme.LocalAuroMotion.current) {
        androidx.compose.animation.animateColorAsState(target).value
    } else {
        target
    }
    androidx.compose.material3.Surface(
        onClick = onClick,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .testTag(navItemTestTag(item))
            .semantics {
                selected = chosen
                role = androidx.compose.ui.semantics.Role.Tab
            },
    ) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp, horizontal = 2.dp),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, androidx.compose.ui.Alignment.CenterVertically),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 60.dp, height = 34.dp)
                    .background(pill, androidx.compose.foundation.shape.RoundedCornerShape(17.dp)),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                androidx.compose.material3.Icon(
                    imageVector = destinationIcon(item),
                    contentDescription = null, // the label below is the accessible name
                    tint = if (chosen) AuroColors.BrandStart else AuroColors.OnSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
            // Two lines at the smaller label size, centred: a long word ("Diagnostics", a Nastaliq
            // label) wraps whole instead of being cut to "Diagnost…" (guardian, ADR-090).
            Text(
                label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (chosen) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                ),
                color = if (chosen) AuroColors.OnSurface else AuroColors.OnSurfaceVariant,
                maxLines = 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}
