package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.MotionCalibration
import com.aurocopilot.domain.analytics.MotionReport
import com.aurocopilot.domain.analytics.MotionSettings
import com.aurocopilot.domain.analytics.MotionSettingsBook
import com.aurocopilot.domain.analytics.MotionSettingsLoad
import com.aurocopilot.domain.analytics.MotionSettingsStore
import com.aurocopilot.domain.analytics.MotionSpeedSource
import com.aurocopilot.domain.analytics.RoadRoughness
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ACR-D3 (ADR-120) host validation: the Motion and speed card states what is NOT measured (still
 * calibrating, no limit) instead of zeros, says plainly that no position is read, and its settings
 * follow the driving lock. Captured by Roborazzi.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h792dp-land-mdpi")
class MotionCardHostTest {

    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().getString(id, *args)
    private fun plural(id: Int, n: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().resources.getQuantityString(id, n, *args)

    private class Store(var saved: MotionSettings? = null) : MotionSettingsStore {
        override fun load() = MotionSettingsLoad(MotionSettings())
        override fun save(settings: MotionSettings) {
            saved = settings
        }
    }

    private fun render(report: MotionReport, book: MotionSettingsBook, mode: UxMode = UxMode.PARKED, gps: (Boolean) -> Unit = {}, denied: Boolean = false) {
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    Box(Modifier.fillMaxSize().background(AuroColors.Background).padding(24.dp)) {
                        MotionCard(MutableStateFlow(report), book, mode, gps, denied)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `before calibration and without a limit, nothing is shown as a number`() {
        render(MotionReport(MotionCalibration.WAITING_FOR_STRAIGHT_ACCELERATION, null, null, null, null, null, false, null), MotionSettingsBook(Store()))
        compose.onNodeWithText(str(R.string.analytics_motion_explain)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_motion_calibrating_drive)).assertExists()
        compose.onNodeWithTag("motion-harsh").assertDoesNotExist()
        compose.onNodeWithText(str(R.string.analytics_motion_road_unknown)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_motion_no_limit)).assertExists()
    }

    @Test
    fun `calibrated with a limit - counts, road, speeding and its source, and choosing a limit saves it`() {
        val store = Store()
        val book = MotionSettingsBook(store)
        book.set(MotionSettings(speedLimitKph = 80))
        val calls = mutableListOf<Boolean>()
        render(
            MotionReport(MotionCalibration.CALIBRATED, 2, 1, RoadRoughness.MODERATE, 37, MotionSpeedSource.VEHICLE, false, Instant.EPOCH),
            book,
            gps = { calls += it },
        )
        compose.onNodeWithText(str(R.string.analytics_motion_harsh, 2, 1)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_motion_road_moderate)).assertExists()
        compose.onNodeWithText(plural(R.plurals.analytics_motion_speeding, 37, 37, str(R.string.analytics_motion_source_vehicle))).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/motion_card.png")
        compose.onNodeWithTag("motion-limit-100").performClick()
        compose.waitForIdle()
        assertEquals(100, store.saved?.speedLimitKph)
        compose.onNodeWithTag("motion-gps").performClick()
        assertEquals(listOf(true), calls, "the shell decides (it asks for the permission first)")
    }

    @Test
    fun `while driving the settings cannot change, and a refused permission is stated`() {
        render(MotionReport.NONE, MotionSettingsBook(Store()), mode = UxMode.DRIVING, denied = true)
        compose.onNodeWithText(str(R.string.analytics_motion_no_sensor)).assertExists()
        compose.onNodeWithTag("motion-limit-80").assertIsNotEnabled()
        compose.onNodeWithTag("motion-gps").assertIsNotEnabled()
        compose.onNodeWithTag("motion-gps-denied").assertExists()
    }
}
