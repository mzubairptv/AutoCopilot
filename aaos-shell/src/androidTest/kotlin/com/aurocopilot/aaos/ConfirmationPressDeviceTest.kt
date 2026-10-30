package com.aurocopilot.aaos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 27 (ADR-036 D3 discharge of ADR-038 D4's route): the §13.2 accept/deny press proof.
 *
 * The rung-22 record stated the gap plainly: "the accept/deny path needs a confirmation-gated
 * command, which the shell's default policy does not produce, so pressing those buttons on-device
 * stays deferred to rung 27." This file discharges it. The shell rebinds over an injected graph
 * whose policy gates COMFORT commands (the same seam the §13.2 tests use), and the test drives:
 *
 *  - the turn entry the Send control calls ([AuroCopilotActivity.submitUtterance]);
 *  - the answer entries the Yes/No controls call ([AuroCopilotActivity.answerConfirmation]),
 *   with the WORD ("yes"/"no") — never a verdict object — so the answer travels the same
 *   closed-set classifier, replay protection and consume-once registry a typed answer uses.
 *
 * Assertions are on the RENDERED tree: the CONFIRMATION REQUIRED badge, the prompt, and the
 * badge/affordance state after the answer. What a confirmed loop must close with — a
 * verification, not an acknowledgement — is asserted as the VERIFIED badge wording.
 */
@RunWith(AndroidJUnit4::class)
class ConfirmationPressDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    private fun rebindConfirmationGatedGraph() {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.rebindGraphWith {
                AuroCopilotGraph(
                    adapter = MockVehicleAdapter(),
                    modelScript = DemoSlmScripts.standard(),
                    clock = { Instant.parse("2026-09-22T00:00:00Z") },
                    // The one seam the §13.2 tests use: COMFORT commands now ask first.
                    policyConfiguration = PolicyConfiguration(
                        confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
                    ),
                )
            }
        }
    }

    private fun submit(text: String) {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.submitUtterance(text)
        }
    }

    private fun answer(word: String) {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.answerConfirmation(word)
        }
    }

    private fun awaitConfirmationPrompt() {
        composeTestRule.waitUntil(timeoutMillis = 30_000) {
            composeTestRule.onAllNodesWithText("Confirm: ", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test(timeout = 180_000)
    fun `answering yes re-drives the chain to a verified result on the rendered surface`() {
        rebindConfirmationGatedGraph()
        submit(SCRIPTED_COMMAND)

        awaitConfirmationPrompt()
        composeTestRule.onNodeWithText(BADGE_CONFIRMATION).assertExists()
        composeTestRule.onRoot().printToLog(LOG_TAG)

        answer(YES)
        composeTestRule.waitUntil(timeoutMillis = 30_000) {
            composeTestRule.onAllNodesWithText(BADGE_VERIFIED_PREFIX, substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        // The affordance is GONE: the token was consumed, not held.
        assertTrue(
            "the confirmation affordance must disappear once the token is consumed",
            composeTestRule.onAllNodesWithText("Confirm: ", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        // The answer is a turn like any other, rendered in the conversation — and rendered
        // VISIBLY. This assertion is the one rung 27's first device run failed: the shell held
        // the turn (its state read `conversationSize=2`) but the list viewport had collapsed to
        // ZERO height under the fixed chrome, so the card was never composed. The fix is on the
        // surface (ADR-046 D2); the proof is now the stronger pair — the turn must compose AND
        // be displayed on the driver-facing screen.
        //
        // Resolved by TAG, with the count waited on to pin the turn it is about. The previous form
        // waited on `"yes"` as a substring, which is satisfied by the utterance card, by the
        // confirmation prose, and by the reply — so it could go green while the card it meant to
        // prove was absent. The answer is the SECOND turn, so the assertion is on the second
        // utterance node — and it is made through the matcher API (`assertIsDisplayed`) rather
        // than by indexing a node list, because a `LazyColumn` composes only what it needs and the
        // list's node order is not a contract this test should depend on.
        composeTestRule.waitUntil(timeoutMillis = 30_000) {
            composeTestRule.onAllNodesWithTag(TURN_UTTERANCE_TEST_TAG).fetchSemanticsNodes().size >= 2
        }
        composeTestRule.onAllNodesWithTag(TURN_UTTERANCE_TEST_TAG)[1].assertIsDisplayed()
        composeTestRule.onRoot().printToLog(LOG_TAG)
        android.util.Log.i(TAG, "DEVICE_PROOF|CONFIRM_PRESS|accept|badge=$BADGE_VERIFIED_PREFIX")
    }

    @Test(timeout = 180_000)
    fun `answering no acknowledges and executes nothing on the rendered surface`() {
        rebindConfirmationGatedGraph()
        submit(SCRIPTED_COMMAND)

        awaitConfirmationPrompt()
        answer(NO)
        composeTestRule.waitUntil(timeoutMillis = 30_000) {
            composeTestRule.onAllNodesWithText("Confirm: ", substring = true).fetchSemanticsNodes().isEmpty()
        }
        // Nothing was executed: the badge is back to the no-command state, and no VERIFIED
        // wording exists anywhere on the surface. A denial that executed would be a §13.2 break.
        composeTestRule.onNodeWithText(BADGE_NO_COMMAND).assertExists()
        assertTrue(
            "a denied confirmation must not reach the executor",
            composeTestRule.onAllNodesWithText(BADGE_VERIFIED_PREFIX, substring = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        composeTestRule.onRoot().printToLog(LOG_TAG)
        android.util.Log.i(TAG, "DEVICE_PROOF|CONFIRM_PRESS|deny|badge=$BADGE_NO_COMMAND")
    }

    private companion object {
        const val LOG_TAG = "AAOS_CONFIRM_DEVICE_PROOF"
        const val TAG = "AAOS_CONFIRM_DEVICE_PROOF"

        /** Present in the shell's bound script, and a COMFORT-class command. */
        const val SCRIPTED_COMMAND = "set the temperature to 24"

        /** The rendered wording, duplicated from the composable on purpose (rung-22 convention). */
        const val BADGE_CONFIRMATION = "CONFIRMATION REQUIRED"
        // ADR-113 (U1): was "VERIFIED —"; the MATCHED badge now reads "Confirmed by the car: 24 °C".
        const val BADGE_VERIFIED_PREFIX = "Confirmed by the car:"
        const val BADGE_NO_COMMAND = "no command yet"
        const val YES = "yes"
        const val NO = "no"
    }
}
