package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.auroColorScheme
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Graphs rung (ADR-102): host-side validation of the live plotter — NO emulator. Compose under
 * Robolectric, assertions on the semantics tree, renders captured by Roborazzi. The window's right
 * edge is pinned through the surface's clock so every render plots the same minute.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h1600dp-land-mdpi")
class GraphsSurfaceHostTest {

    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().getString(id, *args)

    private val now: Instant = Instant.parse("2026-10-26T09:00:00Z")

    private fun metric(id: String, category: MetricCategory, type: MetricDataType, unit: String?) = MetricDescriptor(
        id = id, label = id, category = category, dataType = type, unit = unit, propertyId = id,
        source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "m/s")
    private val rpm = metric(MetricIds.ENGINE_RPM, MetricCategory.POWERTRAIN, MetricDataType.INT, "rpm")
    private val coolant = metric(MetricIds.COOLANT_TEMP, MetricCategory.ENVIRONMENT, MetricDataType.FLOAT, "°C")
    private val load = metric(MetricIds.ENGINE_LOAD, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
    private val fuel = metric(MetricIds.FUEL_LEVEL, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
    private val gear = metric(MetricIds.GEAR_SELECTION, MetricCategory.POWERTRAIN, MetricDataType.INT, ENUM_CODE_UNIT)

    /** One reading per second for the last [seconds], shaped by [f] (t = 0 is the oldest). */
    private fun ramp(d: MetricDescriptor, seconds: Int = 75, f: (Int) -> Double) =
        MetricSeries(d.id, d.unit, (0 until seconds).map { t -> MetricPoint(now.minusSeconds((seconds - 1 - t).toLong()).toEpochMilli(), f(t)) })

    private val driveSeries = mapOf(
        speed.id to ramp(speed) { t -> 8.0 + t * 0.12 + 1.2 * sin(t / 5.0) },
        rpm.id to ramp(rpm) { t -> 1_700.0 + t * 9 + 260 * sin(t / 4.0) },
        coolant.id to ramp(coolant) { t -> 82.0 + t * 0.09 },
        load.id to ramp(load) { t -> 34.0 + 6 * sin(t / 7.0) },
        fuel.id to ramp(fuel) { 41.0 },
    )

    private fun latest(series: Map<String, MetricSeries>) =
        series.mapValues { (_, s) -> MetricValue.Success(Value.NumberValue(s.points.last().value), Instant.ofEpochMilli(s.points.last().timestampEpochMs)) }

    private fun render(state: AnalyticsUiState) {
        compose.setContent {
            MaterialTheme(colorScheme = auroColorScheme()) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background).padding(24.dp)) {
                    GraphsSurface(state, Modifier.fillMaxSize(), clock = { now })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    private fun parked(series: Map<String, MetricSeries> = driveSeries, metrics: List<MetricDescriptor> = listOf(speed, rpm, coolant, load, fuel, gear)) =
        GraphsFakeUiState(metrics, latest(series), series, VehicleDataOrigin.PLATFORM, UxMode.PARKED)

    @Test
    fun `parked - the classic four as strip charts, with stats and observations`() {
        render(parked())
        listOf(speed, rpm, coolant, load).forEach { compose.onNodeWithTag(graphChartTestTag(it.id)).assertExists() }
        compose.onAllNodesWithTag(graphChartTestTag(fuel.id)).assertCountEquals(0)
        compose.onAllNodesWithTag(graphChipTestTag(gear.id)).assertCountEquals(0) // an enum code is never offered
        compose.onNodeWithTag(GRAPHS_OBSERVATIONS_TEST_TAG).assertExists()
        compose.onNodeWithTag("graph-note-${coolant.id}").assertExists()
        capture("graphs_stacked")
    }

    @Test
    fun `overlay draws every chosen signal in one chart with a legend`() {
        render(parked())
        compose.onNodeWithTag(graphLayoutTestTag(GraphLayout.OVERLAY)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(GRAPH_OVERLAY_TEST_TAG).assertExists()
        compose.onAllNodesWithTag(graphChartTestTag(speed.id)).assertCountEquals(0)
        compose.onNodeWithText(str(R.string.analytics_graphs_overlay_hint)).assertExists()
        capture("graphs_overlay")
    }

    @Test
    fun `chips toggle the plot, and a fifth signal is refused at the cap`() {
        render(parked())
        compose.onNodeWithTag(graphChipTestTag(fuel.id)).assertIsNotEnabled()
        compose.onNodeWithTag(graphChipTestTag(speed.id)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(graphChartTestTag(speed.id)).assertCountEquals(0)
        compose.onNodeWithTag(graphChipTestTag(fuel.id)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(graphChartTestTag(fuel.id)).assertExists()
    }

    @Test
    fun `the window changes what is plotted and pause states itself`() {
        render(parked())
        compose.onNodeWithTag(graphWindowTestTag(GraphWindow.SECONDS_30)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(graphWindowTestTag(GraphWindow.SECONDS_30)).assertIsSelected()
        compose.onNodeWithTag(graphWindowTestTag(GraphWindow.MINUTE_1)).assertIsNotSelected()
        compose.onNodeWithTag(GRAPHS_PAUSE_TEST_TAG).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.analytics_graphs_paused)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_graphs_resume)).assertExists()
    }

    @Test
    fun `a signal with no readings in the window says so - never a flat zero`() {
        val stale = driveSeries + (coolant.id to MetricSeries(coolant.id, "°C", listOf(MetricPoint(now.minusSeconds(900).toEpochMilli(), 88.0))))
        render(parked(stale))
        compose.onNodeWithTag(graphChartTestTag(coolant.id)).performScrollTo()
        compose.onNodeWithText(str(R.string.analytics_graphs_waiting)).assertExists()
    }

    @Test
    fun `while driving or unknown the plotter is parked-only`() {
        val state = GraphsFakeUiState(listOf(speed, rpm), latest(driveSeries).filterKeys { it in setOf(speed.id, rpm.id) }, driveSeries, VehicleDataOrigin.PLATFORM, UxMode.DRIVING)
        render(state)
        listOf(UxMode.DRIVING, UxMode.UNKNOWN).forEach { mode ->
            state.updateDrivingMode(mode)
            compose.waitForIdle()
            compose.onNodeWithText(str(R.string.analytics_graphs_parked_only)).assertExists()
            compose.onAllNodesWithTag(graphChartTestTag(speed.id)).assertCountEquals(0)
        }
    }

    @Test
    fun `a car with nothing plottable says so`() {
        render(GraphsFakeUiState(listOf(gear), emptyMap(), emptyMap(), VehicleDataOrigin.PLATFORM, UxMode.PARKED))
        compose.onNodeWithText(str(R.string.analytics_graphs_no_signals)).assertExists()
    }

    @Test
    fun `simulated data is labelled on every strip`() {
        render(GraphsFakeUiState(listOf(speed), latest(driveSeries).filterKeys { it == speed.id }, driveSeries, VehicleDataOrigin.SIMULATED, UxMode.PARKED))
        compose.onNodeWithTag(dataStatusTestTag(DataStatus.SIMULATED)).assertExists()
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(expected: Int) {
    val actual = fetchSemanticsNodes().size
    check(actual == expected) { "expected $expected nodes, found $actual" }
}

/** The port, faked: plain flows over fixed data. */
private class GraphsFakeUiState(
    metrics: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    series: Map<String, MetricSeries>,
    origin: VehicleDataOrigin?,
    mode: UxMode,
) : AnalyticsUiState {
    override val isAnalyticsActive: Boolean = true
    override val availableMetrics: List<MetricDescriptor> = metrics
    override val latestReadings: StateFlow<Map<String, MetricValue>> = MutableStateFlow(readings)
    override val series: StateFlow<Map<String, MetricSeries>> = MutableStateFlow(series)
    override val aggregates: StateFlow<Map<String, MetricAggregates>> = MutableStateFlow(emptyMap())
    override val currentTrip: StateFlow<TripSummary?> = MutableStateFlow(null)
    override val recentTrips: StateFlow<List<TripSummary>> = MutableStateFlow(emptyList())
    override val latestScore: StateFlow<DrivingScore?> = MutableStateFlow(null)
    override val tripHistoryProblem: StateFlow<String?> = MutableStateFlow(null)
    private val _mode = MutableStateFlow(mode)
    override val drivingMode: StateFlow<UxMode> = _mode
    override val dataOrigin: VehicleDataOrigin? = origin
    override val diagnostics: StateFlow<DiagnosticsReading?> = MutableStateFlow(null)
    override val evBatteryLevel: StateFlow<MetricValue?> = MutableStateFlow(null)
    override val evChargePortConnected: StateFlow<MetricValue?> = MutableStateFlow(null)
    override val evBatteryCapacity: StateFlow<MetricValue?> = MutableStateFlow(null)
    override val evInstantaneousChargeRate: StateFlow<MetricValue?> = MutableStateFlow(null)
    override fun updateDrivingMode(mode: UxMode) { _mode.value = mode }
    override fun refreshTrips() = Unit
    override fun refreshDiagnostics() = Unit
}
