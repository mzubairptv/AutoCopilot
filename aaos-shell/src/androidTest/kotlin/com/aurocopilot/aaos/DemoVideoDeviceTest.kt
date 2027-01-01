package com.aurocopilot.aaos

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.ui.analytics.GRAPHS_SURFACE_TEST_TAG
import com.aurocopilot.ui.analytics.GRAPH_OVERLAY_TEST_TAG
import com.aurocopilot.ui.analytics.graphChartTestTag
import com.aurocopilot.ui.analytics.GraphLayout
import com.aurocopilot.ui.analytics.LIVE_SURFACE_TEST_TAG
import com.aurocopilot.ui.analytics.OVERVIEW_SURFACE_TEST_TAG
import com.aurocopilot.ui.analytics.graphLayoutTestTag
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-102: the README demo — a paced walk through the redesigned shell for the cloud workflow's
 * `suite=demo` job, which records the display with `screenrecord` while this runs on a
 * `-Paaos.vehicleSource=SIMULATED` build (the deterministic drive simulator gives the gauges and
 * graphs moving data; every value on screen is labelled SIMULATED).
 *
 * This is presentation footage, not a behaviour proof: each surface's behaviour is asserted by its own
 * test. It asserts only that each step was reachable within a bound, and it captures a still per
 * step into [DEMO_DIR] (pulled by aaos-instrument.sh) for the README's stills.
 */
@RunWith(AndroidJUnit4::class)
class DemoVideoDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { String(it.readBytes()) }

    private var stills = 0

    private fun onActivity(block: (AuroCopilotActivity) -> Unit) {
        composeTestRule.activityRule.scenario.onActivity(block)
        composeTestRule.waitForIdle()
    }

    private fun awaitTag(tag: String) = composeTestRule.waitUntil(timeoutMillis = WAIT_MS) {
        composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** Runs [action] until it succeeds or [RETRY_MS] passes; every failure's stack is logged once per kind. */
    private fun retrying(step: String, action: () -> Unit): Boolean {
        val until = System.currentTimeMillis() + RETRY_MS
        val seen = HashSet<String>()
        while (System.currentTimeMillis() < until) {
            try {
                composeTestRule.waitForIdle()
                action()
                return true
            } catch (e: Throwable) {
                if (seen.add(e::class.java.name)) android.util.Log.w(TAG, "DEVICE_PROOF|DEMO|$step|retry", e)
                Thread.sleep(500)
            }
        }
        android.util.Log.w(TAG, "DEVICE_PROOF|DEMO|$step|gave-up|kinds=$seen")
        return false
    }

    /** Holds the frame for the viewer, then keeps a still of it. */
    private fun hold(name: String, ms: Long = HOLD_MS) {
        composeTestRule.waitForIdle()
        Thread.sleep(ms)
        shell("screencap -p $DEMO_DIR/${"%02d".format(++stills)}-$name.png")
    }

    @Test(timeout = 600_000)
    fun `a_paced_walk_through_the_redesigned_shell`() {
        shell("rm -rf $DEMO_DIR")
        shell("mkdir -p $DEMO_DIR")
        // The recording starts HERE, not in the CI script: run 40339991967 spent much of
        // screenrecord's 180 s limit on Gradle installing the APKs before the first frame.
        val recording = instrumentation.uiAutomation.executeShellCommand(
            "screenrecord --bit-rate 8000000 --time-limit $RECORD_LIMIT_S $DEMO_DIR/$VIDEO_NAME",
        )
        composeTestRule.awaitBindSettled()
        onActivity { it.installDrivingModeTestSeam(UxMode.PARKED) }
        awaitTag(CONVERSATION_LIST_TEST_TAG)
        hold("copilot-welcome")

        // A suggestion chip submits exactly like typing.
        if (composeTestRule.onAllNodesWithTag(suggestionTestTag(1)).fetchSemanticsNodes().isNotEmpty()) {
            composeTestRule.onNodeWithTag(suggestionTestTag(1)).performClick()
        } else {
            onActivity { it.submitUtterance("turn on the AC") }
        }
        awaitTag(TURN_UTTERANCE_TEST_TAG)
        hold("copilot-turn")

        // The simulated drive sits parked for its first 30 s, then pulls away: Home and Live hold
        // long enough that Live shows the pull-away and Graphs plots it.
        onActivity { it.navigateTo(ShellDestination.HOME) }
        awaitTag(OVERVIEW_SURFACE_TEST_TAG)
        hold("home", ms = 7_000)

        onActivity { it.navigateTo(ShellDestination.LIVE) }
        awaitTag(LIVE_SURFACE_TEST_TAG)
        hold("live-gauges", ms = 14_000)

        // Graphs: let the simulated drive draw a while before and after switching to the overlay.
        onActivity { it.navigateTo(ShellDestination.GRAPHS) }
        awaitTag(GRAPHS_SURFACE_TEST_TAG)
        // The ~554 dp window puts the first chart just below the controls: bring it into view.
        retrying("graphs-scroll") {
            composeTestRule.onNodeWithTag(graphChartTestTag(MetricIds.VEHICLE_SPEED), useUnmergedTree = true).performScrollTo()
        }
        hold("graphs-stacked", ms = 12_000)
        retrying("overlay-click") {
            composeTestRule.onNodeWithTag(graphLayoutTestTag(GraphLayout.OVERLAY), useUnmergedTree = true).performScrollTo().performClick()
        }
        retrying("overlay-scroll") {
            composeTestRule.onNodeWithTag(GRAPH_OVERLAY_TEST_TAG, useUnmergedTree = true).performScrollTo()
        }
        hold("graphs-overlay", ms = 8_000)

        onActivity { it.navigateTo(ShellDestination.DIAGNOSTICS) }
        hold("diagnostics")
        onActivity { it.navigateTo(ShellDestination.TRIPS) }
        hold("trips")

        // The agent-graph explorer: run the mixed probe and show the path it took.
        // Bounded retries: a step that cannot be performed is logged and the footage goes on. (The
        // ConcurrentModificationException runs 40336182584/40339991967 saw was the repository's, fixed
        // in ADR-102 D6; it is not a reason to retry.)
        onActivity { it.navigateTo(ShellDestination.SYSTEM) }
        Thread.sleep(2_000)
        retrying("graph-open") {
            composeTestRule.onNodeWithTag(AGENT_GRAPH_TOGGLE_TEST_TAG, useUnmergedTree = true).performScrollTo().performClick()
        }
        val probed = retrying("probe-click") {
            composeTestRule.onNodeWithTag(agentGraphProbeTestTag(GraphProbe.MIXED), useUnmergedTree = true).performScrollTo().performClick()
        }
        if (probed) {
            // Bring the executed path into view (the card sits below the status card).
            retrying("path-scroll") {
                composeTestRule.onNodeWithTag(agentGraphNodeTestTag("query_router"), useUnmergedTree = true).performScrollTo()
            }
        }
        hold("system-agent-graph", ms = 5_000)

        onActivity { it.navigateTo(ShellDestination.COPILOT) }
        onActivity { it.toggleChromeLanguage() }
        hold("copilot-urdu")
        onActivity { it.toggleChromeLanguage() }

        onActivity { it.installDrivingModeTestSeam(UxMode.DRIVING) }
        hold("copilot-driving")

        // SIGINT lets screenrecord finalise the MP4 before the stream is closed.
        shell("pkill -INT screenrecord")
        Thread.sleep(3_000)
        recording.close()

        // After the film: one still of every page in both languages, parked, then the driving screen.
        listOf("en", "ur").forEach { language ->
            onActivity { it.installDrivingModeTestSeam(UxMode.PARKED) }
            ShellDestination.entries.forEach { page ->
                onActivity { it.navigateTo(page) }
                hold("page-${page.name.lowercase()}-$language", ms = PAGE_MS)
            }
            onActivity { it.navigateTo(ShellDestination.COPILOT) }
            onActivity { it.installDrivingModeTestSeam(UxMode.DRIVING) }
            hold("page-driving-$language", ms = PAGE_MS)
            onActivity { it.toggleChromeLanguage() }
        }
        android.util.Log.i(TAG, "DEVICE_PROOF|DEMO|stills=$stills")
        assertTrue("the demo kept $stills stills", stills == EXPECTED_STILLS)
    }

    private companion object {
        const val TAG = "AAOS_DEMO_VIDEO"
        /** Shell-owned and adb-readable; pulled by .github/scripts/aaos-instrument.sh. */
        const val DEMO_DIR = "/data/local/tmp/aurocopilot-demo"
        const val HOLD_MS = 3_500L
        const val WAIT_MS = 60_000L
        const val RETRY_MS = 20_000L
        /** The film's 11, then the pages and the driving screen in two languages. */
        val EXPECTED_STILLS = 11 + 2 * (ShellDestination.entries.size + 1)
        const val PAGE_MS = 2_000L
        const val RECORD_LIMIT_S = 175
        const val VIDEO_NAME = "aurocopilot-demo.mp4"
    }
}
