package com.aurocopilot.aaos

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.domain.UxMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Port-ladder rung 2 (ADR-064): the surface lock and its badge, asserted on the RENDERED tree.
 *
 * ## What this proves, and the half it deliberately does not
 *
 * The mode → surface mapping is proved **exhaustively on the JVM**
 * (`DrivingSurfaceLockTest`, `DrivingModeLabelTest`). What a device adds is the fact those tests
 * cannot witness: that the locked controls are actually ABSENT from the composed tree, that the mic
 * survives the lock, and that the badge's spoken description is attached to the node that renders
 * it. A `labelText(...)` computed and dropped on the floor passes every JVM assertion and leaves
 * the surface exactly as inaccessible as before — the P3 (ADR-050) lesson, applied to the mode.
 *
 * The mode is forced through [AuroCopilotActivity.installDrivingModeTestSeam] rather than
 * stimulated with gear injection, and that is stated rather than glossed: this host's AVD is
 * `ro.build.type=user`, where `cmd car_service inject-vhal-event` is `SecurityException`-gated
 * (measured in ADR-062, re-attempted by `DrivingStateDeviceTest` which skips with the probe's
 * output). Forcing the mode therefore does NOT prove the platform transition — nothing here should
 * be read as that. It proves the rendering contract for each of the three modes the port can
 * report, which is what this rung's own scope is.
 *
 * ## The load-bearing case is UNKNOWN
 *
 * `UNKNOWN` locks exactly like `DRIVING` (spec §12, ADR-064 D2). If the surface ever rendered it as
 * an unlocked car — the aaos-monitor `uxm?.let {}` defect translated one layer up — a driver whose
 * platform answer was missing would be offered the text input while moving. That is the assertion
 * worth the device time.
 *
 * No test name here contains a comma: a comma in a backticked name compiles to the JVM and then
 * fails DEXING (ADR-050 D6).
 */
@RunWith(AndroidJUnit4::class)
class DrivingModeSurfaceDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    /**
     * P4 (ADR-051): poll for the first composition rather than trusting `waitForIdle` — on a fresh
     * emulator this class can run before the semantics tree is attached, the one recorded flake.
     */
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

    @Test(timeout = 60_000)
    fun `DRIVING_hides_the_text_input_and_the_memory_control_and_keeps_the_mic`() {
        waitUntilFirstComposition()
        forceMode(UxMode.DRIVING)

        // The badge states the mode — and its wording is what explains the missing input (the
        // refuted second draft's separate notice line cost the confirmation state 24dp).
        composeTestRule.onNodeWithText(MODE_DRIVING).assertExists()

        // BOTH halves of the text input are absent — a field without its Send control (or the
        // reverse) would be a half-removed affordance the driver cannot use.
        composeTestRule.onNodeWithText(INPUT_HINT).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(A11Y_SEND).assertDoesNotExist()
        composeTestRule.onNodeWithTag(MORE_CONTROLS_TEST_TAG).assertDoesNotExist()

        // Voice is the driving-appropriate input and must survive the lock.
        composeTestRule.onNodeWithContentDescription(A11Y_MIC).assertExists()

        // The §20 settings surface is not offered while moving...
        composeTestRule.onNodeWithContentDescription(A11Y_MEMORY_SHOW).assertDoesNotExist()

        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|DRIVING_MODE|mode=DRIVING|input=absent|send=absent|mic=present" +
                "|memory_control=absent",
        )
    }

    @Test(timeout = 60_000)
    fun `PARKED_offers_the_whole_surface`() {
        waitUntilFirstComposition()
        forceMode(UxMode.PARKED)

        composeTestRule.onNodeWithText(MODE_PARKED).assertExists()
        // Both halves of the input are back.
        composeTestRule.onNodeWithText(INPUT_HINT).assertExists()
        composeTestRule.onNodeWithContentDescription(A11Y_SEND).assertExists()
        // ADR-166: Memory is behind "More" on every window.
        composeTestRule.openMoreControls()
        composeTestRule.onNodeWithContentDescription(A11Y_MEMORY_SHOW).assertExists()

        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|DRIVING_MODE|mode=PARKED|input=present|send=present" +
                "|memory_control=present",
        )
    }

    @Test(timeout = 60_000)
    fun `UNKNOWN_is_locked_exactly_like_driving_-_never_an_unlocked_car`() {
        waitUntilFirstComposition()
        forceMode(UxMode.UNKNOWN)

        // The fail-closed assertion: an unmeasured mode must not present as parked. The badge says
        // so in its own words, and the input is gone.
        composeTestRule.onNodeWithText(MODE_UNKNOWN).assertExists()
        composeTestRule.onNodeWithText(INPUT_HINT).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(A11Y_SEND).assertDoesNotExist()
        composeTestRule.onNodeWithTag(MORE_CONTROLS_TEST_TAG).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(A11Y_MIC).assertExists()

        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|DRIVING_MODE|mode=UNKNOWN|input=absent|treated_as=DRIVING",
        )
    }

    /**
     * The spoken surface, on the node that renders it.
     *
     * This is the half no JVM test can reach: `drivingModeStateDescription` returning the right
     * resource proves the MAPPING, and only the semantics tree proves the ATTACHMENT.
     */
    @Test(timeout = 60_000)
    fun `the_badge_carries_its_spoken_mode_description`() {
        waitUntilFirstComposition()

        forceMode(UxMode.UNKNOWN)
        composeTestRule.onNodeWithText(MODE_UNKNOWN).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, A11Y_MODE_UNKNOWN),
        )

        forceMode(UxMode.PARKED)
        composeTestRule.onNodeWithText(MODE_PARKED).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, A11Y_MODE_PARKED),
        )

        android.util.Log.i(TAG, "DEVICE_PROOF|DRIVING_MODE|a11y|descriptions=attached")
    }

    private companion object {
        const val TAG = "AAOS_DRIVING_MODE_PROOF"

        /**
         * Rendered wording, duplicated on the rung-22 convention (the layout guard's precedent):
         * these constants are what makes the proof fail when the surface's words change, rather
         * than passing against whatever is on screen.
         */
        const val MODE_DRIVING = "Driving. Typing is locked, use the mic."
        const val MODE_PARKED = "Parked"
        const val MODE_UNKNOWN = "Driving state unknown. Typing is locked."
        const val INPUT_HINT = "Ask the car…"
        const val A11Y_SEND = "Send the request"
        const val A11Y_MIC = "Start a voice conversation" // ADR-105: the default VOICE mode's Mic
        const val A11Y_MEMORY_SHOW = "Show memory settings"
        const val A11Y_MODE_UNKNOWN =
            "Driving mode: unknown, treated as driving. Text input is unavailable; voice input still works."
        const val A11Y_MODE_PARKED = "Driving mode: parked. All controls are available."
    }
}
