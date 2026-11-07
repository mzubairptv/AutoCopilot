package com.aurocopilot.aaos

import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.PolicedObdTransport
import com.aurocopilot.vehicleintegration.obd.ObdLink
import com.aurocopilot.vehicleintegration.obd.ObdLinkState
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
import kotlinx.coroutines.delay

/**
 * ADR-100 (ACR-H1): the head unit's permission answer. The OBD-II live adapter's capabilities are
 * gated by the one permission that opens the link, BLUETOOTH_CONNECT (DANGEROUS, API 31+; the legacy BLUETOOTH below that, ACR-H5), so
 * `granted` answers exactly that for the OBD ids and "unknown" (null, never granted) for anything
 * else. No platform signature path exists on a head unit.
 */
internal class HeadUnitPermissionState(private val bluetoothConnectHeld: () -> Boolean) : PermissionState {
    private val obdIds: Set<String> = ObdLiveVehicleAdapter.PIDS.map { it.capabilityId }.toSet()

    override fun granted(capabilityId: String): Boolean? =
        if (capabilityId in obdIds) bluetoothConnectHeld() else null

    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
}

/** The RFCOMM transport behind ACR-O1's command policy, as the live adapter's link. */
internal class PolicedObdLink(transport: ObdTransport) : ObdLink {
    private val policed = PolicedObdTransport(transport)

    override fun send(command: String): String = policed.send(command)

    override fun close() = policed.close()
}

/** What the head unit's OBD loop does next. Closed set. */
internal enum class ObdLiveStep { CONNECT, POLL, WAIT }

/**
 * The loop's decision, pure so the JVM tests pin it. Nothing is attempted without a chosen adapter
 * and the permission. A link that discovered nothing (the ignition was off at connect) is
 * rediscovered rather than polled forever with no capabilities.
 */
internal fun obdLiveStep(
    linkState: ObdLinkState,
    discovered: Boolean,
    adapterChosen: Boolean,
    permissionHeld: Boolean,
): ObdLiveStep = when {
    !adapterChosen || !permissionHeld -> ObdLiveStep.WAIT
    linkState == ObdLinkState.CONNECTED && discovered -> ObdLiveStep.POLL
    else -> ObdLiveStep.CONNECT
}

/** One poll per second: the telemetry collector's continuous cadence. */
internal const val OBD_POLL_INTERVAL_MS: Long = 1_000L

/** Between connection attempts, and while waiting for a choice or the permission. */
internal const val OBD_RECONNECT_INTERVAL_MS: Long = 5_000L

/**
 * ADR-100: the head unit's live-data loop, run on the IO dispatcher for the bound graph's life.
 * Every poll is blocking Bluetooth I/O; the adapter's own locks keep reads off it. On cancellation the
 * link is closed, which sets the driving state UNKNOWN (ACR-H1).
 */
internal suspend fun runObdLive(
    obd: ObdLiveVehicleAdapter,
    adapterChosen: () -> Boolean,
    permissionHeld: () -> Boolean,
) {
    try {
        while (true) {
            val step = obdLiveStep(obd.linkState, obd.getCapabilities().isNotEmpty(), adapterChosen(), permissionHeld())
            when (step) {
                ObdLiveStep.POLL -> {
                    obd.poll()
                    delay(OBD_POLL_INTERVAL_MS)
                }
                ObdLiveStep.CONNECT -> {
                    val connected = obd.connect() == ObdLinkState.CONNECTED && obd.getCapabilities().isNotEmpty()
                    if (!connected) delay(OBD_RECONNECT_INTERVAL_MS)
                }
                ObdLiveStep.WAIT -> {
                    if (obd.linkState == ObdLinkState.CONNECTED) obd.disconnect()
                    delay(OBD_RECONNECT_INTERVAL_MS)
                }
            }
        }
    } finally {
        obd.disconnect()
    }
}
