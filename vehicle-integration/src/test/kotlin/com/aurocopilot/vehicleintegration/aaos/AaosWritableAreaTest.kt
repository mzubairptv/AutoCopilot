package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import android.car.hardware.CarPropertyConfig
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.Value.NumberValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ADR-131: a write goes to exactly one area, and which areas exist is the vehicle's fact. The catalog's
 * area has never been measured on a real image, so a mismatch must be stated as a missing capability
 * before anything reaches the manager. 0x31 is only a stand-in for "some area other than the catalog's".
 */
class AaosWritableAreaTest {

    private val otherArea = 0x31

    /** Counts what reaches the manager, so "writes nothing" is measured rather than inferred. */
    private class CountingManager(private val delegate: CarPropertyManager) : CarPropertyManager() {
        var writes = 0
        override fun getPropertyList() = delegate.getPropertyList()

        override fun getProperty(valueClass: Class<*>, propertyId: Int, areaId: Int): CarPropertyValue<*> =
            delegate.getProperty(valueClass, propertyId, areaId)

        override fun setProperty(valueClass: Class<*>, propertyId: Int, areaId: Int, value: Any) {
            writes += 1
            delegate.setProperty(valueClass, propertyId, areaId, value)
        }
    }

    private fun adapterOver(env: Sprint3VehicleTestEnvironment, manager: CarPropertyManager) = AaosVehicleAdapter(
        managerProvider = { manager },
        permissionState = emulatorDevPermissionState(),
        clock = { env.clock.tickMillis() },
        idGenerator = { env.ids.next() },
    )

    private fun environmentWithTemperatureAt(area: Int) = Sprint3VehicleTestEnvironment(
        hardwareConfigs = defaultFakeVhalConfigs().map {
            if (it.propertyId == VehiclePropertyIds.HVAC_TEMPERATURE_SET) it.copy(areaId = area) else it
        },
    )

    private fun AaosVehicleAdapter.errorBehind(result: VehicleCommandResult) =
        recentErrorsSnapshot().first { it.errorId == result.errorRef }

    @Test
    fun `a writable property exposed only at another area is discovered as unsupported`() {
        val env = environmentWithTemperatureAt(otherArea)
        val capabilities = env.adapter.getCapabilities().associateBy { it.id }
        assertEquals(false, capabilities.getValue("HVAC_TEMPERATURE_CONTROL").supported)
        assertEquals(true, capabilities.getValue("HVAC_FAN_CONTROL").supported, "the other bindings are unaffected")
    }

    @Test
    fun `executeCommand at an area the vehicle does not expose is a correlated CAPABILITY_ERROR and reaches no manager write`() {
        val env = environmentWithTemperatureAt(otherArea)
        val manager = CountingManager(env.manager)
        val adapter = adapterOver(env, manager)
        val command = env.getCommand(CommandAction.SET, "HVAC_TEMPERATURE_CONTROL", NumberValue(24.0))

        val result = adapter.executeCommand(command)

        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        val error = adapter.errorBehind(result)
        assertEquals(ErrorType.CAPABILITY_ERROR, error.type)
        assertEquals(command.correlationId, error.correlationId)
        assertEquals(0, manager.writes)
    }

    @Test
    fun `setProperty at an area the vehicle does not expose is a CAPABILITY_ERROR and reaches no manager write`() {
        val env = environmentWithTemperatureAt(otherArea)
        val manager = CountingManager(env.manager)
        val adapter = adapterOver(env, manager)

        val result = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(24.0))

        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, adapter.errorBehind(result).type)
        assertEquals(0, manager.writes)
    }

    @Test
    fun `a failed discovery on the write path is a REPORTED_FAILURE, never a thrown error and never a write`() {
        val env = Sprint3VehicleTestEnvironment()
        val manager = object : CarPropertyManager() {
            var writes = 0
            override fun getPropertyList(): MutableList<CarPropertyConfig<*>> =
                throw RuntimeException("CarService connection lost")

            override fun setProperty(valueClass: Class<*>, propertyId: Int, areaId: Int, value: Any) {
                writes += 1
            }
        }
        val adapter = adapterOver(env, manager)

        val viaCommand = adapter.executeCommand(
            env.getCommand(CommandAction.SET, "HVAC_TEMPERATURE_CONTROL", NumberValue(24.0)),
        )
        val viaProperty = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(24.0))

        for (result in listOf(viaCommand, viaProperty)) {
            assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
            assertEquals(ErrorType.VEHICLE_ERROR, adapter.errorBehind(result).type)
        }
        assertEquals(0, manager.writes)
    }

    @Test
    fun `the snapshot skips a binding discovery reports unsupported instead of failing every property`() {
        val env = environmentWithTemperatureAt(otherArea)
        val snapshot = env.adapter.getVehicleState()
        assertFalse("HVAC_TEMPERATURE_CONTROL" in snapshot)
        assertTrue("HVAC_FAN_CONTROL" in snapshot, "the other properties still read")
    }

    @Test
    fun `a read-only binding keeps the property-level answer whatever its area`() {
        val env = Sprint3VehicleTestEnvironment(
            hardwareConfigs = defaultFakeVhalConfigs().map {
                if (it.propertyId == VehiclePropertyIds.HVAC_TEMPERATURE_CURRENT) it.copy(areaId = otherArea) else it
            },
        )
        val current = env.adapter.getCapabilities().single { it.id == "HVAC_TEMPERATURE_CURRENT" }
        assertTrue(current.supported, "ADR-131 narrows writes only")
    }

    @Test
    fun `a property exposed at several areas is supported when one of them is the binding's`() {
        val temperature = defaultFakeVhalConfigs().single { it.propertyId == VehiclePropertyIds.HVAC_TEMPERATURE_SET }
        val env = Sprint3VehicleTestEnvironment(
            hardwareConfigs = defaultFakeVhalConfigs() + temperature.copy(areaId = otherArea),
        )
        assertTrue(env.adapter.getCapabilities().single { it.id == "HVAC_TEMPERATURE_CONTROL" }.supported)
    }

    @Test
    fun `the binding's own area still writes and reads back`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.executeCommand(
            env.getCommand(CommandAction.SET, "HVAC_TEMPERATURE_CONTROL", NumberValue(24.0)),
        )
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(NumberValue(24.0), env.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }
}
