package com.aurocopilot.aaos

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.ui.analytics.DataStatus
import com.aurocopilot.ui.analytics.LIVE_SURFACE_TEST_TAG
import com.aurocopilot.ui.analytics.dataStatusTestTag
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-135 (ACR-H3) device proofs for the INFO_ONLY build — written without a device; RUN on an API 29
 * emulator (`system-images;android-29;default;x86` or `google_apis`) or the head unit, with the APK built
 * as `-Paaos.vehicleSource=INFO_ONLY`. Skipped (assumption) on every other build.
 *
 * The driving mode is UNKNOWN on INFO_ONLY (there is no source), which locks text input and the rail. The
 * PARKED cases force the mode through the shell's existing TEST seam, exactly as CockpitDeviceTest does —
 * they prove what the surfaces show, NOT that a real unit would ever leave UNKNOWN (it does not, today).
 */
@RunWith(AndroidJUnit4::class)
// ADR-135: built only into an INFO_ONLY build's device-test APK, from its own source folder. Its minSdk is 29, and DEX before
// format 040 (API 30) cannot hold a space in a class or method name, so these names use underscores. The
// shared device tests keep their spaced names and are not built for INFO_ONLY (see aaos-shell/build.gradle.kts).
class InfoOnlyDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    @Before
    fun onlyOnInfoOnlyBuilds() {
        assumeTrue("INFO_ONLY build only", BuildConfig.VEHICLE_SOURCE == "INFO_ONLY")
    }

    private fun forceMode(mode: com.aurocopilot.domain.UxMode) {
        composeTestRule.activityRule.scenario.onActivity { it.installDrivingModeTestSeam(mode) }
        composeTestRule.waitForIdle()
    }

    @Test(timeout = 120_000)
    fun `launch_binds_with_no_vehicle_and_states_INFO_ONLY_-_never_simulated`() {
        composeTestRule.awaitBindSettled()
        composeTestRule.onNodeWithTag(INFO_ONLY_CHIP_TEST_TAG).assertIsDisplayed()
        composeTestRule.onAllNodesWithTag(SIMULATED_DATA_CHIP_TEST_TAG).assertCountEquals(0)
        composeTestRule.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).assertIsDisplayed()
    }

    @Test(timeout = 120_000)
    fun `with_no_driving-state_source_the_surface_stays_locked_-_the_rail_is_not_offered`() {
        // The PRODUCTION INFO_ONLY posture: no bench mode, no seam. UNKNOWN is restrictive (ADR-062/063/064).
        assumeTrue("non-bench INFO_ONLY build only", !BuildConfig.BENCH_MODE)
        composeTestRule.awaitBindSettled()
        composeTestRule.onAllNodesWithTag(NAV_RAIL_TEST_TAG).assertCountEquals(0)
        composeTestRule.onAllNodesWithTag(BENCH_MODE_BANNER_TEST_TAG).assertCountEquals(0)
    }

    // ---- ADR-136 (ACR-H4): bench test mode, run on a build made with -Paaos.benchMode=true ----------

    @Test(timeout = 120_000)
    fun `bench_mode_-_the_warning_is_up_and_the_rail_is_offered_and_nothing_says_parked`() {
        assumeTrue("bench INFO_ONLY build only", BuildConfig.BENCH_MODE)
        composeTestRule.awaitBindSettled()
        // No seam: the real observed mode stays UNKNOWN; only the shell's gate opens.
        composeTestRule.onNodeWithTag(BENCH_MODE_BANNER_TEST_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithTag(NAV_RAIL_TEST_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithTag(INFO_ONLY_CHIP_TEST_TAG).assertIsDisplayed()
        composeTestRule.onAllNodesWithText("PARKED", substring = false).assertCountEquals(0)
    }

    @Test(timeout = 180_000)
    fun `bench_mode_-_the_System_status_still_reports_the_driving_state_as_unknown`() {
        assumeTrue("bench INFO_ONLY build only", BuildConfig.BENCH_MODE)
        composeTestRule.awaitBindSettled()
        composeTestRule.activityRule.scenario.onActivity { it.navigateTo(ShellDestination.SYSTEM) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(SYSTEM_STATUS_TEST_TAG).assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Driving state: unknown — BENCH TEST MODE", substring = true).fetchSemanticsNodes()
            .let { check(it.isNotEmpty()) { "the observed UNKNOWN must still be reported on the System surface" } }
        composeTestRule.onAllNodesWithText("PARKED", substring = false).assertCountEquals(0)
        composeTestRule.onNodeWithTag(BENCH_MODE_BANNER_TEST_TAG).assertIsDisplayed()
    }

    @Test(timeout = 180_000)
    fun `parked_-_the_live_surface_shows_no_live_and_no_simulated_value`() {
        composeTestRule.awaitBindSettled()
        forceMode(com.aurocopilot.domain.UxMode.PARKED)
        composeTestRule.activityRule.scenario.onActivity { it.navigateTo(ShellDestination.LIVE) }
        composeTestRule.waitUntil(timeoutMillis = 30_000) {
            composeTestRule.onAllNodesWithTag(LIVE_SURFACE_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onAllNodesWithTag(dataStatusTestTag(DataStatus.LIVE)).assertCountEquals(0)
        composeTestRule.onAllNodesWithTag(dataStatusTestTag(DataStatus.SIMULATED)).assertCountEquals(0)
        composeTestRule.onAllNodesWithTag(SIMULATED_DATA_CHIP_TEST_TAG).assertCountEquals(0)
    }

    @Test(timeout = 180_000)
    fun `a_typed_climate_command_is_refused_plainly_and_changes_nothing`() {
        composeTestRule.awaitBindSettled()
        composeTestRule.activityRule.scenario.onActivity { it.submitUtterance("set the temperature to 22") }
        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithText("nothing was changed", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onAllNodesWithText("isn't connected to the car's data", substring = true).fetchSemanticsNodes()
            .let { check(it.isNotEmpty()) { "the INFO_ONLY refusal wording is missing" } }
        // The verified-success prefix ("Done — …") must never appear for a car that is not there.
        composeTestRule.onAllNodesWithText("Done —", substring = true).assertCountEquals(0)
    }

    /** ADR-135 D4.3: below Android 13 a mic press asks for no permission, records nothing, and says so. */
    @Test(timeout = 120_000)
    fun `below_Android_13_a_mic_press_states_voice_is_unavailable_and_never_asks_for_the_microphone`() {
        assumeTrue("Android 12L or older only", android.os.Build.VERSION.SDK_INT < 33)
        composeTestRule.awaitBindSettled()
        // The ADR-048 seam counts every request / settings launch the gate would make (and suppresses them).
        val recorder = MicActionRecorder()
        for (state in listOf(MicPermissionState.NOT_YET_ASKED, MicPermissionState.DENIABLE, MicPermissionState.GRANTED)) {
            composeTestRule.activityRule.scenario.onActivity {
                it.installMicTestSeam(state, recorder)
                it.onMicPressed()
            }
            composeTestRule.waitForIdle()
            composeTestRule.onAllNodesWithText("voice input is not available on this device", substring = true).fetchSemanticsNodes()
                .let { check(it.isNotEmpty()) { "$state: the voice-unavailable line is missing" } }
        }
        check(recorder.requestLaunches == 0) { "a microphone permission request was launched ${recorder.requestLaunches}x" }
        check(recorder.settingsLaunches == 0) { "the settings screen was opened ${recorder.settingsLaunches}x" }
        // GRANTED reached the capture branch's guard, not a capture: nothing is in flight.
        composeTestRule.onAllNodesWithText("Listening", substring = true).assertCountEquals(0)
    }

    @Test(timeout = 180_000)
    fun `a_knowledge_question_is_answered_offline_with_a_source`() {
        composeTestRule.awaitBindSettled()
        composeTestRule.activityRule.scenario.onActivity { it.submitUtterance("how is idle time calculated") }
        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithTag(TURN_SOURCES_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(TURN_SOURCES_TEST_TAG).assertIsDisplayed()
    }
}
