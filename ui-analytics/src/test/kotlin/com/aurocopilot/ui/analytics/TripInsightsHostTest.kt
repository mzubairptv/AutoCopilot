package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.LocalDate
import java.time.ZoneId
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
 * Trip-insights rung (ADR-142), host-side and with no emulator: the Trips screen's tiles and charts
 * render from the recorded trips, state what they cover, and keep "no trip", "no value" and zero apart.
 * Same caveats as CockpitSurfacesHostTest: an approximate theme on a 1240x792 dp window, not an AAOS display.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h792dp-land-mdpi")
class TripInsightsHostTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val utc: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 11, 18)

    private val speed = MetricDescriptor(
        id = MetricIds.VEHICLE_SPEED, label = "speed", category = MetricCategory.POWERTRAIN, dataType = MetricDataType.FLOAT,
        unit = "m/s", propertyId = MetricIds.VEHICLE_SPEED, source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private fun trip(
        daysAgo: Long,
        hour: Int,
        km: Double?,
        score: Double?,
        duration: Long? = 1_200,
        idle: Long? = 180,
        brakes: Int? = 1,
        accels: Int? = 0,
    ): TripSummary {
        val start = today.minusDays(daysAgo).atTime(hour, 0).toInstant(ZoneOffset.UTC)
        return TripSummary(
            tripId = UUID.nameUUIDFromBytes("ti-$daysAgo-$hour".toByteArray()), vehicleScope = "default_vehicle",
            startTime = start, endTime = start.plusSeconds(duration ?: 1_200),
            distanceKm = km, durationSeconds = duration, avgSpeedKph = 34.0, maxSpeedKph = 72.0, idleSeconds = idle,
            hardAccelerationEvents = accels, hardBrakingEvents = brakes,
            drivingScore = score?.let { DrivingScore(overall = it, components = emptyList(), coverage = 1.0, unavailableReason = null) },
        )
    }

    /** A realistic week, newest first as the repository holds it: no trip on two of the days, one trip with no distance. */
    private val week = listOf(
        trip(0, 17, 8.4, 88.0, idle = 240, brakes = 0, accels = 1),
        trip(0, 8, 12.6, 76.0),
        trip(1, 9, null, 64.0, brakes = null),
        trip(2, 18, 23.9, 91.0, duration = 2_400, idle = 300, brakes = 2),
        trip(4, 7, 5.2, null),
        trip(6, 12, 31.0, 58.0, duration = 3_000, idle = 600, brakes = 3, accels = 2),
    )

    private fun render(trips: List<TripSummary>) {
        val state = FakeAnalyticsUiState(listOf(speed), emptyMap(), VehicleDataOrigin.PLATFORM, trips = trips)
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background)) {
                    TripsSurface(state, today = { today }, zone = utc)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    @Test
    fun `a recorded week - tiles, distance per day, moving and idle, trend and habits`() {
        render(week)

        // Tiles: 6 trips; 81.1 km from the 5 with a distance; scored 5 of 6.
        compose.onNodeWithTag(TRIP_TOTALS_TEST_TAG).assertExists()
        compose.onNodeWithText("81.1").assertExists()
        compose.onNodeWithText(app.getString(R.string.analytics_kpi_distance_sub, 5, 6)).assertExists()
        compose.onNodeWithText(app.getString(R.string.analytics_kpi_score_sub, 5, 6)).assertExists()
        capture("trips_insights_top")

        // Distance per day: today 21 km; yesterday's only trip had no distance; two days had no trip at all.
        compose.onNodeWithTag(DAILY_DISTANCE_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_daily_week, "81.1", 5, 7)).assertExists()
        val noTrip = app.getString(R.string.analytics_daily_no_trip)
        val noFigure = app.getString(R.string.analytics_daily_no_figure)
        compose.onNode(hasContentDescription(noTrip, substring = true)).assertExists()
        compose.onNode(hasContentDescription(noFigure, substring = true)).assertExists()
        compose.onNode(hasContentDescription("21 " + app.getString(R.string.analytics_unit_km), substring = true)).assertExists()

        // Moving vs idle over the 6 trips that carry both figures.
        compose.onNodeWithText(app.getString(R.string.analytics_split_coverage, 6, 6)).assertExists()
        capture("trips_insights_charts")

        // Habits: 7 brakings and 3 accelerations over the 5 trips with a distance and both counts (81.1 km).
        compose.onNodeWithTag(HABITS_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_habits_coverage, 5, 6)).assertExists()
        compose.onNodeWithText(app.getString(R.string.analytics_habits_counted, 7, "81.1")).assertExists()
        compose.onNodeWithText(app.getString(R.string.analytics_habits_counted, 3, "81.1")).assertExists()
        compose.onNodeWithText("8.6").assertExists() // 7 / 81.1 km × 100
        compose.onNodeWithText("3.7").assertExists() // 3 / 81.1 km × 100
        compose.onAllNodesWithText(app.getString(R.string.analytics_habits_short, "10", "81.1")).assertCountEquals(0)
        capture("trips_insights_trend_habits")

        // The recent trips: an older trip shows its start, its distance and time, and its score badge.
        compose.onNodeWithTag("trip-row-${week[3].tripId}").performScrollTo()
        compose.onNode(hasContentDescription(app.getString(R.string.analytics_trip_score_line, "91", app.getString(R.string.analytics_band_excellent)))).assertExists()
        capture("trips_insights_recent")
    }

    @Test
    fun `no recorded trip - every card states its empty state and nothing is drawn as zero`() {
        render(emptyList())
        compose.onNodeWithText(app.getString(R.string.analytics_kpi_trips_sub)).assertExists()
        compose.onAllNodesWithText(app.getString(R.string.analytics_kpi_none)).assertCountEquals(3)
        compose.onNodeWithTag(DAILY_DISTANCE_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_daily_week_none)).assertExists()
        compose.onAllNodes(hasContentDescription(app.getString(R.string.analytics_daily_no_trip), substring = true)).assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.analytics_split_none)).assertExists()
        compose.onNodeWithTag(HABITS_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_habits_none)).assertExists()
        capture("trips_insights_empty")
    }

    @Test
    fun `a short history gives counts but no per-100-km rate`() {
        render(listOf(trip(0, 9, 3.1, 80.0, brakes = 1, accels = 0), trip(1, 9, 2.4, 70.0, brakes = 0, accels = 0)))
        compose.onNodeWithTag(HABITS_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_habits_short, "10", "5.5")).assertExists()
        compose.onAllNodesWithText(app.getString(R.string.analytics_habits_per_100)).assertCountEquals(0)
    }

    @Test
    fun `covered trips that add up to no time say so, not that no trip recorded the figures`() {
        render(listOf(trip(0, 9, 0.0, 80.0, duration = 0, idle = 0)))
        compose.onNodeWithTag(TIME_SPLIT_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_split_zero)).assertExists()
        compose.onAllNodesWithText(app.getString(R.string.analytics_split_none)).assertCountEquals(0)
    }

    @Test
    fun `a day where some trips had no distance is marked, and the mark is explained`() {
        render(listOf(trip(0, 9, 4.0, 80.0), trip(0, 12, null, 75.0)))
        compose.onNodeWithTag(DAILY_DISTANCE_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_daily_partial)).assertExists()
    }
}
