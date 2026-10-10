package com.aurocopilot.aaos

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Plan Phase 6 device proofs (written with the rung; RUN in the device window): the cockpit rail,
 * the System surface, and a knowledge answer's citation on the rendered tree. Driven through the
 * entries the controls call (the rung-22 discipline: no test presses a button).
 */
@RunWith(AndroidJUnit4::class)
class CockpitDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    /** The mode is observed asynchronously (UNKNOWN at launch): force it so the proof cannot race it. */
    private fun forceMode(mode: com.aurocopilot.domain.UxMode) {
        composeTestRule.activityRule.scenario.onActivity { it.installDrivingModeTestSeam(mode) }
        composeTestRule.waitForIdle()
    }

    @Test(timeout = 120_000)
    fun `the rail is present and the copilot surface is the launch destination`() {
        composeTestRule.awaitBindSettled()
        forceMode(com.aurocopilot.domain.UxMode.PARKED)
        composeTestRule.onNodeWithTag(NAV_RAIL_TEST_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).assertIsDisplayed()
    }

    @Test(timeout = 120_000)
    fun `the system destination states its status`() {
        composeTestRule.awaitBindSettled()
        forceMode(com.aurocopilot.domain.UxMode.PARKED)
        composeTestRule.activityRule.scenario.onActivity { it.navigateTo(ShellDestination.SYSTEM) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(SYSTEM_STATUS_TEST_TAG).assertIsDisplayed()
    }

    @Test(timeout = 120_000)
    fun `while driving the rail is gone and the conversation surface is shown even with SYSTEM selected`() {
        composeTestRule.awaitBindSettled()
        forceMode(com.aurocopilot.domain.UxMode.PARKED)
        composeTestRule.activityRule.scenario.onActivity { it.navigateTo(ShellDestination.SYSTEM) }
        forceMode(com.aurocopilot.domain.UxMode.DRIVING)
        composeTestRule.onAllNodesWithTag(NAV_RAIL_TEST_TAG).assertCountEquals(0)
        composeTestRule.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).assertIsDisplayed()
    }

    @Test(timeout = 180_000)
    fun `a knowledge answer shows where it came from`() {
        composeTestRule.awaitBindSettled()
        composeTestRule.activityRule.scenario.onActivity { it.submitUtterance("how is idle time calculated") }
        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithTag(TURN_SOURCES_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(TURN_SOURCES_TEST_TAG).assertIsDisplayed()
    }
}
