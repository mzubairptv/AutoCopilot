package com.aurocopilot.aaos

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.InMemoryChromeLanguageStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P2 (ADR-049): the bilingual chrome and the two INDEPENDENT reading directions, on a device.
 *
 * ## What is being proved, and why these two tests
 *
 * The chrome language and a turn's register are separate questions, and the defect this rung
 * removes lived in the second one: `Language.UR_SCRIPT` existed while the conversation cards
 * rendered it left-to-right. A test that only proved "the toggle changes the buttons" would miss
 * that entirely, so there are two:
 *
 *  1. the toggle re-renders the chrome in the other language, through the same store the
 *     production path reads (the seam installs a STORE, not a value, so a store that failed to
 *     persist or a read that ignored what was written fails the test rather than being bypassed);
 *  2. an Urdu-script REPLY renders right-to-left while the chrome stays English — asserted on the
 *     rendered node's LAYOUT direction, which is the actual consequence, not a proxy for it.
 *
 * ## The honest limit
 *
 * These are instrumented tests: they need an emulator, and this host's memory budget is the
 * standing constraint (rung 27's record). They are compiled and committed here; whether they RAN
 * is stated in the ADR rather than implied by a green file. A test that has not run is not
 * evidence, and this comment says so on purpose.
 */
@RunWith(AndroidJUnit4::class)
class ChromeLanguageDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    /**
     * The toggle renders the other language's chrome.
     *
     * An in-memory store is installed FIRST so the toggle's write cannot leak into the device's
     * real preferences and change what a later run of this suite starts from — a test that
     * mutates shared state it does not own is how a suite becomes order-dependent.
     */
    @Test(timeout = 60_000)
    fun `the_chrome_language_toggle_re-renders_the_chrome_in_urdu`() {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.installChromeLanguageStore(InMemoryChromeLanguageStore(ChromeLanguage.EN))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(EN_MIC).assertExists()

        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.toggleChromeLanguage()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(UR_MIC).assertExists()
        android.util.Log.i(TAG, "DEVICE_PROOF|CHROME_LANGUAGE|toggle|label=$UR_MIC")
    }

    /**
     * An Urdu-script reply renders RTL under English chrome — the independence, and the actual
     * defect.
     *
     * The turn is driven through `submitUtterance` — the exact entry the Send control calls (the
     * rung-22 discipline: no test presses a button) — with the utterance the demo script maps to a
     * `UR_SCRIPT` reply.
     *
     * **P3 (ADR-050) changed what this waits on, and the reason is the same one the layout guard
     * records.** The original wait was on `"ہو گیا"` — the UR_SCRIPT success prefix — but a success
     * prefix requires a VERIFIED outcome, and this image's real CarService does not grant this dev
     * shell the access a `SET` needs. So the wait could never be satisfied here, whatever the
     * layout did. It now waits on the UTTERANCE (always rendered) and resolves the reply through
     * [TURN_REPLY_TEST_TAG], which makes the assertion about how text LAYS OUT rather than about
     * which reply family the image happens to produce. The direction claim is unchanged; only the
     * handle is.
     */
    @Test(timeout = 90_000)
    fun `an_urdu_script_reply_renders_right_to_left_under_english_chrome`() {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.installChromeLanguageStore(InMemoryChromeLanguageStore(ChromeLanguage.EN))
        }
        composeTestRule.waitForIdle()
        // The chrome is English, and it must STAY English: a reply must not re-label the interface.
        composeTestRule.onNodeWithText(EN_MIC).assertExists()

        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.submitUtterance(UR_SCRIPT_UTTERANCE)
        }

        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithText(UR_SCRIPT_UTTERANCE, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithTag(TURN_REPLY_TEST_TAG)
                .fetchSemanticsNodes().isNotEmpty()
        }

        val reply = composeTestRule
            .onAllNodesWithTag(TURN_REPLY_TEST_TAG)
            .fetchSemanticsNodes()
            .first()

        assertEquals(
            "an Urdu-script reply must lay out right-to-left even under English chrome",
            LayoutDirection.Rtl,
            reply.layoutInfo.layoutDirection,
        )
        // ...and the chrome is still English, which is what makes the two directions independent
        // rather than one following the other.
        composeTestRule.onNodeWithText(EN_MIC).assertExists()
        android.util.Log.i(
            TAG,
            "DEVICE_PROOF|TURN_DIRECTION|ur_script_under_en_chrome|layoutDirection=RTL",
        )
    }

    private companion object {
        const val TAG = "AAOS_CHROME_LANGUAGE_PROOF"

        /** The rendered mic control in each chrome language (the rung-22 duplicate-what-renders rule). */
        const val EN_MIC = "Mic"
        const val UR_MIC = "مائیک"

        /** A `UR_SCRIPT` command the demo script maps to a `UR_SCRIPT` reply (DemoSlmScripts). */
        const val UR_SCRIPT_UTTERANCE = "درجہ حرارت 22 ڈگری کر دو"
    }
}
