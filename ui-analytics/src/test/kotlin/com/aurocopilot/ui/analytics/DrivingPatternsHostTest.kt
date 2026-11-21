package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ADR-146, host-side and with no emulator: the Graphs screen's pattern charts render from the session
 * series, state what they are built from, and are not offered without the signals they need or while
 * driving. Same caveats as the other host tests: an approximate theme, not an AAOS display.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h792dp-land-mdpi")
class DrivingPatternsHostTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val now: Instant = Instant.parse("2026-11-21T10:00:00Z")

    private fun metric(id: String, unit: String) = MetricDescriptor(
        id = id, label = id, category = MetricCategory.POWERTRAIN, dataType = MetricDataType.FLOAT, unit = unit,
        propertyId = id, source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, "m/s")
    private val rpm = metric(MetricIds.ENGINE_RPM, "rpm")

    /** Three minutes of town driving: stop, pull away through the gears, cruise, slow down. RPM within 300 ms. */
    private val drive: Map<String, MetricSeries> = run {
        val t0 = now.toEpochMilli() - 180_000
        val kmh = (0 until 180).map { s ->
            when {
                s < 20 -> 0.0
                s < 60 -> (s - 20) * 1.5
                s < 140 -> 60.0 + kotlin.math.sin(s / 7.0) * 6
                else -> 60.0 - (s - 140) * 1.4
            }.coerceAtLeast(0.0)
        }
        val rpmFor = { v: Double -> if (v < 1) 800.0 else 900.0 + (v % 20) * 90 + v * 8 }
        mapOf(
            speed.id to MetricSeries(speed.id, "m/s", kmh.mapIndexed { i, v -> MetricPoint(t0 + i * 1_000L, v / 3.6) }),
            rpm.id to MetricSeries(rpm.id, "rpm", kmh.mapIndexed { i, v -> MetricPoint(t0 + i * 1_000L + 300, rpmFor(v)) }),
        )
    }

    private fun render(metrics: List<MetricDescriptor>, series: Map<String, MetricSeries>, mode: UxMode = UxMode.PARKED) {
        val readings = metrics.associate { it.id to MetricValue.Success(Value.NumberValue(10.0), now) }
        val state = FakeAnalyticsUiState(metrics, readings, VehicleDataOrigin.PLATFORM, mode = mode, series = series)
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background)) { GraphsSurface(state, clock = { now }) }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    @Test
    fun `a recorded drive - engine speed against road speed, and time at each speed`() {
        render(listOf(speed, rpm), drive)
        compose.onNodeWithTag(SPEED_RPM_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_patterns_rpm_caption, "1.5", 180, 0, 0)).assertExists()
        capture("patterns_speed_rpm")
        compose.onNodeWithTag(SPEED_BANDS_TEST_TAG).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_patterns_band_stopped)).assertExists()
        capture("patterns_speed_bands")
    }

    @Test
    fun `no engine-speed signal - no scatter is offered, the speed bands still are`() {
        render(listOf(speed), drive.filterKeys { it == speed.id })
        compose.onAllNodesWithTag(SPEED_RPM_TEST_TAG).assertCountEquals(0)
        compose.onNodeWithTag(SPEED_BANDS_TEST_TAG).performScrollTo()
    }

    @Test
    fun `too few readings - each card says so instead of drawing`() {
        val t = now.toEpochMilli()
        render(listOf(speed, rpm), mapOf(speed.id to MetricSeries(speed.id, "m/s", listOf(MetricPoint(t, 10.0)))))
        compose.onNodeWithText(app.getString(R.string.analytics_patterns_rpm_none)).performScrollTo()
        compose.onNodeWithText(app.getString(R.string.analytics_patterns_bands_none)).performScrollTo()
    }

    @Test
    fun `driving - no pattern chart is composed`() {
        render(listOf(speed, rpm), drive, mode = UxMode.DRIVING)
        compose.onAllNodesWithTag(SPEED_RPM_TEST_TAG).assertCountEquals(0)
        compose.onAllNodesWithTag(SPEED_BANDS_TEST_TAG).assertCountEquals(0)
    }
}
