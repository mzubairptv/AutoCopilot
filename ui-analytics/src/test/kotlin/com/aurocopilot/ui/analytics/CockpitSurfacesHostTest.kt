package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.ScoreComponentIds
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import java.util.UUID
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
 * Host-side validation of the ADR-076/078 cockpit surfaces — NO emulator. Compose runs on the JVM
 * under Robolectric; every case asserts on the composed semantics tree, and the screen states are
 * also captured as PNGs by Roborazzi (native graphics) under `build/outputs/roborazzi/`.
 *
 * What this is NOT: a render on an AAOS display. The theme here is the shell's palette applied to
 * a plain Material3 dark scheme, the window is a 1240x792 dp approximation of the automotive window
 * minus the rail, and no car service exists. Layout floors and real-display rendering stay device
 * proofs (LayoutRegressionDeviceTest, CockpitDeviceTest).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h792dp-land-mdpi")
class CockpitSurfacesHostTest {

    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    private val now: Instant = Instant.now()
    private val fresh: Instant = now.minusSeconds(3)
    private val stale: Instant = now.minus(STALE_AFTER).minusSeconds(60)

    private fun metric(id: String, category: MetricCategory, type: MetricDataType, unit: String?) = MetricDescriptor(
        id = id, label = id, category = category, dataType = type, unit = unit, propertyId = id,
        source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "m/s")
    private val rpm = metric(MetricIds.ENGINE_RPM, MetricCategory.POWERTRAIN, MetricDataType.INT, "rpm")
    private val coolant = metric(MetricIds.COOLANT_TEMP, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "°C")
    private val fuel = metric(MetricIds.FUEL_LEVEL, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
    private val fuelLow = metric(MetricIds.FUEL_LEVEL_LOW, MetricCategory.ENERGY, MetricDataType.BOOLEAN, null)
    private val cabin = metric(MetricIds.HVAC_TEMPERATURE, MetricCategory.HVAC, MetricDataType.FLOAT, "°C")

    private fun n(v: Double, at: Instant = fresh) = MetricValue.Success(Value.NumberValue(v), at)
    private fun b(v: Boolean, at: Instant = fresh) = MetricValue.Success(Value.BooleanValue(v), at)

    private fun render(state: AnalyticsUiState, surface: @androidx.compose.runtime.Composable (AnalyticsUiState) -> Unit) {
        compose.setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = AuroColors.Background,
                    surface = AuroColors.Surface,
                    surfaceContainerLow = AuroColors.SurfaceVariant,
                    onSurface = AuroColors.OnSurface,
                    onSurfaceVariant = AuroColors.OnSurfaceVariant,
                    outline = AuroColors.Outline,
                    error = AuroColors.Error,
                ),
            ) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background)) { surface(state) }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    // ------------------------------------------------------------------ Live

    @Test
    fun `live while parked - gauges, every signal with its status, absent signals listed, no raw ids`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, rpm, coolant, fuel, fuelLow, cabin),
            readings = mapOf(
                speed.id to n(13.9), rpm.id to n(2_100.0), coolant.id to n(88.0),
                fuel.id to n(41.0), fuelLow.id to b(false), cabin.id to n(21.5),
            ),
            origin = VehicleDataOrigin.PLATFORM,
        )
        render(state) { LiveSurface(it) }

        compose.onNodeWithTag(LIVE_SURFACE_TEST_TAG).assertExists()
        compose.onNodeWithText(str(R.string.analytics_gauges)).assertExists()
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.LIVE)).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "no Live chip" } }
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.SIMULATED)).assertCountEquals(0)
        // Known signals this vehicle does not publish are listed, never drawn as a zero.
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.UNSUPPORTED)).fetchSemanticsNodes().let { check(it.size == 1) { "expected one unsupported line" } }
        // Human-readable names, never ids.
        compose.onNodeWithText(str(R.string.analytics_warning_fuel_low)).assertExists()
        compose.onAllNodesWithText("FUEL_LEVEL_LOW", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("_", substring = true).assertCountEquals(0)
        capture("cockpit_live_parked")
    }

    @Test
    fun `live while driving - only the glance tiles, no gauges and no charts`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, rpm, coolant, fuel),
            readings = mapOf(speed.id to n(16.7), rpm.id to n(2_400.0), coolant.id to n(90.0), fuel.id to n(40.0)),
            origin = VehicleDataOrigin.PLATFORM,
            mode = UxMode.DRIVING,
        )
        render(state) { LiveSurface(it) }
        compose.onNodeWithText(str(R.string.analytics_glance)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_gauges)).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_live_charts)).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_metric_engine_rpm)).assertCountEquals(0) // not a glance metric
    }

    // ------------------------------------------------------------------ Diagnostics

    @Test
    fun `diagnostics - a vehicle-reported low-fuel warning on a simulated build, with labelled demo codes`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuel, fuelLow),
            readings = mapOf(fuel.id to n(12.0), fuelLow.id to b(true)),
            origin = VehicleDataOrigin.SIMULATED,
            diagnostics = DiagnosticsReading.Codes(listOf(TroubleCode("P1001"), TroubleCode("B1002"), TroubleCode("U1003")), VehicleDataOrigin.SIMULATED, now),
        )
        render(state) { DiagnosticsSurface(it) }

        compose.onNodeWithTag("warning-${MetricIds.FUEL_LEVEL_LOW}").assertExists()
        compose.onNodeWithText(str(R.string.analytics_warning_active)).assertExists()
        compose.onNodeWithTag(dtcTestTag(TroubleCode("P1001"))).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_dtc_demo)).fetchSemanticsNodes().let { check(it.size == 3) { "every demo code must say so: ${it.size}" } }
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.LIVE)).assertCountEquals(0)
        // Host-render finding: the health card must not deny a code source the screen just listed.
        compose.onAllNodesWithText(str(R.string.analytics_health_diagnostics_unavailable)).assertCountEquals(0)
        capture("cockpit_diagnostics_warning_reported")
    }

    @Test
    fun `diagnostics - a car that offers no warning signal says so, never 'no warnings'`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuel),
            readings = mapOf(fuel.id to n(55.0)),
            origin = VehicleDataOrigin.PLATFORM,
            diagnostics = DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API),
        )
        render(state) { DiagnosticsSurface(it) }

        compose.onNodeWithText(str(R.string.analytics_warnings_no_signals)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_dtc_not_available)).assertExists()
        compose.onAllNodesWithText("no warnings", substring = true, ignoreCase = true).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_warning_clear)).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_dtc_none)).assertCountEquals(0) // unavailable is not "none stored"
        compose.onAllNodesWithText(str(R.string.analytics_health_diagnostics_unavailable)).assertCountEquals(1)
        capture("cockpit_diagnostics_no_warning_signal")
    }

    @Test
    fun `diagnostics - a warning not read recently has no current value, even if it was last raised`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuel, fuelLow),
            readings = mapOf(fuel.id to n(30.0, stale), fuelLow.id to b(true, stale)),
            origin = VehicleDataOrigin.PLATFORM,
            diagnostics = DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API),
        )
        render(state) { DiagnosticsSurface(it) }

        compose.onNodeWithText(str(R.string.analytics_warning_unknown)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_warning_active)).assertCountEquals(0)
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.STALE)).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "no Stale chip" } }
        capture("cockpit_diagnostics_warning_no_current_value")
    }

    // ------------------------------------------------------------------ Trips

    @Test
    fun `trips - latest trip, recent trips and the score breakdown`() {
        val score = DrivingScore(
            overall = 82.0,
            components = listOf(
                DrivingScoreComponent(ScoreComponentIds.SMOOTH_ACCELERATION, "Smooth acceleration", 0.3, 76.0, true, null, "f", "1 hard acceleration"),
                DrivingScoreComponent(ScoreComponentIds.BRAKING_BEHAVIOR, "Braking behavior", 0.3, 88.0, true, null, "f", "1 hard braking"),
            ),
            coverage = 0.6,
            unavailableReason = null,
        )
        fun trip(minutesAgo: Long, km: Double) = TripSummary(
            tripId = UUID.nameUUIDFromBytes("trip-$minutesAgo".toByteArray()), vehicleScope = "default_vehicle",
            startTime = now.minusSeconds(minutesAgo * 60), endTime = now.minusSeconds(minutesAgo * 60 - 600),
            distanceKm = km, durationSeconds = 600, avgSpeedKph = 38.0, maxSpeedKph = 61.0, idleSeconds = 45,
            hardAccelerationEvents = 1, hardBrakingEvents = 1, drivingScore = score,
        )
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed), readings = emptyMap(), origin = VehicleDataOrigin.PLATFORM,
            trips = listOf(trip(20, 6.4), trip(90, 12.1), trip(300, 3.2)), score = score,
        )
        render(state) { TripsSurface(it) }

        compose.onNodeWithTag(TRIPS_SURFACE_TEST_TAG).assertExists()
        compose.onNodeWithText(str(R.string.analytics_trip_latest)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_recent_trips)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_trips_none)).assertCountEquals(0)
        capture("cockpit_trips")
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(expected: Int) {
    val actual = fetchSemanticsNodes().size
    check(actual == expected) { "expected $expected nodes, found $actual" }
}

/** The port, faked: plain flows over fixed data. No repository, provider or car. */
private class FakeAnalyticsUiState(
    metrics: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    origin: VehicleDataOrigin?,
    diagnostics: DiagnosticsReading? = null,
    mode: UxMode = UxMode.PARKED,
    trips: List<TripSummary> = emptyList(),
    score: DrivingScore? = null,
) : AnalyticsUiState {
    override val isAnalyticsActive: Boolean = true
    override val availableMetrics: List<MetricDescriptor> = metrics
    override val latestReadings: StateFlow<Map<String, MetricValue>> = MutableStateFlow(readings)
    override val series: StateFlow<Map<String, MetricSeries>> = MutableStateFlow(emptyMap())
    override val aggregates: StateFlow<Map<String, MetricAggregates>> = MutableStateFlow(emptyMap())
    override val currentTrip: StateFlow<TripSummary?> = MutableStateFlow(null)
    override val recentTrips: StateFlow<List<TripSummary>> = MutableStateFlow(trips)
    override val latestScore: StateFlow<DrivingScore?> = MutableStateFlow(score)
    override val tripHistoryProblem: StateFlow<String?> = MutableStateFlow(null)
    private val _mode = MutableStateFlow(mode)
    override val drivingMode: StateFlow<UxMode> = _mode
    override val dataOrigin: VehicleDataOrigin? = origin
    override val diagnostics: StateFlow<DiagnosticsReading?> = MutableStateFlow(diagnostics)
    override fun updateDrivingMode(mode: UxMode) { _mode.value = mode }
}
