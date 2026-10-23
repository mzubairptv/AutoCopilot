package com.aurocopilot.aaos

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.UxMode
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The screen tour: every shell surface, driven through the SAME seams the other device proofs use
 * (`navigateTo`, the toggles, `submitUtterance`, the driving-mode and mic seams), captured as a
 * full-display screenshot (system bars included, so the Automotive chrome is in the evidence).
 *
 * This is EVIDENCE capture for the QA report, not a second opinion on behaviour: each surface's
 * behaviour is asserted by its own device test (Cockpit, Accessibility, ConfirmationPress,
 * AnalyticsDashboard, DrivingModeSurface, ...). What this test asserts is that every step of the
 * tour was reachable — each wait has a bound and a named surface — and that every capture produced
 * a non-empty image. Screenshots are written to the app's `files/tour/` and pulled by the CI
 * script (`run-as`), which runs this class with the APKs left installed.
 */
@RunWith(AndroidJUnit4::class)
class ScreenTourDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val tourDir: File by lazy {
        File(instrumentation.targetContext.filesDir, "tour").apply {
            deleteRecursively()
            mkdirs()
        }
    }
    private val captured = mutableListOf<String>()

    private fun onActivity(block: (AuroCopilotActivity) -> Unit) {
        composeTestRule.activityRule.scenario.onActivity(block)
        composeTestRule.waitForIdle()
    }

    private fun capture(name: String) {
        composeTestRule.waitForIdle()
        // Let the last frame reach the display: the screenshot reads SurfaceFlinger, not Compose.
        Thread.sleep(SETTLE_MS)
        val bitmap: Bitmap? = instrumentation.uiAutomation.takeScreenshot()
        assertNotNull("screenshot '$name' returned no image", bitmap)
        val file = File(tourDir, "$name.png")
        FileOutputStream(file).use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("screenshot '$name' is empty", file.length() > 0)
        captured += name
        android.util.Log.i(TAG, "DEVICE_PROOF|TOUR|captured=$name|bytes=${file.length()}|${bitmap!!.width}x${bitmap.height}")
    }

    private fun awaitTag(tag: String) = composeTestRule.waitUntil(timeoutMillis = WAIT_MS) {
        composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitText(text: String) = composeTestRule.waitUntil(timeoutMillis = WAIT_MS) {
        composeTestRule.onAllNodesWithText(text, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
    }

    private fun mockGraph(confirmComfort: Boolean = false) = AuroCopilotGraph(
        adapter = MockVehicleAdapter(),
        modelScript = DemoSlmScripts.standard(),
        clock = { Instant.parse("2026-09-22T00:00:00Z") },
        policyConfiguration = if (confirmComfort) {
            PolicyConfiguration(confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT))
        } else {
            PolicyConfiguration()
        },
    )

    @Test(timeout = 600_000)
    fun `every shell surface renders and is captured`() {
        composeTestRule.awaitBindSettled()
        onActivity { it.installDrivingModeTestSeam(UxMode.PARKED) }
        awaitTag(CONVERSATION_LIST_TEST_TAG)
        capture("01-copilot-launch")

        onActivity { it.toggleMemoryExpanded() }
        capture("02-copilot-memory-settings")
        onActivity { it.toggleMemoryExpanded() }

        onActivity { it.toggleAnalyticsExpanded() }
        capture("03-copilot-analytics-dashboard")
        onActivity { it.toggleAnalyticsExpanded() }

        // A knowledge answer on the shell's own graph (the bound OKF bundle), with its sources.
        onActivity { it.submitUtterance(KNOWLEDGE_QUESTION) }
        awaitTag(TURN_SOURCES_TEST_TAG)
        capture("04-copilot-knowledge-answer")

        // A verified command on the mock vehicle rung (the image's CarService denies this dev app).
        onActivity { it.rebindGraphWith { mockGraph() } }
        composeTestRule.awaitBindSettled()
        onActivity { it.installDrivingModeTestSeam(UxMode.PARKED) }
        onActivity { it.submitUtterance(COMMAND) }
        awaitText(VERIFIED_PREFIX)
        capture("05-copilot-verified-command")

        // The §13.2 confirmation card; answered "no" afterwards so navigation is offered again.
        onActivity { it.rebindGraphWith { mockGraph(confirmComfort = true) } }
        composeTestRule.awaitBindSettled()
        onActivity { it.installDrivingModeTestSeam(UxMode.PARKED) }
        onActivity { it.submitUtterance(COMMAND) }
        awaitText(CONFIRM_PREFIX)
        capture("06-copilot-confirmation-pending")
        onActivity { it.answerConfirmation("no") }

        DESTINATIONS.forEachIndexed { index, destination ->
            onActivity { it.navigateTo(destination) }
            capture("%02d-%s".format(10 + index, destination.name.lowercase()))
        }

        onActivity { it.navigateTo(ShellDestination.COPILOT) }
        onActivity { it.toggleChromeLanguage() }
        capture("20-copilot-urdu-chrome")
        onActivity { it.toggleChromeLanguage() }

        onActivity { it.installMicTestSeam(MicPermissionState.PERMANENTLY_DENIED, MicActionRecorder()) }
        awaitText(MIC_BLOCKED)
        capture("21-copilot-mic-permission-card")

        onActivity { it.installDrivingModeTestSeam(UxMode.DRIVING) }
        capture("22-copilot-while-driving")

        android.util.Log.i(TAG, "DEVICE_PROOF|TOUR|done|count=${captured.size}")
        assertTrue("the tour captured ${captured.size} screens", captured.size == EXPECTED_CAPTURES)
    }

    private companion object {
        const val TAG = "AAOS_SCREEN_TOUR"
        const val SETTLE_MS = 1_500L
        const val WAIT_MS = 60_000L

        val DESTINATIONS = listOf(
            ShellDestination.HOME,
            ShellDestination.LIVE,
            ShellDestination.DIAGNOSTICS,
            ShellDestination.TRIPS,
            ShellDestination.SERVICE,
            ShellDestination.ACTIVITY,
            ShellDestination.DRIVERS,
            ShellDestination.SYSTEM,
        )

        /** 6 Copilot states + the 8 destinations + Urdu chrome, mic card and the driving lock. */
        val EXPECTED_CAPTURES = 6 + DESTINATIONS.size + 3

        const val KNOWLEDGE_QUESTION = "how is idle time calculated"
        const val COMMAND = "set the temperature to 24"

        /** Rendered wording, duplicated on the rung-22 convention: the tour fails if it changes. */
        const val VERIFIED_PREFIX = "Done — "
        const val CONFIRM_PREFIX = "Confirm: "
        const val MIC_BLOCKED = "MIC — microphone blocked in system settings"
    }
}
