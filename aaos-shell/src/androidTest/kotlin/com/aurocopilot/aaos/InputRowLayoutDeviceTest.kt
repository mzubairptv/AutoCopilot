package com.aurocopilot.aaos

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The input row on the DEVICE'S OWN width — the regression guard for the 2026-10-22 cloud finding.
 *
 * On the API-35 `automotive_1024p_landscape` profile the plain `Row` squeezed the Analytics toggle
 * into one letter per line (~68x360 px in that run's screenshot, ~48x252dp at its ~1.43 density) and gave
 * the text field zero width. ADR-101 replaced it, and ADR-166 made it one line on every window; this test asserts the properties a
 * driver sees, on whatever display it runs on, rather than a fixed pixel layout:
 *
 *  - every input-row button is ONE line high (its 76dp minimum, not a column of letters), and
 *    lies inside the window;
 *  - the text field is rendered at least [INPUT_FIELD_MIN_WIDTH] wide.
 *
 * It does not measure the conversation list — that is `LayoutRegressionDeviceTest`'s subject, run on
 * both the 1408x792 and (since ADR-103's compact row) the 1024x768 profile.
 */
@RunWith(AndroidJUnit4::class)
class InputRowLayoutDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    private fun boundsOf(contentDescription: String): Rect =
        composeTestRule.onNodeWithContentDescription(contentDescription)
            .fetchSemanticsNode().boundsInRoot

    private fun Float.toDp() = this / composeTestRule.density.density

    @Test(timeout = 120_000)
    fun `every_input_row_control_renders_on_one_line_inside_the_window`() {
        composeTestRule.awaitBindSettled()
        // Memory and the field are not rendered until the driving mode is first observed (ADR-064),
        // which can land after the bind settles; wait for every control before measuring.
        // ADR-103: on a row too narrow for the FULL layout the toggles live behind ONE "More"
        // control, so the row is asserted in whichever mode the display chose, and in COMPACT the
        // menu is opened and its items held to the same 76 dp target.
        composeTestRule.waitUntil(60_000) {
            val full = CONTROLS.all { composeTestRule.onAllNodesWithContentDescription(it).fetchSemanticsNodes().isNotEmpty() }
            val compact = composeTestRule.onAllNodesWithTag(MORE_CONTROLS_TEST_TAG).fetchSemanticsNodes().isNotEmpty() &&
                composeTestRule.onAllNodesWithContentDescription(A11Y_SEND).fetchSemanticsNodes().isNotEmpty()
            full || compact
        }
        val compact = composeTestRule.onAllNodesWithTag(MORE_CONTROLS_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
        val window = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot
        android.util.Log.i(TAG, "DEVICE_PROOF|INPUT_ROW|mode=${if (compact) "COMPACT" else "FULL"}|window_width_dp=${window.width.toDp()}")

        if (compact) {
            val rowControls = listOf(A11Y_MIC, A11Y_SEND, A11Y_MORE)
            val tops = rowControls.map { boundsOf(it).top }
            for (description in rowControls) assertOneLineInside(description, window)
            assertTrue(
                "the COMPACT row must be ONE line: control tops $tops",
                tops.max() - tops.min() < MIN_TARGET_DP * composeTestRule.density.density / 2,
            )
            composeTestRule.onNodeWithTag(MORE_CONTROLS_TEST_TAG).performClick()
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithContentDescription(A11Y_LANGUAGE).fetchSemanticsNodes().isNotEmpty()
            }
            val menuItems = listOf(A11Y_LANGUAGE, A11Y_MEMORY_SHOW, A11Y_ANALYTICS_SHOW)
            // The dropdown scales in, and its items exist before it lands: CI 41315628098 measured one at 23.8 dp
            // with no shell change since the last green run. An item that stays short still fails just below.
            runCatching {
                composeTestRule.waitUntil(10_000) { menuItems.all { boundsOf(it).height.toDp() >= MIN_TARGET_DP - 1f } }
            }
            for (description in menuItems) {
                val item = boundsOf(description)
                android.util.Log.i(TAG, "DEVICE_PROOF|INPUT_ROW|menu_item=$description|height_dp=${item.height.toDp()}")
                assertTrue("menu item '$description' is ${item.height.toDp()}dp tall, under the 76dp target", item.height.toDp() >= MIN_TARGET_DP - 1f)
            }
            return
        }

        for (description in CONTROLS) {
            val bounds = boundsOf(description)
            android.util.Log.i(
                TAG,
                "DEVICE_PROOF|INPUT_ROW|control=$description|width_dp=${bounds.width.toDp()}" +
                    "|height_dp=${bounds.height.toDp()}|window_width_dp=${window.width.toDp()}",
            )
            assertTrue(
                "'$description' measured ${bounds.height.toDp()}dp tall — a one-line button is its " +
                    "${MIN_TARGET_DP}dp target, and the 2026-10-22 run's Analytics was a column of letters",
                bounds.height.toDp() < MIN_TARGET_DP * 1.5f,
            )
            assertTrue(
                "'$description' is not inside the window: $bounds vs $window",
                bounds.left >= window.left && bounds.right <= window.right,
            )
        }
    }

    private fun assertOneLineInside(description: String, window: Rect) {
        val bounds = boundsOf(description)
        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|INPUT_ROW|control=$description|width_dp=${bounds.width.toDp()}|height_dp=${bounds.height.toDp()}",
        )
        assertTrue("'$description' measured ${bounds.height.toDp()}dp tall", bounds.height.toDp() < MIN_TARGET_DP * 1.5f)
        assertTrue("'$description' is not inside the window: $bounds vs $window", bounds.left >= window.left && bounds.right <= window.right)
    }

    @Test(timeout = 120_000)
    fun `the_text_field_keeps_a_usable_width`() {
        composeTestRule.awaitBindSettled()
        composeTestRule.waitUntil(60_000) {
            composeTestRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        val field = composeTestRule.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        android.util.Log.i(TAG, "DEVICE_PROOF|INPUT_ROW|field_width_dp=${field.width.toDp()}")
        assertTrue(
            "the text field measured ${field.width.toDp()}dp wide — the 2026-10-22 run gave it zero",
            field.width.toDp() >= INPUT_FIELD_MIN_WIDTH.value - 1f,
        )
    }

    private companion object {
        const val TAG = "AAOS_INPUT_ROW_PROOF"
        const val MIN_TARGET_DP = 76f

        /** Spoken labels, duplicated on the rung-22 convention: the guard fails if they change. */
        const val A11Y_MIC = "Start a voice conversation" // ADR-105: the default VOICE mode's Mic
        const val A11Y_SEND = "Send the request"
        const val A11Y_MEMORY_SHOW = "Show memory settings"
        const val A11Y_ANALYTICS_SHOW = "Show vehicle analytics"
        const val A11Y_LANGUAGE = "Switch the interface language"
        const val A11Y_MORE = "More controls: language, memory and analytics"
        val CONTROLS = listOf(A11Y_MIC, A11Y_SEND, A11Y_LANGUAGE, A11Y_MEMORY_SHOW, A11Y_ANALYTICS_SHOW)
    }
}
