package com.aurocopilot.aaos

import com.aurocopilot.domain.analytics.PairedAdapter
import com.aurocopilot.ui.analytics.ObdAdapterState
import kotlin.test.Test
import kotlin.test.assertEquals

/** ACR-O1 (ADR-091): which state the OBD-II card states, pinned per precondition. */
class ObdAdapterStateTest {

    private val elm = PairedAdapter("00:1D:A5:68:98:8B", "OBDII")

    @Test
    fun `no Bluetooth beats everything`() {
        assertEquals(ObdAdapterState.BluetoothUnavailable, obdAdapterState(false, true, elm, listOf(elm), reading = false))
    }

    @Test
    fun `without the permission nothing is listed or read, even a chosen adapter`() {
        assertEquals(ObdAdapterState.PermissionNeeded, obdAdapterState(true, false, elm, listOf(elm), reading = false))
    }

    @Test
    fun `a permanent denial is its own state, routed to settings - never a silent Allow`() {
        assertEquals(ObdAdapterState.PermissionBlocked, obdAdapterState(true, false, null, emptyList(), reading = false, permissionBlocked = true))
        assertEquals(ObdAdapterState.PermissionNeeded, obdAdapterState(true, false, null, emptyList(), reading = false, permissionBlocked = false))
    }

    @Test
    fun `a chosen adapter stays chosen and carries the read in flight`() {
        assertEquals(ObdAdapterState.Chosen(elm, reading = true), obdAdapterState(true, true, elm, emptyList(), reading = true))
    }

    @Test
    fun `otherwise the driver chooses from what is paired, possibly nothing`() {
        assertEquals(ObdAdapterState.Choose(listOf(elm)), obdAdapterState(true, true, null, listOf(elm), reading = false))
        assertEquals(ObdAdapterState.Choose(emptyList()), obdAdapterState(true, true, null, emptyList(), reading = false))
    }
}
