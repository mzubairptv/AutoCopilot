package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.PairedAdapter
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.drivingSurfaceLockFor

/**
 * ACR-O1 (ADR-091): what the OBD-II adapter card states — a closed set, decided by the shell (which
 * owns Bluetooth and the permission) and drawn here. Every state says what is true and the one
 * action that can change it.
 */
sealed interface ObdAdapterState {
    /** The head unit offers the app no Bluetooth adapter at all. */
    data object BluetoothUnavailable : ObdAdapterState

    /** BLUETOOTH_CONNECT is not granted; without it the paired devices cannot even be listed. */
    data object PermissionNeeded : ObdAdapterState

    /**
     * Denied and not re-askable (the platform would show no dialog): the only route is the app's
     * system settings — the ADR-048 mic precedent, so the action is never a silent dead control.
     */
    data object PermissionBlocked : ObdAdapterState

    /** No adapter chosen: the paired devices to choose from (possibly none). */
    data class Choose(val paired: List<PairedAdapter>) : ObdAdapterState

    /** An adapter is chosen; [reading] is true while a read is in flight. */
    data class Chosen(val adapter: PairedAdapter, val reading: Boolean) : ObdAdapterState
}

const val OBD_CARD_TEST_TAG: String = "obd-card"
/** Stable test tag for the "use this adapter" action of one paired adapter. */
fun obdUseTestTag(adapter: PairedAdapter): String = "obd-use-${adapter.address}"

/**
 * The OBD-II adapter card on Diagnostics. Read-only by construction (ADR-091): its only actions are
 * allow-Bluetooth, choose an adapter, read stored codes, and stop using the adapter — there is no
 * clear-codes control and none can be added without its own ACR. Actions are offered only while the
 * driving lock allows text input (an absent mode is UNKNOWN, which locks).
 */
@Composable
fun ObdAdapterCard(
    state: ObdAdapterState,
    drivingMode: UxMode?,
    onAllowBluetooth: () -> Unit,
    onChoose: (PairedAdapter) -> Unit,
    onReadNow: () -> Unit,
    onForget: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = drivingSurfaceLockFor(drivingMode ?: UxMode.UNKNOWN).textInput
    FeatureCard(modifier.testTag(OBD_CARD_TEST_TAG)) {
        Line(stringResource(R.string.analytics_obd_title), strong = true)
        Line(stringResource(R.string.analytics_obd_read_only), muted = true)
        when (state) {
            ObdAdapterState.BluetoothUnavailable -> Line(stringResource(R.string.analytics_obd_bluetooth_unavailable))
            ObdAdapterState.PermissionNeeded -> {
                Line(stringResource(R.string.analytics_obd_permission))
                if (actions) {
                    Button(onClick = onAllowBluetooth, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("obd-allow")) {
                        Text(stringResource(R.string.analytics_obd_allow))
                    }
                }
            }
            ObdAdapterState.PermissionBlocked -> {
                Line(stringResource(R.string.analytics_obd_permission_blocked))
                if (actions) {
                    Button(onClick = onAllowBluetooth, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("obd-settings")) {
                        Text(stringResource(R.string.analytics_obd_open_settings))
                    }
                }
            }
            is ObdAdapterState.Choose -> {
                if (state.paired.isEmpty()) {
                    Line(stringResource(R.string.analytics_obd_none_paired), modifier = Modifier.testTag("obd-none-paired"))
                } else {
                    Line(stringResource(R.string.analytics_obd_choose))
                    Column(verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                        state.paired.forEach { adapter ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
                                Text(adapter.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                if (actions) {
                                    OutlinedButton(
                                        onClick = { onChoose(adapter) },
                                        modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(obdUseTestTag(adapter)),
                                    ) { Text(stringResource(R.string.analytics_obd_use)) }
                                }
                            }
                        }
                    }
                }
            }
            is ObdAdapterState.Chosen -> {
                Line(stringResource(R.string.analytics_obd_using, state.adapter.name), modifier = Modifier.testTag("obd-using"))
                if (state.reading) Line(stringResource(R.string.analytics_obd_reading), muted = true, modifier = Modifier.testTag("obd-reading"))
                if (actions) {
                    Row(horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
                        Button(
                            onClick = onReadNow,
                            enabled = !state.reading,
                            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("obd-read-now"),
                        ) { Text(stringResource(R.string.analytics_obd_read_now)) }
                        OutlinedButton(
                            onClick = onForget,
                            enabled = !state.reading,
                            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("obd-forget"),
                        ) { Text(stringResource(R.string.analytics_obd_forget)) }
                    }
                }
            }
        }
        if (!actions && state != ObdAdapterState.BluetoothUnavailable) Line(stringResource(R.string.analytics_obd_parked_only), muted = true)
    }
}
