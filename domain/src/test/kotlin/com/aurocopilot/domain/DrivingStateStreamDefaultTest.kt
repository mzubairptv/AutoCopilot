package com.aurocopilot.domain

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Unit Tests layer (ADR-063, ACR accepted 2026-09-27): the additive port member's DEFAULT.
 *
 * The whole compatibility argument for `drivingStateUpdates` rests on this file: a
 * pre-rung implementer that overrides nothing must (a) still compile (it does — this class
 * is that implementer) and (b) stream exactly ONE shared, constant, fail-closed UNKNOWN —
 * never PARKED, and never two disagreeing flows from the same object.
 */
class DrivingStateStreamDefaultTest {

    /** A minimal implementer that binds no driving-state source at all (the default case). */
    private class SourcelessAdapter : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> = emptyList()
        override fun getProperty(id: String): Value =
            throw UnsupportedOperationException("not exercised")
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("not exercised")
        override fun subscribeToProperty(id: String): Flow<Value> = kotlinx.coroutines.flow.emptyFlow()
        override val subscriptionErrors: SharedFlow<VehicleError> = MutableSharedFlow()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("not exercised")
        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()
    }

    @Test
    fun `an implementer that binds no source streams the constant UNKNOWN - never PARKED`() {
        val adapter = SourcelessAdapter()
        assertEquals(UxMode.UNKNOWN, adapter.drivingStateUpdates.value)
        assertNotParked(adapter.drivingStateUpdates.value)
    }

    @Test
    fun `the default is ONE shared flow - two reads cannot disagree`() {
        val adapter = SourcelessAdapter()
        assertSame(adapter.drivingStateUpdates, adapter.drivingStateUpdates)
    }

    @Test
    fun `the default stream is a read-only view - it cannot be cast back and mutated`() {
        val adapter = SourcelessAdapter()
        assertEquals(
            false,
            adapter.drivingStateUpdates is MutableStateFlow<*>,
            "the process-wide default must not be externally mutable: one cast back and a " +
                "set would make every sourceless adapter stream a mode no observation " +
                "produced",
        )
    }

    private fun assertNotParked(value: UxMode) {
        assertEquals(
            false,
            value == UxMode.PARKED,
            "absence must never stream a parked car",
        )
    }
}
