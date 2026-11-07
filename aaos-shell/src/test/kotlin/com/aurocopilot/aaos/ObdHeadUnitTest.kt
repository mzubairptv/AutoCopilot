package com.aurocopilot.aaos

import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.ObdCommandRefusedException
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.vehicleintegration.obd.ObdLink
import com.aurocopilot.vehicleintegration.obd.ObdLinkOpener
import com.aurocopilot.vehicleintegration.obd.ObdLinkState
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR-100: the head-unit build's pure pieces — permission answer, loop decisions, policed link. */
class ObdHeadUnitTest {

    @Test
    fun `the head unit answers BLUETOOTH_CONNECT for the OBD ids and unknown for everything else`() {
        var held = true
        val state = HeadUnitPermissionState { held }
        for (pid in ObdLiveVehicleAdapter.PIDS) assertEquals(true, state.granted(pid.capabilityId))
        held = false
        assertEquals(false, state.granted("VEHICLE_SPEED"))
        // Not an OBD capability: unknown (null), which computeGrantability never treats as granted.
        assertNull(state.granted("HVAC_TEMPERATURE"))
        assertNull(state.systemSignedOrOemAllowlisted("VEHICLE_SPEED"))
    }

    @Test
    fun `the loop attempts nothing without a chosen adapter and the permission`() {
        for (link in ObdLinkState.entries) {
            assertEquals(ObdLiveStep.WAIT, obdLiveStep(link, discovered = true, adapterChosen = false, permissionHeld = true))
            assertEquals(ObdLiveStep.WAIT, obdLiveStep(link, discovered = true, adapterChosen = true, permissionHeld = false))
        }
    }

    @Test
    fun `the loop polls a connected link, and rediscovers one that found nothing`() {
        assertEquals(ObdLiveStep.POLL, obdLiveStep(ObdLinkState.CONNECTED, discovered = true, adapterChosen = true, permissionHeld = true))
        // Connected with the ignition off: no PIDs were offered, so ask again rather than poll nothing.
        assertEquals(ObdLiveStep.CONNECT, obdLiveStep(ObdLinkState.CONNECTED, discovered = false, adapterChosen = true, permissionHeld = true))
        for (link in listOf(ObdLinkState.NO_ADAPTER_CHOSEN, ObdLinkState.UNREACHABLE, ObdLinkState.UNREADABLE, ObdLinkState.PERMISSION_NEEDED)) {
            assertEquals(ObdLiveStep.CONNECT, obdLiveStep(link, discovered = false, adapterChosen = true, permissionHeld = true))
        }
    }

    @Test
    fun `the RFCOMM link is policed - mode 04 never reaches the adapter`() {
        val sent = mutableListOf<String>()
        val raw = object : ObdTransport {
            override fun send(command: String): String = "OK".also { sent += command }
            override fun close() = Unit
        }
        val link = PolicedObdLink(raw)
        link.send("010D")
        assertFailsWith<ObdCommandRefusedException> { link.send("04") }
        assertEquals(listOf("010D"), sent)
    }

    @Test
    fun `the head-unit protection level follows the permission - DANGEROUS on Android 12+, NORMAL below (ACR-H5)`() {
        for (sdk in 31..36) assertEquals(ProtectionLevel.DANGEROUS, bluetoothProtectionFor(sdk), "API $sdk")
        for (sdk in 29..30) assertEquals(ProtectionLevel.NORMAL, bluetoothProtectionFor(sdk), "API $sdk")
        val elm = object : ObdLink {
            override fun send(command: String): String = when (command) {
                "0100" -> "4100" + "%08X".format(1L shl (31 - (0x0D - 1))) + "\r"
                "010D" -> "410D00\r"
                else -> "OK\r"
            }
            override fun close() = Unit
        }
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { elm }, HeadUnitPermissionState { true })
        obd.connect()
        assertTrue(obd.getCapabilities().all { it.protectionLevel == ProtectionLevel.DANGEROUS && it.grantableToThisApp })
    }

    @Test
    fun `a revoked permission makes the loop close a connected link`() = runBlocking {
        var closed = false
        val elm = object : ObdLink {
            override fun send(command: String): String = when (command) {
                "0100" -> "4100" + "%08X".format(1L shl (31 - (0x0D - 1))) + "\r"
                "010D" -> "410D00\r"
                else -> "OK\r"
            }
            override fun close() { closed = true }
        }
        var held = true
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { elm }, HeadUnitPermissionState { held })
        val loop = launch(start = CoroutineStart.UNDISPATCHED) { runObdLive(obd, adapterChosen = { true }, permissionHeld = { held }) }
        yield()
        assertEquals(ObdLinkState.CONNECTED, obd.linkState)
        held = false
        // The next loop turn (after one poll interval) sees WAIT and drops the link.
        val dropped = kotlinx.coroutines.withTimeoutOrNull(5_000) {
            while (obd.linkState == ObdLinkState.CONNECTED) kotlinx.coroutines.delay(50)
            true
        }
        loop.cancelAndJoin()
        assertEquals(true, dropped)
        assertTrue(closed)
    }

    @Test
    fun `cancelling the loop closes the link and the driving state is UNKNOWN`() = runBlocking {
        var closed = false
        val elm = object : ObdLink {
            override fun send(command: String): String = when (command) {
                "0100" -> "4100" + "%08X".format(1L shl (31 - (0x0D - 1))) + "\r"
                "010D" -> "410D00\r"
                else -> "OK\r"
            }
            override fun close() { closed = true }
        }
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { elm }, HeadUnitPermissionState { true })
        val loop = launch(start = CoroutineStart.UNDISPATCHED) { runObdLive(obd, adapterChosen = { true }, permissionHeld = { true }) }
        yield()
        assertEquals(ObdLinkState.CONNECTED, obd.linkState)
        loop.cancelAndJoin()
        assertTrue(closed)
        assertEquals(ObdLinkState.NO_ADAPTER_CHOSEN, obd.linkState)
        assertEquals(UxMode.UNKNOWN, obd.drivingStateUpdates.value)
    }
}
