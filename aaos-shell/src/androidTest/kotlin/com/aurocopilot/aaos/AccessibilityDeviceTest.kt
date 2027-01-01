package com.aurocopilot.aaos

import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P3 (ADR-050): the accessibility metadata, asserted on the rendered SEMANTICS tree.
 *
 * ## Why this is a device test and not a JVM one
 *
 * `VerificationStateDescriptionTest` proves the label MAPPING — that `CLOSE_MATCH` resolves from
 * the caveat resource, that every §20 scope has its own action phrase. That is necessary and it is
 * not sufficient: none of it establishes that a `contentDescription` was ever ATTACHED to a node.
 * A `labelText(...)` computed and then dropped on the floor compiles, passes every JVM assertion,
 * and leaves the surface exactly as inaccessible as it was — which was the state of this shell
 * before this rung. The only thing that witnesses the attachment is the semantics tree, and that
 * exists on a device.
 *
 * ## The two rules pinned here
 *
 *  1. **The spoken label is the ACTION, not the visible word.** The Mic control renders "Mic" and
 *     is announced as "Start a voice conversation" (ADR-105; "Start voice input" in Text mode) — so a screen-reader user hears what pressing it DOES.
 *     The test asserts both halves, including that the control is NOT announced as "Mic": asserting
 *     only the presence of the action phrase would pass even if the visible word were also
 *     announced beside it.
 *  2. **A §20 switch is not an unlabelled toggle.** Compose's `Switch` carries no label of its
 *     own, and the visible name beside it is a sibling that nothing associates with the control —
 *     so before this rung a screen reader announced four identical unlabelled switches and the
 *     driver had to guess which scope they were about to grant. Each scope is now findable by the
 *     action it performs.
 *
 * These are asserted at LAUNCH, deliberately: the launch state is deterministic (no turn has run),
 * and it is the state in which every §20 control is present on screen.
 *
 * ## The honest limit
 *
 * These are instrumented tests. They need an emulator and this host's memory budget, and whether
 * they RAN is stated in the ADR rather than implied by the file's existence — the same caveat
 * [ChromeLanguageDeviceTest] and [LayoutRegressionDeviceTest] carry. They also assert the
 * semantics tree, not a screen reader's utterance: they prove the label reaches the node, not how
 * TalkBack chooses to speak it.
 *
 * NOTE: no test name here contains a comma. A comma in a backticked method name compiles to the
 * JVM and then fails DEXING ("cannot be represented in dex format"), which is how this rung's
 * first layout-guard name was rejected.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    /**
     * Rule 1 — the Mic control is announced by its action.
     *
     * The negative half is the load-bearing one: if the visible "Mic" were still announced, a
     * driver would hear the control's NAME and not its effect, which is the whole reason the
     * spoken label is a separate resource rather than the button's text.
     */
    @Test(timeout = 60_000)
    fun `the_mic_control_is_announced_by_its_action_and_not_by_its_visible_word`() {
        // P4 (ADR-051): the cold-first-boot race — on a fresh emulator this class runs first
        // and `waitForIdle` has returned before the first composition has attached its
        // semantics. Poll like the waitUntil-based siblings instead of asserting directly.
        waitUntilFirstComposition()

        composeTestRule.onNodeWithContentDescription(A11Y_MIC).assertExists()
        composeTestRule.onNodeWithContentDescription(VISIBLE_MIC).assertDoesNotExist()

        android.util.Log.i(TAG, "DEVICE_PROOF|A11Y|mic|description=$A11Y_MIC")
    }

    /**
     * Rule 2 — every §20 switch carries the scope's action.
     *
     * Every scope in [com.aurocopilot.memory.MemoryStoreId] that this shell WIRES is asserted, so a
     * switch added later without a description fails here rather than reaching a driver as an
     * unlabelled toggle. The checkpoint scope is deliberately absent from the surface (ADR-035 D7:
     * nothing consumes a checkpoint), which is why it is asserted absent.
     *
     * The card is opened FIRST, through the same entry its control calls, because P3 collapsed it:
     * the switches are not on screen at launch, and a test that asserted them there would be
     * asserting a surface the driver does not have. Opening it is also what proves the open/close
     * control itself works — the alternative (setting the flag directly) would leave the control
     * that a driver actually touches unexercised.
     */
    @Test(timeout = 120_000)
    fun `every_wired_memory_scope_switch_is_announced_by_its_action`() {
        waitUntilFirstComposition()
        // The Memory control is not rendered until the driving mode is first observed (UNKNOWN is
        // restrictive, ADR-064); the mic is. Waiting on the mic alone raced that observation (cloud
        // run 39968197384), so wait for the bind and for the control itself before asserting.
        composeTestRule.awaitBindSettled()
        // ADR-166: the control is an item of the "More" menu, which a parked car offers.
        composeTestRule.openMoreControls()
        composeTestRule.waitUntil(60_000) {
            composeTestRule.onAllNodesWithContentDescription(A11Y_MEMORY_SHOW).fetchSemanticsNodes().isNotEmpty()
        }
        // Collapsed at launch: the switches must NOT be reachable yet.
        composeTestRule.onNodeWithContentDescription(A11Y_SCOPE_CONVERSATION).assertDoesNotExist()
        // ...and the control that opens them says so.
        composeTestRule.onNodeWithContentDescription(A11Y_MEMORY_SHOW).assertExists()

        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.toggleMemoryExpanded()
        }
        // The re-composition must be observed, not assumed: poll until the control's
        // announcement flips (the same cold-boot discipline as the launch state).
        composeTestRule.waitUntil(60_000) {
            composeTestRule.onAllNodesWithContentDescription(A11Y_MEMORY_HIDE)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithContentDescription(A11Y_MEMORY_HIDE).assertExists()
        composeTestRule.onNodeWithContentDescription(A11Y_MEMORY_SHOW).assertDoesNotExist()

        composeTestRule.onNodeWithContentDescription(A11Y_SCOPE_CONVERSATION).assertExists()
        composeTestRule.onNodeWithContentDescription(A11Y_SCOPE_PREFERENCE).assertExists()
        composeTestRule.onNodeWithContentDescription(A11Y_SCOPE_VEHICLE).assertExists()
        // Nothing consumes an agentic checkpoint yet, so offering its switch would govern nothing.
        composeTestRule.onNodeWithContentDescription(A11Y_SCOPE_AGENTIC).assertDoesNotExist()

        android.util.Log.i(TAG, "DEVICE_PROOF|A11Y|memory_scopes|announced=3/3")
    }

    /**
     * P4 (ADR-051): the cold-first-boot poll — the first composition's semantics may not be
     * attached when `waitForIdle` returns on a freshly booted emulator, which is exactly the
     * one recorded flake. A bounded poll of ANY node makes the launch state deterministic
     * without changing what the tests assert.
     */
    private fun waitUntilFirstComposition() {
        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithContentDescription(A11Y_MIC)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val TAG = "AAOS_A11Y_PROOF"

        /** The spoken labels, duplicated from `values/strings.xml` on the rung-22 convention. */
        const val A11Y_MIC = "Start a voice conversation" // ADR-105: the default VOICE mode's Mic
        const val A11Y_MEMORY_SHOW = "Show memory settings"
        const val A11Y_MEMORY_HIDE = "Hide memory settings"
        const val A11Y_SCOPE_CONVERSATION = "Allow recording conversation memory"
        const val A11Y_SCOPE_PREFERENCE = "Allow recording preference memory"
        const val A11Y_SCOPE_VEHICLE = "Allow recording vehicle memory"
        const val A11Y_SCOPE_AGENTIC = "Allow recording agent checkpoints"

        /** The Mic control's VISIBLE word — which must NOT be what is announced. */
        const val VISIBLE_MIC = "Mic"
    }
}
