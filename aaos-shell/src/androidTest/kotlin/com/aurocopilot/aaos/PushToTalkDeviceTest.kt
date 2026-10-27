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
import org.junit.Assert.assertEquals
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
 *
 * ## P1 (ADR-048) — the permission gate, added to this suite
 *
 * The two `deniable`/`blocked` proofs drive `onMicPressed` — the entry the Mic control calls —
 * with the microphone's runtime state forced and the platform launch suppressed, and assert
 * BOTH the decision the gate made (which action it routed to) and the surface it rendered. They
 * belong in this class because the gate is the same control these proofs already exercise: a
 * press that captures when it should have asked is a push-to-talk defect, not a permissions one.
 */
@RunWith(AndroidJUnit4::class)
class PushToTalkDeviceTest {

    /**
     * Rung 27 (ADR-046 D5): the permission the real capture path needs, granted for THIS CLASS
     * only — the proofs below drive the real capture lifecycle, and a missing runtime grant
     * would present as a broken audio binding.
     *
     * P1 (ADR-048) narrows what this rule means, and the narrowing matters: it used to stand in
     * for a request flow the shell did not have, which is how the production microphone shipped
     * permanently refused while this suite stayed green. The shell now requests RECORD_AUDIO
     * itself, so this rule is a HARNESS convenience, not a substitute for the production gate.
     * The gate is what the two `deniable`/`blocked` proofs below assert — against the real
     * production decision path, with the launch suppressed because a system dialog cannot be
     * asserted through a Compose rule.
     *
     * Order 0: the grant is in place before the activity rule launches anything.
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
     * ADR-105: the default VOICE mode's hands-free conversation, on the emulator's silent microphone.
     * The live endpointer must end the capture at its no-speech window (not the 30 s bound), and the
     * loop must then stop BY ITSELF and state why — never keep the microphone open for nobody.
     */
    @Test(timeout = 120_000)
    fun `a hands-free conversation on a silent microphone ends by itself and says why`() {
        rebindGraph(boundCaptureWindow = true)
        val startedAt = System.nanoTime()
        composeTestRule.activityRule.scenario.onActivity { activity -> activity.startHandsFreeConversation() }

        composeTestRule.waitUntil(timeoutMillis = 60_000) {
            composeTestRule.onAllNodesWithText(VOICE_STOPPED_SILENCE).fetchSemanticsNodes().isNotEmpty()
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        composeTestRule.onRoot().printToLog(LOG_TAG)
        android.util.Log.i(TAG, "DEVICE_PROOF|HANDS_FREE|silence|elapsedMs=$elapsedMs|label=$VOICE_STOPPED_SILENCE")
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

    /**
     * P1 (ADR-048): the DENIABLE press — the gate must ASK, and must not capture.
     *
     * The capture window is deliberately BOUND here. If the gate were wrong, this press would
     * dispatch a real capture and the test would be asserting the wrong thing while still
     * passing on the label — so the graph is configured such that a wrong gate WOULD capture.
     *
     * The "no capture" assertion is the ROUTING, not a timed absence check: `requestLaunches`
     * counts 1, which means the press took the REQUEST branch of `onMicPressed`'s `when`, and
     * CAPTURE is a different branch of that same expression. A bounded wait asserting that no
     * capture label ever appears would be a test that passes by timing out — the shape rung 27
     * recorded as "a timeout makes a result, never a pass". The exhaustive statement of the
     * routing property lives in the JVM suite (`MicPermissionLabelTest`, `only a grant may
     * dispatch a capture`); this proof asserts the same decision through the production entry.
     */
    @Test(timeout = 60_000)
    fun `a deniable mic press asks for the permission and dispatches no capture`() {
        rebindGraph(boundCaptureWindow = true)
        val recorder = MicActionRecorder()
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.installMicTestSeam(MicPermissionState.DENIABLE, recorder)
        }

        composeTestRule.activityRule.scenario.onActivity { activity -> activity.onMicPressed() }

        composeTestRule.waitForIdle()
        assertEquals("the press must ask for the permission", 1, recorder.requestLaunches)
        assertEquals("a deniable press must not route to settings", 0, recorder.settingsLaunches)
        // The problem is STATED on the rendered surface, with the action that fixes it.
        composeTestRule.onNodeWithText(MIC_PERMISSION_DENIED).assertExists()
        composeTestRule.onNodeWithText(MIC_ACTION_ALLOW).assertExists()
        android.util.Log.i(TAG, "DEVICE_PROOF|MIC_PERMISSION|deniable|requestLaunches=1|label=$MIC_PERMISSION_DENIED")
    }

    /**
     * P1 (ADR-048): the PERMANENTLY_DENIED press — the loop this rung exists to remove.
     *
     * A request in this state shows no dialog and returns denied immediately, every time. So the
     * press must NOT ask (`requestLaunches == 0` asserted explicitly — an absence of a request is
     * the finding here, not an absence of a capture) and must route to the one screen that can
     * actually change the answer.
     */
    @Test(timeout = 60_000)
    fun `a permanently denied mic press routes to settings and never re-asks`() {
        rebindGraph(boundCaptureWindow = true)
        val recorder = MicActionRecorder()
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.installMicTestSeam(MicPermissionState.PERMANENTLY_DENIED, recorder)
        }

        composeTestRule.activityRule.scenario.onActivity { activity -> activity.onMicPressed() }

        composeTestRule.waitForIdle()
        assertEquals(
            "a request here can never show a dialog — offering one is an unescapable loop",
            0,
            recorder.requestLaunches,
        )
        assertEquals("the press must open the settings route", 1, recorder.settingsLaunches)
        composeTestRule.onNodeWithText(MIC_BLOCKED).assertExists()
        composeTestRule.onNodeWithText(MIC_ACTION_SETTINGS).assertExists()
        android.util.Log.i(TAG, "DEVICE_PROOF|MIC_PERMISSION|blocked|settingsLaunches=1|label=$MIC_BLOCKED")
    }

    private companion object {
        const val LOG_TAG = "AAOS_PTT_DEVICE_PROOF"
        const val TAG = "AAOS_PTT_DEVICE_PROOF"

        /**
         * The rendered wording, duplicated from the composable on purpose (rung-22 convention):
         * the test fails the moment the driver-facing wording changes.
         */
        const val VOICE_STOPPED_SILENCE = "I did not hear anything, so I stopped listening. Tap the mic to talk again."
        const val MIC_NO_SPEECH = "MIC — no speech detected"

        /**
         * The exact rendered wording, matching `UiPushToTalkOutcome.NO_MICROPHONE` — the fixed
         * constant the `:app` mapping publishes. The first draft of this literal carried the
         * ADR-045 D2 prose ("no microphone bound") rather than the constant's full value, and
         * the rung-27 suite run caught the drift (ADR-046 D6): the harness must duplicate what
         * RENDERS, not what the ADR paraphrased.
         */
        const val MIC_NO_MICROPHONE = "MIC — no microphone bound (capture unavailable)"

        /**
         * P1 (ADR-048): the permission surface's rendered wording, duplicated from
         * `MicPermission.kt` on the same rung-22 convention as the constants above — the test
         * fails the moment the driver-facing wording changes.
         */
        const val MIC_PERMISSION_DENIED = "MIC — microphone permission not granted"
        const val MIC_ACTION_ALLOW = "Allow microphone"
        const val MIC_BLOCKED = "MIC — microphone blocked in system settings"
        const val MIC_ACTION_SETTINGS = "Open system settings"
    }
}
