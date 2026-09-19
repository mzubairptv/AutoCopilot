package com.aurocopilot.aaos

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 27 (ADR-045 D4 discharge): the push-to-talk PRESS proof, on-device.
 *
 * Rung 25 built the capture port; ADR-045 wired the mic control; both deferred the device proof
 * to this rung. The shell now binds the `pushToTalkHeld` capture window, and this test drives
 * the EXACT entry the Mic control calls — `beginPushToTalk()`, never a button press (the
 * rung-22 discipline; a pressed button in a test would prove the test can click, not that the
 * seam works) — and asserts the RENDERED status line.
 *
 * ## The expected outcome, and why it IS the proof
 *
 * The emulator's virtual microphone delivers silence. So the honest expected outcome of a press
 * is the STATED no-speech result — "MIC — no speech detected" — which is the fail-closed posture
 * rendering correctly: the capture ran (30 s of silence, bounded by §19's transient rule), the
 * VAD found no speech segment, and the seam stated that as a NORMAL outcome rather than an
 * error or a fabricated reply. A capture REFUSAL (no mic on the image) renders a different
 * stated label; the test fails in that case with the rendered label recorded, because "the
 * microphone was unavailable" and "the driver said nothing" must remain different facts.
 *
 * The second proof is the fail-closed posture when the window is NOT bound: "MIC — no
 * microphone bound" (ADR-045 D4), still true after the rung-27 binding exists.
 */
@RunWith(AndroidJUnit4::class)
class PushToTalkDeviceTest {

    /**
     * Rung 27 (ADR-046 D5): the permission the real capture path needs. The shell declares
     * RECORD_AUDIO but does not request it at runtime yet, so without this grant the bound press
     * would fail closed with an AudioCaptureException — the shell's missing request flow, not a
     * broken binding, and the two must not be confused in the evidence. Order 0: the grant is in
     * place before the activity rule launches anything.
     */
    @get:Rule(order = 0)
    val recordAudioPermission: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.RECORD_AUDIO)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    private fun rebindGraph(boundCaptureWindow: Boolean) {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.rebindGraphWith {
                AuroCopilotGraph(
                    adapter = MockVehicleAdapter(),
                    modelScript = DemoSlmScripts.standard(),
                    clock = { Instant.parse("2026-09-22T00:00:00Z") },
                    // The whole point of the injected graph: choose the capture window binding.
                    pushToTalkHeld = if (boundCaptureWindow) ({ true }) else null,
                )
            }
        }
    }

    private fun pressMic() {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.beginPushToTalk()
        }
    }

    /**
     * A press with the capture window bound: the real capture lifecycle runs against the
     * emulator's silent mic, and the surface states the outcome.
     *
     * Generous timeout: the press runs the capture's §19 bound (30 s of silence) before the VAD
     * verdict arrives — the press is modelled as held, so the wait is the bound, not a hang.
     */
    @Test(timeout = 180_000)
    fun `a mic press with the capture window bound states the no-speech outcome`() {
        rebindGraph(boundCaptureWindow = true)
        pressMic()

        composeTestRule.waitUntil(timeoutMillis = 90_000) {
            composeTestRule.onAllNodesWithText("MIC —", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // The device transcript: the whole rendered surface at the moment of the verdict.
        composeTestRule.onRoot().printToLog(LOG_TAG)
        composeTestRule.onNodeWithText(MIC_NO_SPEECH).assertExists()
        android.util.Log.i(TAG, "DEVICE_PROOF|PUSH_TO_TALK|bound|label=$MIC_NO_SPEECH")
    }

    /**
     * A press with NO capture window bound: the fail-closed posture, stated on the same surface.
     * This is the outcome the shell rendered for every press before rung 27's binding — it must
     * stay reachable and distinct from "no speech detected".
     */
    @Test(timeout = 60_000)
    fun `a mic press with no capture window bound states the no-microphone outcome`() {
        rebindGraph(boundCaptureWindow = false)
        pressMic()

        composeTestRule.waitUntil(timeoutMillis = 15_000) {
            composeTestRule.onAllNodesWithText("MIC —", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onRoot().printToLog(LOG_TAG)
        composeTestRule.onNodeWithText(MIC_NO_MICROPHONE).assertExists()
        android.util.Log.i(TAG, "DEVICE_PROOF|PUSH_TO_TALK|unbound|label=$MIC_NO_MICROPHONE")
    }

    private companion object {
        const val LOG_TAG = "AAOS_PTT_DEVICE_PROOF"
        const val TAG = "AAOS_PTT_DEVICE_PROOF"

        /**
         * The rendered wording, duplicated from the composable on purpose (rung-22 convention):
         * the test fails the moment the driver-facing wording changes.
         */
        const val MIC_NO_SPEECH = "MIC — no speech detected"

        /**
         * The exact rendered wording, matching `UiPushToTalkOutcome.NO_MICROPHONE` — the fixed
         * constant the `:app` mapping publishes. The first draft of this literal carried the
         * ADR-045 D2 prose ("no microphone bound") rather than the constant's full value, and
         * the rung-27 suite run caught the drift (ADR-046 D6): the harness must duplicate what
         * RENDERS, not what the ADR paraphrased.
         */
        const val MIC_NO_MICROPHONE = "MIC — no microphone bound (capture unavailable)"
    }
}
