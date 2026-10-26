package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ADR-102: renders the README's animation frames from the REAL composables — the Graphs plotter
 * scrolling through a simulated drive, and the Live gauges following it. Opt-in
 * (`-Paaos.showcase=true`); frames land in build/outputs/roborazzi/showcase/ and
 * tools/media/build_readme_media.py turns them into GIFs. Presentation only: the data is a
 * synthetic drive, and the surfaces label it SIMULATED exactly as they would on a simulated build.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h792dp-land-mdpi")
class ReadmeShowcaseHostTest {

    @get:Rule
    val compose = createComposeRule()

    // Anchored to the wall clock: Live judges freshness against Instant.now(), so a fixed date would
    // render every reading STALE. The drive is fed up to ~2 min after this.
    private val start: Instant = Instant.now().minusSeconds(120)

    private fun metric(id: String, category: MetricCategory, type: MetricDataType, unit: String?) = MetricDescriptor(
        id = id, label = id, category = category, dataType = type, unit = unit, propertyId = id,
        source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "m/s")
    private val rpm = metric(MetricIds.ENGINE_RPM, MetricCategory.POWERTRAIN, MetricDataType.INT, "rpm")
    private val coolant = metric(MetricIds.COOLANT_TEMP, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "°C")
    private val load = metric(MetricIds.ENGINE_LOAD, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "%")
    private val fuel = metric(MetricIds.FUEL_LEVEL, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
    private val metrics = listOf(speed, rpm, coolant, load, fuel)

    /** A plausible urban drive, second by second: speed in m/s like the platform delivers it. */
    private fun drive(t: Int): Map<String, Double> {
        val kph = max(0.0, 38 + 22 * sin(t / 9.0) + 8 * sin(t / 3.7))
        val gearRatio = when {
            kph < 18 -> 95.0
            kph < 35 -> 62.0
            kph < 55 -> 44.0
            else -> 34.0
        }
        return mapOf(
            speed.id to kph / 3.6,
            rpm.id to 800 + kph * gearRatio + 120 * sin(t / 2.1),
            coolant.id to 82 + 8 * (1 - kotlin.math.exp(-t / 70.0)),
            load.id to (28 + 30 * sin(t / 9.0 + 0.6) + 6 * sin(t / 1.7)).coerceIn(5.0, 95.0),
            fuel.id to 41.0 - t * 0.002,
        )
    }

    private class State(metrics: List<MetricDescriptor>) : AnalyticsUiState {
        val readingsFlow = MutableStateFlow<Map<String, MetricValue>>(emptyMap())
        val seriesFlow = MutableStateFlow<Map<String, MetricSeries>>(emptyMap())
        override val isAnalyticsActive = true
        override val availableMetrics = metrics
        override val latestReadings: StateFlow<Map<String, MetricValue>> = readingsFlow
        override val series: StateFlow<Map<String, MetricSeries>> = seriesFlow
        override val aggregates: StateFlow<Map<String, MetricAggregates>> = MutableStateFlow(emptyMap())
        override val currentTrip: StateFlow<TripSummary?> = MutableStateFlow(null)
        override val recentTrips: StateFlow<List<TripSummary>> = MutableStateFlow(emptyList())
        override val latestScore: StateFlow<DrivingScore?> = MutableStateFlow(null)
        override val tripHistoryProblem: StateFlow<String?> = MutableStateFlow(null)
        override val drivingMode: StateFlow<UxMode> = MutableStateFlow(UxMode.PARKED)
        override val dataOrigin: VehicleDataOrigin = VehicleDataOrigin.SIMULATED
        override val diagnostics: StateFlow<DiagnosticsReading?> = MutableStateFlow(null)
        override val evBatteryLevel: StateFlow<MetricValue?> = MutableStateFlow(null)
        override val evChargePortConnected: StateFlow<MetricValue?> = MutableStateFlow(null)
        override val evBatteryCapacity: StateFlow<MetricValue?> = MutableStateFlow(null)
        override val evInstantaneousChargeRate: StateFlow<MetricValue?> = MutableStateFlow(null)
        override fun updateDrivingMode(mode: UxMode) = Unit
        override fun refreshTrips() = Unit
        override fun refreshDiagnostics() = Unit
    }

    private var now: Instant = start

    /** Feeds seconds 0..[t] of the drive into the state, as the collector would have. */
    private fun feed(state: State, t: Int) {
        now = start.plusSeconds(t.toLong())
        val points = (0..t).map { s -> s to drive(s) }
        state.seriesFlow.value = metrics.associate { d ->
            d.id to MetricSeries(d.id, d.unit, points.map { (s, v) -> MetricPoint(start.plusSeconds(s.toLong()).toEpochMilli(), v.getValue(d.id)) })
        }
        state.readingsFlow.value = drive(t).mapValues { (_, v) -> MetricValue.Success(Value.NumberValue(v), now) }
    }

    private fun frames(name: String, state: State, from: Int, count: Int, content: @androidx.compose.runtime.Composable () -> Unit, before: () -> Unit = {}) {
        feed(state, from)
        compose.setContent {
            MaterialTheme(colorScheme = auroColorScheme()) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background).padding(24.dp)) { content() }
            }
        }
        compose.waitForIdle()
        before()
        repeat(count) { i ->
            feed(state, from + i)
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/showcase/${name}_%03d.png".format(i))
        }
    }

    @Test
    fun `graphs overlay scrolling through a drive`() {
        assumeTrue(System.getProperty("aaos.showcase") == "true")
        val state = State(metrics)
        frames("graphs_overlay", state, from = 70, count = 40, content = { GraphsSurface(state, Modifier.fillMaxSize(), clock = { now }) }) {
            compose.onNodeWithTag(graphLayoutTestTag(GraphLayout.OVERLAY)).performClick()
        }
    }

    @Test
    fun `graphs stacked scrolling through a drive`() {
        assumeTrue(System.getProperty("aaos.showcase") == "true")
        val state = State(metrics)
        frames("graphs_stacked", state, from = 70, count = 40, content = { GraphsSurface(state, Modifier.fillMaxSize(), clock = { now }) })
    }

    @Test
    fun `live gauges following a drive`() {
        assumeTrue(System.getProperty("aaos.showcase") == "true")
        val state = State(metrics)
        frames("live_gauges", state, from = 10, count = 40, content = { LiveSurface(state, Modifier.fillMaxSize()) })
    }
}
