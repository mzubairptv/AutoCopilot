package com.aurocopilot.ui.analytics

import androidx.compose.ui.test.junit4.createComposeRule
import com.aurocopilot.domain.UxMode
import com.aurocopilot.ui.analytics.theme.LocalAuroMotion
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ADR-102 (guardian F6): motion is allowed ONLY while parked. DrivingModeLayout is where every
 * dashboard surface gets the switch; outside it the default is off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MotionGateHostTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `motion is on only while parked, and off by default`() {
        val seen = HashMap<String, Boolean>()
        compose.setContent {
            seen["default"] = LocalAuroMotion.current
            UxMode.entries.forEach { mode ->
                DrivingModeLayout(drivingMode = mode) { seen[mode.name] = LocalAuroMotion.current }
            }
        }
        compose.waitForIdle()
        assertEquals(false, seen["default"])
        assertEquals(true, seen["PARKED"])
        assertEquals(false, seen["DRIVING"])
        assertEquals(false, seen["UNKNOWN"])
    }
}
