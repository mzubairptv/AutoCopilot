package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.PairedAdapter
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.auroColorScheme
import com.github.takahirom.roborazzi.captureRoboImage
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ACR-O1 (ADR-091) host validation — NO emulator, no Bluetooth: the OBD-II adapter card's every
 * state, its parked-only actions, and the absence of any clear-codes control.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h792dp-land-mdpi")
class ObdAdapterCardHostTest {

    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().getString(id, *args)

    private val elm = PairedAdapter("00:1D:A5:68:98:8B", "OBDII")
    private val phone = PairedAdapter("A4:50:46:12:34:56", "Sam's phone")

    private var allowed = 0
    private var chosen: PairedAdapter? = null
    private var reads = 0
    private var forgets = 0

    private fun render(state: ObdAdapterState, mode: UxMode? = UxMode.PARKED) {
        compose.setContent {
            MaterialTheme(colorScheme = auroColorScheme()) {
                Box(Modifier.fillMaxSize().background(AuroColors.Background).padding(24.dp)) {
                    ObdAdapterCard(
                        state = state,
                        drivingMode = mode,
                        onAllowBluetooth = { allowed++ },
                        onChoose = { chosen = it },
                        onReadNow = { reads++ },
                        onForget = { forgets++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** No ACTION may clear, erase or reset anything (the read-only notice may say "never clears"). */
    private fun noClearControl() {
        listOf("clear", "erase", "reset", "delete").forEach { word ->
            val controls = compose.onAllNodes(
                androidx.compose.ui.test.hasClickAction() and
                    androidx.compose.ui.test.hasText(word, substring = true, ignoreCase = true),
                useUnmergedTree = false,
            ).fetchSemanticsNodes()
            assertEquals(0, controls.size, "a control offers '$word'")
        }
    }

    @Test
    fun `permission needed - one action, and it asks for Bluetooth`() {
        render(ObdAdapterState.PermissionNeeded)
        compose.onNodeWithText(str(R.string.analytics_obd_permission)).assertExists()
        compose.onNodeWithTag("obd-allow").performClick()
        assertEquals(1, allowed)
        noClearControl()
    }

    @Test
    fun `choose - the paired devices by name, and Use picks exactly that one`() {
        render(ObdAdapterState.Choose(listOf(elm, phone)))
        compose.onNodeWithText("OBDII").assertExists()
        compose.onNodeWithText("Sam's phone").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/obd_choose.png")
        compose.onNodeWithTag(obdUseTestTag(elm)).performClick()
        assertEquals(elm, chosen)
        noClearControl()
    }

    @Test
    fun `a permanent denial offers the settings route, stated`() {
        render(ObdAdapterState.PermissionBlocked)
        compose.onNodeWithText(str(R.string.analytics_obd_permission_blocked)).assertExists()
        compose.onNodeWithTag("obd-settings").performClick()
        assertEquals(1, allowed)
    }

    @Test
    fun `an adapter reading turns stale like every other reading`() {
        val now = java.time.Instant.parse("2026-10-17T08:00:00Z")
        assertEquals(DataStatus.LIVE, dtcStatus(com.aurocopilot.domain.analytics.VehicleDataOrigin.OBD_ADAPTER, now.minusSeconds(30), now))
        assertEquals(DataStatus.STALE, dtcStatus(com.aurocopilot.domain.analytics.VehicleDataOrigin.OBD_ADAPTER, now.minus(STALE_AFTER).minusSeconds(1), now))
        assertEquals(DataStatus.SIMULATED, dtcStatus(com.aurocopilot.domain.analytics.VehicleDataOrigin.SIMULATED, now.minusSeconds(99_999), now))
    }

    @Test
    fun `nothing paired is stated with the way to fix it`() {
        render(ObdAdapterState.Choose(emptyList()))
        compose.onNodeWithTag("obd-none-paired").assertExists()
    }

    @Test
    fun `chosen - read now and stop using, and both wait while a read is in flight`() {
        render(ObdAdapterState.Chosen(elm, reading = false))
        compose.onNodeWithText(str(R.string.analytics_obd_using, "OBDII")).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/obd_chosen.png")
        compose.onNodeWithTag("obd-read-now").performClick()
        compose.onNodeWithTag("obd-forget").performClick()
        assertEquals(1, reads)
        assertEquals(1, forgets)
        noClearControl()
    }

    @Test
    fun `a read in flight is stated and the actions wait`() {
        render(ObdAdapterState.Chosen(elm, reading = true))
        compose.onNodeWithTag("obd-reading").assertExists()
        compose.onNodeWithTag("obd-read-now").assertIsNotEnabled()
        compose.onNodeWithTag("obd-forget").assertIsNotEnabled()
    }

    @Test
    fun `while driving nothing can be set up or read`() {
        render(ObdAdapterState.Choose(listOf(elm)), UxMode.DRIVING)
        compose.onNodeWithTag(obdUseTestTag(elm)).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.analytics_obd_parked_only)).assertExists()
    }

    @Test
    fun `with no driving mode known it locks like driving`() {
        render(ObdAdapterState.Chosen(elm, reading = false), mode = null)
        compose.onNodeWithTag("obd-read-now").assertDoesNotExist()
        compose.onNodeWithText(str(R.string.analytics_obd_parked_only)).assertExists()
    }

    @Test
    fun `every reason a source has no codes reads differently - none is 'no codes'`() {
        val texts = DiagnosticsUnavailableReason.entries.map { str(diagnosticsUnavailableRes(it)) }
        assertEquals(texts.size, texts.toSet().size, "two reasons share words: $texts")
        texts.forEach { assertEquals(false, it == str(R.string.analytics_dtc_none), "'$it' reads as 'no codes stored'") }
    }
}
