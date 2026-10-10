package com.aurocopilot.vehicleintegration.aaos

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Plan I-07/I-20 (ADR-063 D5's owed teardown): closing the AAOS adapter unregisters every
 * CarProperty callback it registered and releases its connection exactly once.
 */
class AaosAdapterTeardownTest {

    private val hardware = FakeVehicleHardware(defaultFakeVhalConfigs(), defaultFakeVhalValues(), clockNanos = { 0L })
    private val manager = FakeCarPropertyManager(hardware)
    private var releases = 0
    private val adapter = AaosVehicleAdapter(
        managerProvider = { manager },
        permissionState = emulatorDevPermissionState(),
        onClose = { releases++ },
    )

    @Test
    fun `close unregisters every subscription and releases the connection once`() {
        adapter.subscribeToProperty("VEHICLE_SPEED")
        adapter.subscribeToProperty("HVAC_FAN_CONTROL")
        assertEquals(2, manager.registrationCount)

        adapter.close()
        assertEquals(0, manager.registrationCount, "a destroyed screen must not keep CarService callbacks")
        assertEquals(1, releases)

        adapter.close()
        assertEquals(1, releases, "close is idempotent")
    }

    @Test
    fun `close with nothing subscribed still releases the connection`() {
        adapter.close()
        assertEquals(1, releases)
    }

    @Test
    fun `a repeated subscription is one registration, and one unregistration`() {
        adapter.subscribeToProperty("VEHICLE_SPEED")
        adapter.subscribeToProperty("VEHICLE_SPEED")
        assertEquals(1, manager.registrationCount)
        adapter.close()
        assertEquals(0, manager.registrationCount)
    }
}
