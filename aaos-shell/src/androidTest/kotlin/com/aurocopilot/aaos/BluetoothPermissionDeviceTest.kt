package com.aurocopilot.aaos

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.domain.UxMode
import com.aurocopilot.ui.analytics.ObdAdapterState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-092 — ACR-D's per-permission device audit for BLUETOOTH_CONNECT (ADR-091's OBD-II card).
 *
 * ACR-D's rule: a runtime permission's REQUEST PATH is proven reachable on the image without
 * auto-granted helpers, by the P1 instrument (ADR-048) — the derived state forced, the gate's
 * decision counted, the platform launch suppressed — and every proof emits a `DEVICE_PROOF|…`
 * line the guardian checks. So this class has NO `GrantPermissionRule`: a suite that only runs the
 * granted path is evidence of nothing (the P1 lesson — it stayed green over a missing request).
 *
 * Every action on the card is parked-only, so each proof forces PARKED first (the ADR-038 D4
 * seam); the card renders on the Diagnostics destination, reached through the rail's own entry.
 *
 * Not proven here, and stated: the platform DIALOG itself and the settings app's page (system UI,
 * not assertable through a Compose rule), and the pairing round trip with a real ELM327 adapter.
 * Those are manual items in `docs/DEVICE_SESSION_RUNBOOK.md`.
 */
@RunWith(AndroidJUnit4::class)
class BluetoothPermissionDeviceTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<AuroCopilotActivity>()

    private fun openParkedDiagnostics() {
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.installDrivingModeTestSeam(UxMode.PARKED)
            activity.navigateTo(ShellDestination.DIAGNOSTICS)
        }
        composeTestRule.waitForIdle()
    }

    private fun force(state: ObdAdapterState): PermissionActionRecorder {
        val recorder = PermissionActionRecorder()
        composeTestRule.activityRule.scenario.onActivity { activity -> activity.installBluetoothTestSeam(state, recorder) }
        composeTestRule.waitForIdle()
        return recorder
    }

    /**
     * Reachability WITHOUT a grant helper: on a fresh install nothing pre-grants BLUETOOTH_CONNECT,
     * so the state the shell derives on its own must be one that offers no adapter list — the app
     * never holds Bluetooth it did not ask for. Which of the three it is depends on the image (a
     * SIMULATED build has no adapter path; an image may expose no Bluetooth to apps), so the
     * observed state is RECORDED as the device evidence rather than assumed.
     */
    @Test(timeout = 60_000)
    fun `without_a_grant_helper_the_derived_state_never_lists_or_reads_an_adapter`() {
        openParkedDiagnostics()
        var derived: ObdAdapterState? = null
        composeTestRule.activityRule.scenario.onActivity { activity ->
            activity.refreshObdStateNow()
            derived = activity.obdStateForAudit
        }
        val observed = derived
        android.util.Log.i(TAG, "DEVICE_PROOF|BLUETOOTH_PERMISSION|derived|state=${observed?.javaClass?.simpleName ?: "none(SIMULATED build)"}")
        assertTrue(
            "ungranted Bluetooth must derive to no path, no Bluetooth, or permission-needed — was $observed",
            observed == null || observed == ObdAdapterState.BluetoothUnavailable || observed == ObdAdapterState.PermissionNeeded,
        )
        if (observed == ObdAdapterState.PermissionNeeded) {
            composeTestRule.onNodeWithText(OBD_PERMISSION).assertExists()
            composeTestRule.onNodeWithText(OBD_ALLOW).assertExists()
        }
    }

    /** Not yet asked: the card states the need, and "Allow Bluetooth" ASKS — it never opens settings. */
    @Test(timeout = 60_000)
    // No commas in a device-test name: dex cannot represent them in a method name.
    fun `a_deniable_Bluetooth_permission_is_asked_for_exactly_once_from_the_card`() {
        openParkedDiagnostics()
        val recorder = force(ObdAdapterState.PermissionNeeded)
        composeTestRule.onNodeWithText(OBD_PERMISSION).assertExists()
        composeTestRule.onNodeWithTag("obd-allow").assertExists()

        // No request without the driver's action: rendering the card asked for nothing.
        assertEquals("the app never asks unprompted", 0, recorder.requestLaunches)

        composeTestRule.activityRule.scenario.onActivity { activity -> activity.onAllowBluetooth() }
        composeTestRule.waitForIdle()
        assertEquals("the action must ask for the permission", 1, recorder.requestLaunches)
        assertEquals("a deniable permission must not route to settings", 0, recorder.settingsLaunches)
        composeTestRule.onRoot().printToLog(TAG)
        android.util.Log.i(TAG, "DEVICE_PROOF|BLUETOOTH_PERMISSION|deniable|requestLaunches=1|label=$OBD_PERMISSION")
    }

    /**
     * Permanently denied: a request would show no dialog, so the action must NOT ask
     * (`requestLaunches == 0` is the finding) and must route to the one screen that can change it.
     */
    @Test(timeout = 60_000)
    fun `a_permanently_denied_Bluetooth_permission_routes_to_settings_and_never_re-asks`() {
        openParkedDiagnostics()
        val recorder = force(ObdAdapterState.PermissionBlocked)
        composeTestRule.onNodeWithText(OBD_BLOCKED).assertExists()
        composeTestRule.onNodeWithText(OBD_OPEN_SETTINGS).assertExists()

        composeTestRule.activityRule.scenario.onActivity { activity -> activity.onAllowBluetooth() }
        composeTestRule.waitForIdle()
        assertEquals("a request here can never show a dialog", 0, recorder.requestLaunches)
        assertEquals("the action must open the settings route", 1, recorder.settingsLaunches)
        composeTestRule.onRoot().printToLog(TAG)
        android.util.Log.i(TAG, "DEVICE_PROOF|BLUETOOTH_PERMISSION|blocked|settingsLaunches=1|label=$OBD_BLOCKED")
    }

    private companion object {
        const val TAG = "AAOS_BT_PERMISSION_DEVICE_PROOF"

        /** The rendered wording, duplicated from `ui-analytics` on purpose (rung-22 convention). */
        const val OBD_PERMISSION = "Bluetooth is needed to talk to an OBD-II adapter."
        const val OBD_ALLOW = "Allow Bluetooth"
        const val OBD_BLOCKED = "Bluetooth was not allowed. Allow it for AuroCopilot in the app's system settings."
        const val OBD_OPEN_SETTINGS = "Open app settings"
    }
}
