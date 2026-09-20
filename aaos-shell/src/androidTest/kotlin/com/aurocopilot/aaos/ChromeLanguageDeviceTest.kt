package com.aurocopilot.aaos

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
    fun `the chrome language toggle re-renders the chrome in urdu`() {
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
     */
    @Test(timeout = 90_000)
    fun `an urdu script reply renders right to left under english chrome`() {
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
            composeTestRule.onAllNodesWithText(UR_SCRIPT_REPLY_MARKER, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        val reply = composeTestRule
            .onAllNodesWithText(UR_SCRIPT_REPLY_MARKER, substring = true)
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

        /** The register-adaptive reply's Urdu prefix — enough to identify the reply node. */
        const val UR_SCRIPT_REPLY_MARKER = "ہو گیا"
    }
}
