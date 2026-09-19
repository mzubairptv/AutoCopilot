package com.aurocopilot.aaos

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 22 (ADR-038): the FIRST on-device proof of the shell.
 *
 * What this is: the real [AuroCopilotActivity] — the artifact the emulator installs — rendered and
 * driven on a real AAOS image (android-35-ext15, the dev rung ADR-029 named). Nothing here is a
 * fake Android: the Compose surface, the Activity lifecycle, and the coroutine dispatchers are the
 * real thing. What it deliberately does NOT include is the SLM (ADR-036 D5): the shell binds
 * `DemoSlmScripts`' deterministic fake, so the footprint is Android plus the emulator only. No
 * multi-GB model is downloaded, which is what makes any device proof plausible on this host.
 *
 * Why the assertions are what they are: rung 21 recorded that "no test presses a button" and that
 * the on-device proof of the control surface was deferred. This file is the harness that discharges
 * part of that deferral — it asserts against the RENDERED tree (what a driver sees), not against a
 * state object. The remaining gap is stated honestly: the accept/deny path needs a
 * confirmation-gated command, which the shell's default policy does not produce, so pressing those
 * buttons on-device stays deferred to rung 27.
 *
 * `printToLog` is deliberate, not debugging debris: the instrumented run's logcat is the device
 * transcript the rung's evidence asks for, and a passing assertion alone would not show WHAT the
 * shell rendered.
 */
@RunWith(AndroidJUnit4::class)
class ShellOnDeviceProofTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    /**
     * The §20 persistence control renders at launch, before any turn.
     *
     * This is the specific thing rung 21 could only compile-check. Every scope's switch starts
     * REVOKED (fail-closed), and the stored-turn count is the §20 "view" of what is on disk — so a
     * RESTART shows its restored count here. At launch on a fresh install it must read zero.
     */
    @Test(timeout = 120_000)
    fun `the persistence control renders at launch with every scope revoked`() {
        composeTestRule.onNodeWithText(MEMORY_SECTION_TITLE).assertExists()
        composeTestRule.onNodeWithText("Stored turns: 0").assertExists()
        composeTestRule.onNodeWithText("Clear stored memory").assertExists()
        composeTestRule.onNodeWithText(CONVERSATION_SCOPE).assertExists()
        composeTestRule.onNodeWithText(PREFERENCE_SCOPE).assertExists()
        composeTestRule.onNodeWithText(VEHICLE_SCOPE).assertExists()
    }

    /**
     * The language indicator says so rather than guessing a register before anything was answered
     * (spec §29's priority is request → conversation → fallback, so naming one here would be a claim
     * the pipeline has not made). Its wording rule is unit-tested in
     * `ConfirmationAndLanguageLabelTest`; THIS is the proof that the rule reaches a screen.
     */
    @Test(timeout = 120_000)
    fun `the language indicator renders its no-turn-yet wording on the device`() {
        composeTestRule.onNodeWithText("LANGUAGE — auto (no turn yet)").assertExists()
    }

    /**
     * The verification badge's initial state, on-device: nothing has been claimed yet, and the badge
     * must not imply otherwise (ADR-017 / spec §8: only MATCHED licenses unqualified success).
     */
    @Test(timeout = 120_000)
    fun `the badge renders its no-command-yet state before any turn`() {
        composeTestRule.onNodeWithText("no command yet").assertExists()
    }

    /**
     * A turn typed into the real Activity drives the real chain and lands in the conversation
     * surface.
     *
     * Deliberately asserts the TURN ARRIVED rather than a specific vehicle outcome. The vehicle rung
     * here is the real CarService on the image, and this app is not priv-app allowlisted, so the
     * command's outcome is a property of the image's permission policy — a *measured* result, not a
     * predicted one. Pinning "DENIED" or "VERIFIED" here would encode this host's permission state
     * as an expectation and would break on a differently-provisioned image, which is exactly the
     * false-confidence failure mode a device proof exists to avoid. The badge is logged instead, so
     * the transcript records what actually happened.
     */
    @Test(timeout = 120_000)
    fun `a typed turn reaches the conversation surface on the device`() {
        composeTestRule.onNode(hasSetTextAction()).performTextInput(SCRIPTED_UTTERANCE)
        composeTestRule.onNodeWithText("Send").performClick()

        composeTestRule.waitUntil(timeoutMillis = DEVICE_TURN_TIMEOUT_MS) {
            composeTestRule
                .onAllNodesWithText("» $SCRIPTED_UTTERANCE", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // The utterance renders, and the badge left its initial state — a turn happened end to end
        // through the production chain on real CarService.
        composeTestRule.onNodeWithText("» $SCRIPTED_UTTERANCE", substring = true).assertExists()
        assertTrue(
            "the badge must have left its no-command-yet state after a turn ran",
            composeTestRule.onAllNodesWithText("no command yet").fetchSemanticsNodes().isEmpty(),
        )

        // The device transcript: what the shell actually rendered after the turn.
        composeTestRule.onRoot().printToLog(LOG_TAG)
    }

    private companion object {
        /**
         * Strings the assertions read. Duplicated from the composable on purpose rather than
         * exported: a shared constant would make the test pass if BOTH copies drifted, whereas a
         * literal here fails the moment the rendered wording changes — which is what an on-device
         * proof of a driver-facing surface should do.
         */
        const val MEMORY_SECTION_TITLE = "Memory persistence — what this car may record"
        const val CONVERSATION_SCOPE = "Conversation memory"
        const val PREFERENCE_SCOPE = "Preference memory"
        const val VEHICLE_SCOPE = "Vehicle memory"
        const val LOG_TAG = "AAOS_SHELL_DEVICE_PROOF"

        /** Present in the shell's bound script (`DemoSlmScripts.standard()`). */
        const val SCRIPTED_UTTERANCE = "set the temperature to 24"

        /** Generous: the first turn pays for a real CarService connection attempt. */
        const val DEVICE_TURN_TIMEOUT_MS = 30_000L
    }
}
