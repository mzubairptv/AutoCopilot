package com.aurocopilot.ui.analytics

import androidx.compose.ui.test.assertTextEquals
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.aurocopilot.domain.analytics.DashboardPreferences
import com.aurocopilot.domain.analytics.DashboardPreferencesLoadResult
import com.aurocopilot.domain.analytics.DashboardPreferencesStore
import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceLoadResult
import com.aurocopilot.domain.analytics.MaintenanceLog
import com.aurocopilot.domain.analytics.MaintenanceStore
import java.time.LocalDate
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

    private fun str(id: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().getString(id, *args)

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
    private val ignition = metric(MetricIds.IGNITION_STATE, MetricCategory.POWERTRAIN, MetricDataType.INT, "code")
    private val oil = metric(MetricIds.ENGINE_OIL_LEVEL, MetricCategory.POWERTRAIN, MetricDataType.INT, "code")
    private val range = metric(MetricIds.RANGE_REMAINING, MetricCategory.ENERGY, MetricDataType.FLOAT, "m")

    private fun n(v: Double, at: Instant = fresh) = MetricValue.Success(Value.NumberValue(v), at)
    private fun b(v: Boolean, at: Instant = fresh) = MetricValue.Success(Value.BooleanValue(v), at)

    private fun render(state: AnalyticsUiState, surface: @androidx.compose.runtime.Composable (AnalyticsUiState) -> Unit) {
        compose.setContent {
            // ADR-090: the shell's own scheme, so a render shows the colours a driver will see.
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                // Store writes run inline here so the assertions see them; production uses StoreDispatcher.
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    Box(Modifier.fillMaxSize().background(AuroColors.Background)) { surface(state) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    // ------------------------------------------------------------------ Home overview (ADR-090)

    @Test
    fun `home while parked - the lit car, its readings, a scoped warnings headline, the trip and activity`() {
        val trip = TripSummary(
            tripId = UUID.nameUUIDFromBytes("home-trip".toByteArray()),
            vehicleScope = "v",
            startTime = now.minusSeconds(3_600),
            endTime = now.minusSeconds(2_700),
            distanceKm = 12.4,
            durationSeconds = 900,
        )
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, fuel, range, coolant, fuelLow, oil),
            readings = mapOf(
                speed.id to n(13.9), fuel.id to n(41.0), range.id to n(412_000.0),
                coolant.id to n(88.0), fuelLow.id to b(false), oil.id to n(2.0),
            ),
            origin = VehicleDataOrigin.PLATFORM,
            trips = listOf(trip),
        )
        render(state) { OverviewSurface(it) }

        compose.onNodeWithTag(OVERVIEW_SURFACE_TEST_TAG).assertExists()
        compose.onNodeWithText("41 %").assertExists()
        compose.onNodeWithText("412 km").assertExists()
        // The cabin signal is not offered here: its part is named and says so, with no number.
        compose.onNodeWithTag(carPartTestTag(CarPart.CABIN)).assertTextEquals(str(R.string.analytics_scene_cabin), str(R.string.analytics_status_unsupported))
        compose.onNodeWithTag("overview-warning-headline-nothing_reported").assertExists()
        compose.onNodeWithText(str(R.string.analytics_home_warnings_nothing)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_trip_latest)).performScrollTo().assertExists()
        compose.onAllNodesWithText("_", substring = true).assertCountEquals(0)
        capture("home_overview_parked")
    }

    @Test
    fun `home - a vehicle-raised warning is named under the headline`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, fuelLow, oil),
            readings = mapOf(speed.id to n(0.0), fuelLow.id to b(true), oil.id to n(2.0)),
            origin = VehicleDataOrigin.PLATFORM,
        )
        render(state) { OverviewSurface(it) }
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_home_warnings_reported, str(R.string.analytics_warning_fuel_low))).assertExists()
        capture("home_overview_warning")
    }

    @Test
    fun `home - a car that offers no warning signal says so, never 'nothing reported'`() {
        val state = FakeAnalyticsUiState(metrics = listOf(speed), readings = mapOf(speed.id to n(0.0)), origin = VehicleDataOrigin.PLATFORM)
        render(state) { OverviewSurface(it) }
        compose.onNodeWithText(str(R.string.analytics_home_warnings_none_offered)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_home_warnings_nothing)).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_report_nothing)).assertCountEquals(0)
    }

    @Test
    fun `home - a stored code is named as the reason, in Diagnostics' words`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuelLow),
            readings = mapOf(fuelLow.id to b(false)),
            origin = VehicleDataOrigin.PLATFORM,
            diagnostics = DiagnosticsReading.Codes(listOf(TroubleCode("P0133")), VehicleDataOrigin.OBD_ADAPTER, now),
        )
        render(state) { OverviewSurface(it) }
        compose.onNodeWithText(str(R.string.analytics_report_attention)).assertExists()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_report_codes, 1)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_home_warnings_nothing)).assertCountEquals(0)
    }

    @Test
    fun `home - a warning not read recently is not 'nothing reported'`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuelLow),
            readings = mapOf(fuelLow.id to b(false, at = stale)),
            origin = VehicleDataOrigin.PLATFORM,
        )
        render(state) { OverviewSurface(it) }
        compose.onNodeWithTag("overview-warning-headline-some_unknown").assertExists()
    }

    @Test
    fun `home while driving - the glance and the warnings only, no trip, activity or links`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, fuel, coolant, rpm),
            readings = mapOf(speed.id to n(16.7), fuel.id to n(40.0), coolant.id to n(90.0), rpm.id to n(2_400.0)),
            origin = VehicleDataOrigin.PLATFORM,
            mode = UxMode.DRIVING,
        )
        render(state) { OverviewSurface(it) }
        compose.onAllNodesWithTag(TRIP_GLANCE_TEST_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(carPartTestTag(CarPart.RANGE)).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_home_activity)).assertCountEquals(0)
        compose.onAllNodesWithTag(overviewLinkTestTag(OverviewLink.LIVE)).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_metric_engine_rpm)).assertCountEquals(0)
        capture("home_overview_driving")
    }

    @Test
    fun `home - Open leads to the surface it names`() {
        var opened: OverviewLink? = null
        val state = FakeAnalyticsUiState(metrics = listOf(speed, fuel), readings = mapOf(speed.id to n(1.0), fuel.id to n(50.0)), origin = VehicleDataOrigin.PLATFORM)
        render(state) { OverviewSurface(it, onOpen = { link -> opened = link }) }
        compose.onNodeWithTag(overviewLinkTestTag(OverviewLink.LIVE)).performScrollTo().performClick()
        kotlin.test.assertEquals(OverviewLink.LIVE, opened)
    }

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
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.LIVE), useUnmergedTree = true).fetchSemanticsNodes().let { check(it.size == 6) { "every signal states its status: ${it.size}" } }
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.SIMULATED), useUnmergedTree = true).assertCountEquals(0)
        // Known signals this vehicle does not publish are listed, never drawn as a zero.
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.UNSUPPORTED)).fetchSemanticsNodes().let { check(it.size == 1) { "expected one unsupported line" } }
        // The fuel/range/oil signals this car does not publish are named in that line, by name.
        compose.onNodeWithText(str(R.string.analytics_metric_range), substring = true).assertExists()
        compose.onNodeWithText(str(R.string.analytics_metric_engine_oil_level), substring = true).assertExists()
        // Human-readable names, never ids.
        compose.onNodeWithText(str(R.string.analytics_warning_fuel_low)).assertExists()
        compose.onAllNodesWithText("FUEL_LEVEL_LOW", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("_", substring = true).assertCountEquals(0)
        capture("cockpit_live_parked")
    }

    /** ADR-167 (UI audit F16): one signal, one place. Coolant used to stand in Pinned, Gauges, All signals and Live charts. */
    @Test
    fun `no signal stands twice on Live, pinned or not`() {
        val metrics = listOf(speed, rpm, coolant, fuel, fuelLow, cabin, ignition, oil, range)
        val pins = PinnedSignalsController(MemoryPins(DashboardPreferences(listOf(coolant.id, cabin.id))))
        val readings = metrics.associate { it.id to if (it.id == fuelLow.id) b(false) else n(2.0) }
        render(FakeAnalyticsUiState(metrics, readings, VehicleDataOrigin.PLATFORM)) { LiveSurface(it, pins = pins) }
        metrics.forEach { d -> compose.onAllNodesWithTag(metricTileTestTag(d.id)).fetchSemanticsNodes().let { check(it.size == 1) { "${d.id} stands ${it.size} times" } } }
        compose.onNodeWithText(str(R.string.analytics_other_signals)).assertExists()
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

    @Test
    fun `live states ignition by its own name, the range in km and the oil level as a word`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, ignition, oil, range),
            readings = mapOf(speed.id to n(0.0), ignition.id to n(4.0), oil.id to n(2.0), range.id to n(412_000.0)),
            origin = VehicleDataOrigin.PLATFORM,
        )
        render(state) { LiveSurface(it) }
        // Before this rung ignition ON (code 4) went through the gear table and read as "R".
        compose.onAllNodesWithText(str(R.string.analytics_ignition_on)).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "ignition is not stated as On" } }
        compose.onAllNodesWithText("R").assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.analytics_oil_normal)).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "oil level not stated as a word" } }
        compose.onAllNodesWithText("412", substring = true).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "range not shown in km" } }
        compose.onAllNodesWithText("412000", substring = true).assertCountEquals(0)
        compose.onNodeWithText(str(R.string.analytics_metric_ignition)).assertExists()
        compose.onAllNodesWithText("_", substring = true).assertCountEquals(0)
        capture("cockpit_live_ignition_oil_range")
    }

    // ------------------------------------------------------------------ Diagnostics

    @Test
    fun `diagnostics - the vehicle's own low oil level is a warning, an oil sensor error is no reading`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuelLow, oil),
            readings = mapOf(fuelLow.id to b(false), oil.id to n(1.0)),
            origin = VehicleDataOrigin.SIMULATED,
        )
        render(state) { DiagnosticsSurface(it) }
        compose.onNodeWithTag("warning-${MetricIds.ENGINE_OIL_LEVEL}").assertExists()
        compose.onNodeWithText(str(R.string.analytics_warning_oil_low)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_warning_active)).assertCountEquals(1)
        capture("cockpit_diagnostics_oil_low")
    }

    @Test
    fun `diagnostics - EV readings carry the build's data status and human units, never a blanket Live`() {
        // ADR-094: the EV card used to chip every reading "Live" (even on a simulated build) and
        // would have shown a charge rate as raw milliwatts.
        val level = metric(MetricIds.EV_BATTERY_LEVEL, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
        val rate = metric(MetricIds.EV_INSTANTANEOUS_CHARGE_RATE, MetricCategory.ENERGY, MetricDataType.FLOAT, "mW")
        val capacity = metric(MetricIds.EV_BATTERY_CAPACITY, MetricCategory.ENERGY, MetricDataType.FLOAT, "Wh")
        val state = FakeAnalyticsUiState(
            metrics = listOf(level, rate, capacity),
            readings = emptyMap(),
            origin = VehicleDataOrigin.SIMULATED,
            diagnostics = DiagnosticsReading.EvTelemetry(
                batteryLevel = n(40.0),
                chargePortConnected = null,
                batteryCapacity = n(75_000.0),
                instantaneousChargeRate = n(7_400_000.0),
                timestamp = now,
            ),
        )
        render(state) { DiagnosticsSurface(it) }
        compose.onNodeWithText(str(R.string.analytics_ev_telemetry)).assertExists()
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.LIVE)).assertCountEquals(0)
        compose.onAllNodesWithTag(dataStatusTestTag(DataStatus.SIMULATED)).fetchSemanticsNodes().let { check(it.size >= 3) { "every EV reading is stated as simulated: ${it.size}" } }
        compose.onAllNodesWithText("7.4 kW", substring = true).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "charge rate not in kW" } }
        compose.onAllNodesWithText("75 kWh", substring = true).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "capacity not in kWh" } }
        compose.onAllNodesWithText("7400000", substring = true).assertCountEquals(0)
        capture("cockpit_diagnostics_ev_simulated")
    }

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
    fun `diagnostics - ACR-D2 pending codes are their own list and the VIN is shown masked`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuel),
            readings = mapOf(fuel.id to n(55.0)),
            origin = VehicleDataOrigin.OBD_ADAPTER,
            diagnostics = DiagnosticsReading.Codes(
                listOf(TroubleCode("P0133")), VehicleDataOrigin.OBD_ADAPTER, now,
                pendingCodes = listOf(TroubleCode("P0301")),
                vin = "1HGCM82633A004352",
            ),
        )
        render(state) { DiagnosticsSurface(it) }
        compose.onNodeWithText(str(R.string.analytics_dtc_pending_title)).assertExists()
        compose.onNodeWithTag("dtc-pending-P0301").assertExists()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_vin, "1HG**********4352")).assertExists()
        compose.onAllNodesWithText("1HGCM82633A004352", substring = true).assertCountEquals(0) // never the full VIN
        capture("cockpit_diagnostics_pending_vin")
    }

    @Test
    fun `diagnostics - pending codes that could not be read are never shown as none pending`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuel),
            readings = mapOf(fuel.id to n(55.0)),
            origin = VehicleDataOrigin.OBD_ADAPTER,
            diagnostics = DiagnosticsReading.Codes(emptyList(), VehicleDataOrigin.OBD_ADAPTER, now, pendingCodes = null),
        )
        render(state) { DiagnosticsSurface(it) }
        compose.onNodeWithText(str(R.string.analytics_dtc_pending_unread)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_dtc_pending_none)).assertCountEquals(0)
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
        compose.onNodeWithText(str(R.string.analytics_report_codes_unavailable)).assertExists()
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
        // ADR-167: the report names the signals behind its figures, and there is no second card with a count of its own.
        compose.onNodeWithText(str(R.string.analytics_report_stale_names, str(R.string.analytics_metric_fuel_level))).assertExists()
        compose.onNodeWithText(str(R.string.analytics_report_missing_names, str(R.string.analytics_warning_fuel_low))).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_health)).assertCountEquals(0)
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
        // Trip computer: three completed trips, all with a distance (6.4 + 12.1 + 3.2 = 21.7 km).
        compose.onNodeWithTag(TRIP_TOTALS_TEST_TAG).assertExists()
        // ADR-142: the trip computer is four tiles now; the distance tile states the trips it covers.
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_kpi_distance_sub, 3, 3)).assertExists()
        compose.onNodeWithText("21.7").assertExists()
        capture("cockpit_trips")
        compose.onNodeWithTag(TRIP_TOTALS_TEST_TAG).performScrollTo()
        capture("cockpit_trips_computer")
    }
    @Test
    fun `a pins load problem is stated on Live itself, not only inside a detail`() {
        val broken = object : DashboardPreferencesStore {
            override fun load() = DashboardPreferencesLoadResult(DashboardPreferences(), "pinned-signals file has no pinned list")
            override fun save(preferences: DashboardPreferences) = Unit
        }
        render(FakeAnalyticsUiState(listOf(speed), mapOf(speed.id to n(10.0)), VehicleDataOrigin.PLATFORM)) {
            LiveSurface(it, pins = PinnedSignalsController(broken))
        }
        compose.onNodeWithTag("pin-load-problem").assertExists()
    }

    @Test
    fun `the trend chart tells a real zero apart from no value, in words`() {
        val trips = listOf(recordedTrip(1, 0.0, 80.0), recordedTrip(5, null, 70.0), recordedTrip(26, 5.5, 60.0))
        render(FakeAnalyticsUiState(listOf(speed), emptyMap(), VehicleDataOrigin.PLATFORM, trips = trips)) { TripsSurface(it) }
        compose.onNodeWithTag("trend-distance").performScrollTo().performClick()
        compose.waitForIdle()
        val app = RuntimeEnvironment.getApplication()
        val expected = app.getString(
            R.string.analytics_trend_a11y,
            app.getString(R.string.analytics_trend_distance),
            listOf("5.5 km", app.getString(R.string.analytics_trend_no_value), "0 km").joinToString(app.getString(R.string.analytics_list_separator)),
        )
        compose.onNode(androidx.compose.ui.test.hasContentDescription(expected)).assertExists()
    }

    @Test
    fun `Trips gates itself while driving or unknown - no history, detail or chart is composed`() {
        val trips = listOf(recordedTrip(1, 7.2, 84.0), recordedTrip(5, 3.9, 71.0))
        for (mode in listOf(UxMode.DRIVING, UxMode.UNKNOWN)) {
            // One render per test rule: switch the mode on the same state instead of re-rendering.
            if (mode == UxMode.DRIVING) {
                val state = FakeAnalyticsUiState(listOf(speed), emptyMap(), VehicleDataOrigin.PLATFORM, trips = trips, mode = UxMode.DRIVING)
                render(state) { TripsSurface(it) }
                checkTripsLocked(trips)
                state.updateDrivingMode(UxMode.UNKNOWN)
                compose.waitForIdle()
                checkTripsLocked(trips)
            }
        }
    }

    private fun checkTripsLocked(trips: List<TripSummary>) {
        compose.onNodeWithText(str(R.string.analytics_trips_parked_only)).assertExists()
        compose.onAllNodesWithTag("trip-row-${trips[1].tripId}").assertCountEquals(0)
        compose.onAllNodesWithTag(TRIP_TREND_TEST_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(TRIP_TOTALS_TEST_TAG).assertCountEquals(0)
        // ADR-142 (guardian): the new charts are parked-only too.
        compose.onAllNodesWithTag(DAILY_DISTANCE_TEST_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(TIME_SPLIT_TEST_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(HABITS_TEST_TAG).assertCountEquals(0)
    }

    @Test
    fun `a trip-history problem is shown in the reader's language, never as the English detail`() {
        val state = object : AnalyticsUiState by FakeAnalyticsUiState(listOf(speed), mapOf(speed.id to n(1.0)), VehicleDataOrigin.PLATFORM) {
            override val tripHistoryProblem: StateFlow<String?> = MutableStateFlow("completed trips could not be saved (IOException)")
            override val tripHistoryProblemKind: StateFlow<com.aurocopilot.domain.analytics.TripHistoryProblem?> =
                MutableStateFlow(com.aurocopilot.domain.analytics.TripHistoryProblem.SAVE_FAILED)
        }
        render(state) { DiagnosticsSurface(it) }
        val app = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(app.getString(R.string.analytics_health_trip_history_problem, app.getString(R.string.analytics_trips_file_save_failed))).assertExists()
        compose.onAllNodesWithText("IOException", substring = true).assertCountEquals(0)
    }

    // ------------------------------------------------------------------ favourites and trip trends

    private class MemoryPins(var saved: DashboardPreferences) : DashboardPreferencesStore {
        override fun load() = DashboardPreferencesLoadResult(saved, null)
        override fun save(preferences: DashboardPreferences) { saved = preferences }
    }

    @Test
    fun `pinned signals come first, an absent pin is counted, and the detail view pins and unpins`() {
        val store = MemoryPins(DashboardPreferences(listOf(coolant.id, MetricIds.ODOMETER)))
        val pins = PinnedSignalsController(store)
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, coolant, fuel, cabin),
            readings = mapOf(speed.id to n(13.9), coolant.id to n(88.0), fuel.id to n(41.0), cabin.id to n(21.5)),
            origin = VehicleDataOrigin.PLATFORM,
        )
        render(state) { LiveSurface(it, pins = pins) }

        compose.onNodeWithTag(PINNED_SECTION_TEST_TAG).assertExists()
        // ODOMETER is pinned but this car does not offer it: counted, not drawn.
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_pinned_absent, 1)).assertExists()
        capture("cockpit_live_pinned")

        // Open cabin temperature from the all-signals grid and pin it from its detail.
        compose.onAllNodesWithTag(metricTileTestTag(cabin.id)).fetchSemanticsNodes().let { check(it.size == 1) { "cabin is not pinned yet" } }
        compose.onNodeWithTag(metricTileTestTag(cabin.id)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.analytics_pin)).performClick()
        compose.waitForIdle()
        check(store.saved.pinnedMetricIds == listOf(coolant.id, MetricIds.ODOMETER, cabin.id)) { store.saved.pinnedMetricIds.toString() }
        compose.onNodeWithText(str(R.string.analytics_unpin)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_unpin)).performClick()
        compose.waitForIdle()
        check(store.saved.pinnedMetricIds == listOf(coolant.id, MetricIds.ODOMETER))
    }

    @Test
    fun `pins never change the driving glance`() {
        val pins = PinnedSignalsController(MemoryPins(DashboardPreferences(listOf(cabin.id))))
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, fuel, coolant, cabin),
            readings = mapOf(speed.id to n(16.7), fuel.id to n(40.0), coolant.id to n(90.0), cabin.id to n(21.0)),
            origin = VehicleDataOrigin.PLATFORM, mode = UxMode.DRIVING,
        )
        render(state) { LiveSurface(it, pins = pins) }
        compose.onAllNodesWithTag(PINNED_SECTION_TEST_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(metricTileTestTag(cabin.id)).assertCountEquals(0)
    }

    private fun recordedTrip(hoursAgo: Long, km: Double?, score: Double?) = TripSummary(
        tripId = UUID.nameUUIDFromBytes("rt-$hoursAgo".toByteArray()), vehicleScope = "default_vehicle",
        startTime = now.minusSeconds(hoursAgo * 3600), endTime = now.minusSeconds(hoursAgo * 3600 - 900),
        distanceKm = km, durationSeconds = 900, avgSpeedKph = 31.0, maxSpeedKph = 58.0, idleSeconds = 60,
        hardAccelerationEvents = 0, hardBrakingEvents = 1,
        drivingScore = score?.let { DrivingScore(overall = it, components = emptyList(), coverage = 1.0, unavailableReason = null) },
    )

    @Test
    fun `a recent trip opens its detail and back returns to the list`() {
        val trips = listOf(recordedTrip(1, 7.2, 84.0), recordedTrip(5, 3.9, 71.0), recordedTrip(26, 15.4, null))
        render(FakeAnalyticsUiState(listOf(speed), emptyMap(), VehicleDataOrigin.PLATFORM, trips = trips)) { TripsSurface(it) }

        compose.onNodeWithTag("trip-row-${trips[1].tripId}").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(TRIP_DETAIL_TEST_TAG).assertExists()
        compose.onNodeWithText(str(R.string.analytics_trip_detail_back)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_recent_trips)).assertCountEquals(0)
        // An older trip is never titled "Latest trip".
        compose.onAllNodesWithText(str(R.string.analytics_trip_latest)).assertCountEquals(0)
        compose.onNodeWithText(str(R.string.analytics_trip_detail_title)).assertExists()
        capture("cockpit_trip_detail")

        compose.onNodeWithText(str(R.string.analytics_trip_detail_back)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(TRIP_DETAIL_TEST_TAG).assertCountEquals(0)
        compose.onNodeWithText(str(R.string.analytics_recent_trips)).assertExists()
    }

    @Test
    fun `the trend chart states its coverage, switches metric, and offers no efficiency chart without fuel data`() {
        val trips = listOf(recordedTrip(1, 7.2, 84.0), recordedTrip(5, 3.9, null), recordedTrip(26, 15.4, 62.0), recordedTrip(50, 2.1, 90.0))
        render(FakeAnalyticsUiState(listOf(speed), emptyMap(), VehicleDataOrigin.PLATFORM, trips = trips)) { TripsSurface(it) }

        compose.onNodeWithTag(TRIP_TREND_TEST_TAG).performScrollTo()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_trend_coverage, 3, 4)).assertExists()
        compose.onAllNodesWithTag("trend-fuel_efficiency").assertCountEquals(0)
        compose.onAllNodesWithTag("trend-energy_efficiency").assertCountEquals(0)
        capture("cockpit_trip_trends_score")

        compose.onNodeWithTag("trend-distance").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_trend_coverage, 4, 4)).assertExists()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_trend_range, "2.1 km", "15.4 km", "7.2 km")).assertExists()
    }

    // ------------------------------------------------------------------ dashboard features

    @Test
    fun `a tile opens the sensor detail with its value, status, source and 5-minute window, and back returns`() {
        val agg = MetricAggregates(coolant.id, now.minusSeconds(300), now, count = 42, min = 84.0, max = 91.5, avg = 88.2)
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, coolant, fuel),
            readings = mapOf(speed.id to n(13.9), coolant.id to n(88.0), fuel.id to n(41.0)),
            origin = VehicleDataOrigin.PLATFORM,
            aggregates = mapOf(coolant.id to agg),
            series = mapOf(coolant.id to MetricSeries(coolant.id, "°C", (0 until 30).map { MetricPoint(now.minusSeconds(30L - it).toEpochMilli(), 84.0 + it * (4.0 / 29)) })),
        )
        render(state) { LiveSurface(it) }
        compose.onNodeWithTag(metricTileTestTag(coolant.id)).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(SENSOR_DETAIL_TEST_TAG).assertExists()
        compose.onNodeWithText(str(R.string.analytics_detail_source_platform)).assertExists()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_detail_window, "84 °C", "88.2 °C", "91.5 °C", 42)).assertExists()
        compose.onAllNodesWithText(str(R.string.analytics_gauges)).assertCountEquals(0)
        capture("cockpit_live_sensor_detail")

        compose.onNodeWithText(str(R.string.analytics_detail_back)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(SENSOR_DETAIL_TEST_TAG).assertCountEquals(0)
        compose.onNodeWithText(str(R.string.analytics_gauges)).assertExists()
    }

    @Test
    fun `a sensor with no history says so instead of drawing an empty window`() {
        val state = FakeAnalyticsUiState(metrics = listOf(cabin), readings = mapOf(cabin.id to n(21.0)), origin = VehicleDataOrigin.SIMULATED)
        render(state) { LiveSurface(it) }
        compose.onNodeWithTag(metricTileTestTag(cabin.id)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.analytics_detail_window_none)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_detail_source_simulated)).assertExists()
    }

    @Test
    fun `diagnostics opens with the health report - attention for a vehicle-raised warning, codes stated as unavailable`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, fuel, fuelLow),
            readings = mapOf(speed.id to n(0.0), fuel.id to n(9.0), fuelLow.id to b(true)),
            origin = VehicleDataOrigin.PLATFORM,
            diagnostics = DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API),
        )
        render(state) { DiagnosticsSurface(it) }
        compose.onNodeWithTag(HEALTH_REPORT_TEST_TAG).assertExists()
        compose.onNodeWithTag("health-headline-attention").assertExists()
        compose.onNodeWithText(str(R.string.analytics_report_codes_unavailable)).assertExists()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_report_warnings, 1, 1)).assertExists()
        capture("cockpit_diagnostics_health_report")
    }

    @Test
    fun `a platform car with fresh data and no warning signal reads 'nothing reported', never an all-clear`() {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed), readings = mapOf(speed.id to n(0.0)), origin = VehicleDataOrigin.PLATFORM,
            diagnostics = DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API),
        )
        render(state) { DiagnosticsSurface(it) }
        compose.onNodeWithTag("health-headline-nothing_reported").assertExists()
        compose.onNodeWithText(str(R.string.analytics_report_warnings_none_offered)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_report_scope)).assertExists()
    }

    @Test
    fun `the service form is never composed unless parked - and an unbound mode counts as not parked`() {
        val controller = MaintenanceController(MemoryStore(MaintenanceLog()))
        val state = FakeAnalyticsUiState(metrics = emptyList(), readings = emptyMap(), origin = VehicleDataOrigin.PLATFORM, mode = UxMode.PARKED)
        render(state) { MaintenanceSurface(controller, it) }
        compose.onNodeWithTag(MAINTENANCE_FORM_TEST_TAG).assertExists() // parked: offered
        for (mode in listOf(UxMode.DRIVING, UxMode.UNKNOWN)) {
            state.updateDrivingMode(mode)
            compose.waitForIdle()
            compose.onAllNodesWithTag(MAINTENANCE_FORM_TEST_TAG).assertCountEquals(0)
            compose.onNodeWithText(str(R.string.analytics_service_form_locked)).assertExists()
        }
    }

    @Test
    fun `with no analytics state bound the surface locks the form (fails closed)`() {
        render(FakeAnalyticsUiState(emptyList(), emptyMap(), null)) { MaintenanceSurface(MaintenanceController(MemoryStore(MaintenanceLog())), null) }
        compose.onAllNodesWithTag(MAINTENANCE_FORM_TEST_TAG).assertCountEquals(0)
    }

    private class MemoryStore(var saved: MaintenanceLog) : MaintenanceStore {
        override fun load() = MaintenanceLoadResult(saved, null)
        override fun save(log: MaintenanceLog) { saved = log }
    }

    @Test
    fun `the service schedule states each item's due state and adds an item through the form`() {
        val today = LocalDate.of(2026, 10, 11)
        val store = MemoryStore(
            MaintenanceLog(
                items = listOf(
                    MaintenanceItem(UUID.nameUUIDFromBytes("oil".toByteArray()), "Oil change", 10_000.0, 12, 52_000.0, today.minusMonths(4)),
                    MaintenanceItem(UUID.nameUUIDFromBytes("cabin".toByteArray()), "Cabin air filter", null, 12, null, today.minusMonths(11).minusDays(20)),
                    MaintenanceItem(UUID.nameUUIDFromBytes("tyres".toByteArray()), "Tyre rotation", 8_000.0, null, null, today.minusMonths(2)),
                ),
            ),
        )
        val controller = MaintenanceController(store, today = { today }, idGenerator = { UUID.nameUUIDFromBytes("new".toByteArray()) })
        val odometer = metric(MetricIds.ODOMETER, MetricCategory.CHASSIS, MetricDataType.FLOAT, "km")
        val state = FakeAnalyticsUiState(metrics = listOf(odometer), readings = mapOf(odometer.id to n(62_400.0)), origin = VehicleDataOrigin.SIMULATED)
        render(state) { MaintenanceSurface(controller, it, today = { today }) }

        compose.onNodeWithTag(MAINTENANCE_SURFACE_TEST_TAG).assertExists()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.analytics_service_odometer, "62,400")).assertExists()
        compose.onNodeWithTag("service-due-overdue").assertExists()   // oil: 10,400 km since the last service
        compose.onNodeWithTag("service-due-due_soon").assertExists()  // cabin filter: 10 days left of 12 months
        compose.onNodeWithTag("service-due-unknown").assertExists()   // tyres: no odometer recorded at the last service
        compose.onNodeWithText(str(R.string.analytics_service_own_intervals)).assertExists()
        capture("cockpit_service_schedule")

        // ADR-167 (UI audit F15): removing asks first, "Keep it" keeps it, and the log of done services is not touched.
        val oil = UUID.nameUUIDFromBytes("oil".toByteArray())
        compose.onAllNodesWithText(str(R.string.analytics_service_delete)).assertCountEquals(0)
        compose.onNodeWithTag("service-more-$oil").performScrollTo().performClick()
        compose.onNodeWithTag("service-remove").performClick()
        compose.onNodeWithText(str(R.string.analytics_service_remove_title, "Oil change")).assertExists()
        compose.onNodeWithTag("service-remove-keep").performClick()
        compose.waitForIdle()
        check(store.saved.items.size == 3) { "Keep it removed the item" }

        // An empty name is refused with its stated reason; nothing is saved.
        compose.onNodeWithTag("service-add").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.analytics_service_error_name)).assertExists()
        check(store.saved.items.size == 3)

        compose.onNodeWithTag("service-field-name").performScrollTo().performTextInput("Brake fluid")
        compose.onNodeWithTag("service-field-months").performTextInput("24")
        compose.onNodeWithTag("service-add").performScrollTo().performClick()
        compose.waitForIdle()
        check(store.saved.items.map { it.name } == listOf("Oil change", "Cabin air filter", "Tyre rotation", "Brake fluid")) { store.saved.items.map { it.name }.toString() }
        compose.onAllNodesWithTag("service-form-error").assertCountEquals(0)
        compose.onNodeWithText("Brake fluid").assertExists()

        // Confirmed: only the item goes, the services already logged stay as they were.
        val logged = store.saved.copy(items = emptyList())
        compose.onNodeWithTag("service-more-$oil").performScrollTo().performClick()
        compose.onNodeWithTag("service-remove").performClick()
        compose.onNodeWithTag("service-remove-confirm").performClick()
        compose.waitForIdle()
        check(store.saved.items.map { it.name } == listOf("Cabin air filter", "Tyre rotation", "Brake fluid")) { store.saved.items.map { it.name }.toString() }
        check(store.saved.copy(items = emptyList()) == logged) { "the service history changed" }
    }
}

/** The owner's order for units in Urdu: "22 °C", on dials and graphs too. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [35])
class UnitOrderHostTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `an amount keeps its order on a right-to-left page`() {
        val seen = mutableListOf<String>()
        compose.setContent {
            listOf(androidx.compose.ui.unit.LayoutDirection.Ltr, androidx.compose.ui.unit.LayoutDirection.Rtl).forEach { direction ->
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides direction) {
                    seen += amountText("44.6", "°C"); seen += leftToRightHere("°C"); seen += amountText("3", null)
                }
            }
        }
        compose.waitForIdle()
        check(seen.take(6) == listOf("44.6 °C", "°C", "3", "\u206644.6 °C\u2069", "\u2066°C\u2069", "3")) { seen.toString() }
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(expected: Int) {
    val actual = fetchSemanticsNodes().size
    check(actual == expected) { "expected $expected nodes, found $actual" }
}

/** The port, faked: plain flows over fixed data. No repository, provider or car. */
internal class FakeAnalyticsUiState(
    metrics: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    origin: VehicleDataOrigin?,
    diagnostics: DiagnosticsReading? = null,
    mode: UxMode = UxMode.PARKED,
    trips: List<TripSummary> = emptyList(),
    score: DrivingScore? = null,
    aggregates: Map<String, MetricAggregates> = emptyMap(),
    series: Map<String, MetricSeries> = emptyMap(),
) : AnalyticsUiState {
    override val isAnalyticsActive: Boolean = true
    override val availableMetrics: List<MetricDescriptor> = metrics
    override val latestReadings: StateFlow<Map<String, MetricValue>> = MutableStateFlow(readings)
    override val series: StateFlow<Map<String, MetricSeries>> = MutableStateFlow(series)
    override val aggregates: StateFlow<Map<String, MetricAggregates>> = MutableStateFlow(aggregates)
    override val currentTrip: StateFlow<TripSummary?> = MutableStateFlow(null)
    override val recentTrips: StateFlow<List<TripSummary>> = MutableStateFlow(trips)
    override val latestScore: StateFlow<DrivingScore?> = MutableStateFlow(score)
    override val tripHistoryProblem: StateFlow<String?> = MutableStateFlow(null)
    private val _mode = MutableStateFlow(mode)
    override val drivingMode: StateFlow<UxMode> = _mode
    override val dataOrigin: VehicleDataOrigin? = origin
    override val diagnostics: StateFlow<DiagnosticsReading?> = MutableStateFlow(diagnostics)
    // EV telemetry rung 3 (ADR-085): the four EV flows default to the honest absence unless a
    // test feeds diagnostics readings; the createDiagnostics-based cases drive them below.
    private val _evBatteryLevel = MutableStateFlow<MetricValue?>(null)
    private val _evChargePortConnected = MutableStateFlow<MetricValue?>(null)
    private val _evBatteryCapacity = MutableStateFlow<MetricValue?>(null)
    private val _evChargeRate = MutableStateFlow<MetricValue?>(null)
    override val evBatteryLevel: StateFlow<MetricValue?> = _evBatteryLevel
    override val evChargePortConnected: StateFlow<MetricValue?> = _evChargePortConnected
    override val evBatteryCapacity: StateFlow<MetricValue?> = _evBatteryCapacity
    override val evInstantaneousChargeRate: StateFlow<MetricValue?> = _evChargeRate

    init {
        (diagnostics as? DiagnosticsReading.EvTelemetry)?.let { ev ->
            _evBatteryLevel.value = ev.batteryLevel
            _evChargePortConnected.value = ev.chargePortConnected
            _evBatteryCapacity.value = ev.batteryCapacity
            _evChargeRate.value = ev.instantaneousChargeRate
        }
    }
    override fun updateDrivingMode(mode: UxMode) { _mode.value = mode }
    override fun refreshTrips() = Unit
    override fun refreshDiagnostics() = Unit

}
