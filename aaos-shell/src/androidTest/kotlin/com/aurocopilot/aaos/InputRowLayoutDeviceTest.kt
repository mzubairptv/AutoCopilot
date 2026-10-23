package com.aurocopilot.aaos

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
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
 * the text field zero width. [AdaptiveInputRow] replaced it; this test asserts the properties a
 * driver sees, on whatever display it runs on, rather than a fixed pixel layout:
 *
 *  - every input-row button is ONE line high (its 76dp minimum, not a column of letters), and
 *    lies inside the window;
 *  - the text field is rendered at least [INPUT_FIELD_MIN_WIDTH] wide.
 *
 * It does not measure the conversation list — that is `LayoutRegressionDeviceTest`'s subject, and
 * its floors were measured on the 1408x792 default, not on this profile.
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
    fun `every input row control renders on one line inside the window`() {
        composeTestRule.awaitBindSettled()
        // Memory and the field are not rendered until the driving mode is first observed (ADR-064),
        // which can land after the bind settles; wait for every control before measuring.
        composeTestRule.waitUntil(60_000) {
            CONTROLS.all { composeTestRule.onAllNodesWithContentDescription(it).fetchSemanticsNodes().isNotEmpty() }
        }
        val window = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot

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

    @Test(timeout = 120_000)
    fun `the text field keeps a usable width`() {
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
        const val A11Y_MIC = "Start voice input"
        const val A11Y_SEND = "Send the request"
        const val A11Y_MEMORY_SHOW = "Show memory settings"
        const val A11Y_ANALYTICS_SHOW = "Show vehicle analytics"
        const val A11Y_LANGUAGE = "Switch the interface language"
        val CONTROLS = listOf(A11Y_MIC, A11Y_SEND, A11Y_LANGUAGE, A11Y_MEMORY_SHOW, A11Y_ANALYTICS_SHOW)
    }
}
