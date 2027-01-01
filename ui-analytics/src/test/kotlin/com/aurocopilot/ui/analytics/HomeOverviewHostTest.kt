package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ADR-165, host-side and with no emulator: the car, its readings, the health headline and the trip fill the window
 * while parked, with the week below; while driving only the glance readings and the warnings are left. Same caveats as CockpitSurfacesHostTest: an approximate theme, not an AAOS display.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w888dp-h377dp-land-mdpi")
class HomeOverviewHostTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val now: Instant = Instant.now()
    private val today: LocalDate = now.atZone(ZoneOffset.UTC).toLocalDate()

    private fun metric(id: String, category: MetricCategory, type: MetricDataType, unit: String?) = MetricDescriptor(
        id = id, label = id, category = category, dataType = type, unit = unit, propertyId = id,
        source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "m/s")
    private val fuel = metric(MetricIds.FUEL_LEVEL, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
    private val coolant = metric(MetricIds.COOLANT_TEMP, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "°C")
    private val range = metric(MetricIds.RANGE_REMAINING, MetricCategory.ENERGY, MetricDataType.FLOAT, "m")
    /** An enum-coded metric: a code, not a quantity — it has history but no slope worth drawing. */
    private val ignition = metric(MetricIds.IGNITION_STATE, MetricCategory.POWERTRAIN, MetricDataType.INT, "code")

    private fun n(v: Double) = MetricValue.Success(Value.NumberValue(v), now.minusSeconds(2))

    /** A coolant warm-up over the last 90 s and a slowly falling fuel level — real shapes, not noise. */
    private val history = mapOf(
        coolant.id to MetricSeries(coolant.id, "°C", (0 until 30).map { MetricPoint(now.minusSeconds(90L - it * 3L).toEpochMilli(), 70.0 + it * 0.6) }),
        fuel.id to MetricSeries(fuel.id, "%", (0 until 30).map { MetricPoint(now.minusSeconds(90L - it * 3L).toEpochMilli(), 41.6 - it * 0.02) }),
        ignition.id to MetricSeries(ignition.id, "code", (0 until 30).map { MetricPoint(now.minusSeconds(90L - it * 3L).toEpochMilli(), (it % 3).toDouble()) }),
    )

    private fun trip(daysAgo: Long, km: Double, score: Double?) = TripSummary(
        tripId = UUID.nameUUIDFromBytes("home-$daysAgo".toByteArray()), vehicleScope = "v",
        startTime = now.minusSeconds(daysAgo * 86_400 + 3_600), endTime = now.minusSeconds(daysAgo * 86_400 + 2_400),
        distanceKm = km, durationSeconds = 1_200, avgSpeedKph = 36.0, maxSpeedKph = 70.0, idleSeconds = 150,
        hardAccelerationEvents = 0, hardBrakingEvents = 1,
        drivingScore = score?.let { DrivingScore(overall = it, components = emptyList(), coverage = 1.0, unavailableReason = null) },
    )

    private fun render(mode: UxMode): FakeAnalyticsUiState {
        val state = FakeAnalyticsUiState(
            metrics = listOf(speed, fuel, range, coolant, ignition),
            readings = mapOf(speed.id to n(13.9), fuel.id to n(41.0), range.id to n(412_000.0), coolant.id to n(88.0), ignition.id to n(2.0)),
            origin = VehicleDataOrigin.PLATFORM,
            mode = mode,
            trips = listOf(trip(0, 12.4, 84.0), trip(2, 31.0, 66.0), trip(5, 7.5, null)),
            series = history,
        )
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background)) {
                    OverviewSurface(state, zone = ZoneOffset.UTC, today = { today })
                }
            }
        }
        compose.waitForIdle()
        return state
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    @Test
    fun `parked - the car, the headline and the trip without scrolling, the week below`() {
        render(UxMode.PARKED)
        listOf(OverviewLink.LIVE, OverviewLink.DIAGNOSTICS, OverviewLink.TRIPS).forEach { link ->
            val node = compose.onNodeWithTag(overviewLinkTestTag(link)).fetchSemanticsNode()
            kotlin.test.assertTrue(node.boundsInRoot.height >= node.size.height - 0.5f, "$link is not whole on the first screen")
        }
        // No speed here: Home opens only in a parked car, where it was always 0.
        compose.onAllNodesWithText(app.getString(R.string.analytics_metric_vehicle_speed)).assertCountEquals(0)
        capture("home_parked_top")

        compose.onNodeWithText(app.getString(R.string.analytics_trip_latest)).assertExists()
        compose.onNodeWithText(app.getString(R.string.analytics_distance_km, "12.4")).assertExists()
        compose.onNode(hasContentDescription(app.getString(R.string.analytics_trip_score_line, "84", app.getString(R.string.analytics_band_good)))).assertExists()
        compose.onNodeWithTag(DAILY_DISTANCE_TEST_TAG).performScrollTo()
        capture("home_parked_trip_week")
    }

    @Test
    fun `driving or unknown - the glance readings only, no trip, no week, no links`() {
        val state = render(UxMode.DRIVING)
        checkLocked()
        capture("home_driving")
        // An unmeasured mode locks exactly as driving does.
        state.updateDrivingMode(UxMode.UNKNOWN)
        compose.waitForIdle()
        checkLocked()
    }

    @Test
    fun `a stale reading is dimmed and dated, and a vehicle warning marks its part`() {
        val stale = now.minus(STALE_AFTER).minusSeconds(300)
        val fuelLow = metric(MetricIds.FUEL_LEVEL_LOW, MetricCategory.ENERGY, MetricDataType.BOOLEAN, null)
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuel, fuelLow, range, coolant, ignition),
            readings = mapOf(
                fuel.id to n(6.0), fuelLow.id to MetricValue.Success(Value.BooleanValue(true), now.minusSeconds(2)),
                range.id to n(38_000.0), coolant.id to MetricValue.Success(Value.NumberValue(88.0), stale), ignition.id to n(4.0),
            ),
            origin = VehicleDataOrigin.PLATFORM,
        )
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background)) { OverviewSurface(state, zone = ZoneOffset.UTC, today = { today }) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(dataStatusTestTag(DataStatus.STALE), useUnmergedTree = true).assertExists()
        val fuelLowName = app.getString(R.string.analytics_warning_fuel_low)
        compose.onNodeWithText(app.getString(R.string.analytics_home_warnings_reported, fuelLowName)).assertExists()
        // The warning is written on the part, not only coloured; the stale one is not "Live".
        compose.onNodeWithTag(carPartTestTag(CarPart.ENERGY)).assert(androidx.compose.ui.test.hasText(fuelLowName, substring = true))
        compose.onNodeWithTag(carPartTestTag(CarPart.ENGINE)).assert(androidx.compose.ui.test.hasText(app.getString(R.string.analytics_status_live), substring = true).not())
        capture("home_stale_and_warning")
    }

    @Test
    fun `a restrictive mode states the vehicle's warnings only, not codes or services`() {
        val fuelLow = metric(MetricIds.FUEL_LEVEL_LOW, MetricCategory.ENERGY, MetricDataType.BOOLEAN, null)
        val state = FakeAnalyticsUiState(
            metrics = listOf(fuel, fuelLow),
            readings = mapOf(fuel.id to n(41.0), fuelLow.id to MetricValue.Success(Value.BooleanValue(false), now.minusSeconds(2))),
            origin = VehicleDataOrigin.PLATFORM,
            mode = UxMode.UNKNOWN,
            diagnostics = com.aurocopilot.domain.analytics.DiagnosticsReading.Codes(
                listOf(com.aurocopilot.domain.analytics.TroubleCode("P0133")), VehicleDataOrigin.OBD_ADAPTER, now,
            ),
        )
        compose.setContent { MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) { OverviewSurface(state, zone = ZoneOffset.UTC, today = { today }) } }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.analytics_home_warnings_nothing)).assertExists()
        compose.onAllNodesWithTag("overview-stored-codes").assertCountEquals(0)
        compose.onAllNodesWithText(app.getString(R.string.analytics_report_attention)).assertCountEquals(0)
    }

    private fun checkLocked() {
        compose.onAllNodesWithTag(carPartTestTag(CarPart.CABIN)).assertCountEquals(0)
        compose.onAllNodesWithTag(TRIP_GLANCE_TEST_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(DAILY_DISTANCE_TEST_TAG).assertCountEquals(0)
        OverviewLink.entries.forEach { compose.onAllNodesWithTag(overviewLinkTestTag(it)).assertCountEquals(0) }
    }
}
