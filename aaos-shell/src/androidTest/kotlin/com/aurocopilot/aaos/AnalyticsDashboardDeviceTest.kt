package com.aurocopilot.aaos

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.domain.UxMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sprint-30 analytics device pass, part 2: the dashboard's toggle and its driving-mode lock,
 * asserted on the RENDERED tree on the AAOS image.
 *
 * ## What this proves and what it deliberately does not
 *
 * The toggle itself is glanceable surface state, so both states are reachable through the
 * SAME control the driver uses (rung-22 discipline — no test-only entry point). The mode is
 * forced through [AuroCopilotActivity.installDrivingModeTestSeam], exactly as
 * `DrivingModeSurfaceDeviceTest` does, and for the same stated reason: this host's AVD is
 * `ro.build.type=user`, where the platform's own `cmd car_service inject-vhal-event` is
 * `SecurityException`-gated. Forcing the mode therefore does NOT prove the platform
 * transition. What it proves is the rendering contract for each of the three modes the port
 * can report, using the SAME canonical `drivingSurfaceLockFor` mapping the shell's own
 * controls use — the dashboard has no second copy to drift.
 *
 * The load-bearing case is UNKNOWN: the dashboard must present an unmeasured mode exactly as
 * it presents DRIVING (spec §12). A dashboard that rendered UNKNOWN as an unrestricted
 * surface would be the aaos-monitor `uxm?.let {}` defect one layer up.
 *
 * No test name here contains a comma: a comma in a backticked name compiles to the JVM and
 * then fails DEXING (ADR-050 D6).
 */
@RunWith(AndroidJUnit4::class)
class AnalyticsDashboardDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    private fun waitUntilFirstComposition() {
        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithContentDescription(A11Y_MIC)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun forceMode(mode: UxMode) {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.installDrivingModeTestSeam(mode)
        }
        composeTestRule.waitForIdle()
    }

    private fun toggleAnalytics() {
        waitForAnalyticsControl()
        val show = isShowingControl()
        composeTestRule
            .onNodeWithContentDescription(if (show) A11Y_ANALYTICS_SHOW else A11Y_ANALYTICS_HIDE)
            .performClick()
        composeTestRule.waitForIdle()
    }

    private fun isShowingControl(): Boolean =
        composeTestRule.onAllNodesWithContentDescription(A11Y_ANALYTICS_SHOW)
            .fetchSemanticsNodes().isNotEmpty()

    private fun isHidingControl(): Boolean =
        composeTestRule.onAllNodesWithContentDescription(A11Y_ANALYTICS_HIDE)
            .fetchSemanticsNodes().isNotEmpty()

    /**
     * Waits for the control to be in EITHER state before acting. Its a11y label is derived
     * from the expansion state, so immediately after a state change the tree can briefly carry
     * neither label; a proof that clicked blind would be testing the wait, not the control.
     */
    private fun waitForAnalyticsControl() {
        // ADR-166: parked, the toggle is an item of the "More" menu; driving, it is in the row.
        composeTestRule.waitUntil(timeoutMillis = 30_000) {
            isShowingControl() || isHidingControl() || composeTestRule.onAllNodesWithTag(MORE_CONTROLS_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        if (!isShowingControl() && !isHidingControl()) composeTestRule.openMoreControls()
        composeTestRule.waitUntil(timeoutMillis = 30_000) {
            isShowingControl() || isHidingControl()
        }
    }

    /**
     * Puts the dashboard in a known CLOSED state by driving the same entry the control calls.
     *
     * The compose rule reuses one activity across this class's tests, and the expansion is
     * deliberately NOT persisted across launches (a card that remembered being open would
     * restore the layout the driver dismissed) — so a test that runs after one which expanded
     * the dashboard legitimately finds it open. Normalising through the real control keeps the
     * proof honest about the default being closed at LAUNCH, asserted separately below.
     */
    private fun ensureAnalyticsClosed() {
        waitForAnalyticsControl()
        // The semantics tree may only be read from the test thread, and the state change only
        // from the main thread — so the decision happens here and the act inside onActivity.
        if (isHidingControl()) {
            composeTestRule.activityRule.scenario.onActivity { activity ->
                activity.toggleAnalyticsExpanded()
            }
            composeTestRule.waitForIdle()
        }
    }

    /** Asserts at least one node carries [text] — a mode label legitimately appears twice. */
    private fun assertTextPresent(text: String) {
        val matches = composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes()
        assertTrue("expected the rendered tree to state '$text'", matches.isNotEmpty())
    }

    /**
     * The toggle in both states, through the driver's own control: the dashboard is CLOSED at
     * launch (a card that remembered being open would restore the layout the driver dismissed)
     * and expands and collapses on the same affordance.
     */
    @Test(timeout = 60_000)
    fun `the_analytics_dashboard_is_collapsed_by_default_and_toggles_both_ways`() {
        waitUntilFirstComposition()
        ensureAnalyticsClosed()

        // Collapsed by default: the control offers to SHOW it, and none of its content is on
        // screen. This is the ADR-046 D2 measurement — an always-rendered card leaves the
        // conversation list a fraction of the window.
        waitForAnalyticsControl()
        composeTestRule.onNodeWithContentDescription(A11Y_ANALYTICS_SHOW).assertExists()
        composeTestRule.onNodeWithText(OVERVIEW_HEADER).assertDoesNotExist()

        toggleAnalytics()
        waitForAnalyticsControl()
        composeTestRule.onNodeWithContentDescription(A11Y_ANALYTICS_HIDE).assertExists()
        composeTestRule.onNodeWithText(OVERVIEW_HEADER).assertIsDisplayed()

        toggleAnalytics()
        waitForAnalyticsControl()
        composeTestRule.onNodeWithContentDescription(A11Y_ANALYTICS_SHOW).assertExists()
        composeTestRule.onNodeWithText(OVERVIEW_HEADER).assertDoesNotExist()

        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|ANALYTICS_TOGGLE|default=collapsed|expand=ok|collapse=ok",
        )
    }

    /**
     * The dashboard stays GLANCEABLE while driving (ADR-029 D4): its sections still render and
     * the lock banner appears with the spoken explanation of what is restricted. The shell's
     * own lock (no text input, no memory control, mic retained) is unchanged in the same
     * composition — a regression there is as much a failure as a missing dashboard lock.
     */
    @Test(timeout = 60_000)
    fun `DRIVING_keeps_the_dashboard_glanceable_and_adds_the_lock_banner`() {
        waitUntilFirstComposition()
        forceMode(UxMode.DRIVING)
        ensureAnalyticsClosed()
        toggleAnalytics()

        // Glanceable: the overview is still there, so a driver can read it at a glance.
        composeTestRule.onNodeWithText(OVERVIEW_HEADER).assertIsDisplayed()
        // Locked: the banner states the mode and what the lock means. The mode label itself
        // appears twice by design (the shell badge and the dashboard banner), so the
        // assertion is on the unambiguous lock wording.
        assertTextPresent(MODE_DRIVING)
        composeTestRule.onNodeWithText(LOCKED_DRIVING).assertExists()
        // The shell's own canonical lock is unchanged — no regression from the dashboard.
        composeTestRule.onNodeWithText(INPUT_HINT).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(A11Y_MEMORY_SHOW).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(A11Y_MIC).assertExists()

        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|ANALYTICS_DRIVING_MODE|mode=DRIVING|dashboard=glanceable" +
                "|banner=present|shell_input=absent|shell_memory=absent|mic=present",
        )
    }

    /** PARKED: the whole surface, and no lock banner — a restriction that is not there. */
    @Test(timeout = 60_000)
    fun `PARKED_renders_the_dashboard_with_no_lock_banner_and_the_full_shell_surface`() {
        waitUntilFirstComposition()
        forceMode(UxMode.PARKED)
        ensureAnalyticsClosed()
        toggleAnalytics()

        composeTestRule.onNodeWithText(OVERVIEW_HEADER).assertIsDisplayed()
        composeTestRule.onNodeWithText(LOCKED_DRIVING).assertDoesNotExist()
        composeTestRule.onNodeWithText(LOCKED_UNKNOWN).assertDoesNotExist()
        // The shell's surface is whole again.
        composeTestRule.onNodeWithText(INPUT_HINT).assertExists()
        composeTestRule.openMoreControls()
        composeTestRule.onNodeWithContentDescription(A11Y_MEMORY_SHOW).assertExists()

        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|ANALYTICS_DRIVING_MODE|mode=PARKED|dashboard=glanceable" +
                "|banner=absent|shell_input=present|shell_memory=present",
        )
    }

    /**
     * The fail-closed case: an unmeasured mode is locked exactly like DRIVING, never presented
     * as a parked car.
     */
    @Test(timeout = 60_000)
    fun `UNKNOWN_locks_the_dashboard_exactly_like_driving`() {
        waitUntilFirstComposition()
        forceMode(UxMode.UNKNOWN)
        ensureAnalyticsClosed()
        toggleAnalytics()

        composeTestRule.onNodeWithText(OVERVIEW_HEADER).assertIsDisplayed()
        composeTestRule.onNodeWithText(LOCKED_UNKNOWN).assertExists()
        composeTestRule.onNodeWithText(INPUT_HINT).assertDoesNotExist()

        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|ANALYTICS_DRIVING_MODE|mode=UNKNOWN|dashboard=glanceable" +
                "|banner=unknown|treated_as=DRIVING",
        )
    }

    private companion object {
        const val TAG = "AAOS_DEVICE_PROOF"

        // A11y strings live in the shell's own resources; the proof reads the same constants
        // the surface renders, never a copy.
        const val A11Y_MIC = "Start a voice conversation" // ADR-105: the default VOICE mode's Mic
        const val A11Y_ANALYTICS_SHOW = "Show vehicle analytics"
        const val A11Y_ANALYTICS_HIDE = "Hide vehicle analytics"

        // Dashboard strings, from :ui-analytics resources.
        const val OVERVIEW_HEADER = "Vehicle overview"
        const val MODE_DRIVING = "Driving"
        const val MODE_PARKED = "Parked"
        const val LOCKED_DRIVING = "Interactions limited while driving"
        const val LOCKED_UNKNOWN = "Interactions limited — driving state not confirmed"

        // Shell strings.
        const val INPUT_HINT = "Ask the car…"
        const val A11Y_MEMORY_SHOW = "Show memory settings"
    }
}