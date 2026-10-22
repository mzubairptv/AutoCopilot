package com.aurocopilot.vehicleintegration

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.Value
import com.aurocopilot.vehicleintegration.aaos.AaosCapabilityCatalog
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * OBD-UI warnings: the platform's own low-fuel warning is bound read-only as a BOOLEAN under its
 * AOSP id, and the simulator — which plays the platform — raises it only in the low-fuel scenario.
 */
class VehicleWarningSignalTest {

    private val at: Instant = Instant.parse("2026-10-11T09:00:00Z")

    @Test
    fun `the catalog binds FUEL_LEVEL_LOW read-only, boolean, under its AOSP id`() {
        val binding = assertNotNull(AaosCapabilityCatalog.DEFAULT.bindings.firstOrNull { it.capabilityId == "FUEL_LEVEL_LOW" })
        // ADR-094: 0x0305 (the old pin) is ENGINE_RPM's id; FUEL_LEVEL_LOW is 0x0405.
        assertEquals(287310853, VehiclePropertyIds.FUEL_LEVEL_LOW, "0x11200405: SYSTEM | BOOLEAN | GLOBAL | 0x0405")
        assertEquals(VehiclePropertyIds.FUEL_LEVEL_LOW, binding.propertyId)
        assertEquals(CapabilityDataType.BOOLEAN, binding.dataType)
        assertTrue(binding.readable)
        assertFalse(binding.writable, "a warning is never writable")
    }

    @Test
    fun `the standard drive raises no low-fuel warning`() {
        val sim = ScriptedDriveVehicleAdapter(clock = { at })
        assertEquals(Value.BooleanValue(false), sim.getProperty(ScriptedDriveVehicleAdapter.FUEL_LOW))
    }

    @Test
    fun `the low-fuel scenario raises it, consistently with the simulated fuel level`() {
        val sim = ScriptedDriveVehicleAdapter(clock = { at }, scenario = DriveScenario.LOW_FUEL)
        assertEquals(Value.BooleanValue(true), sim.getProperty(ScriptedDriveVehicleAdapter.FUEL_LOW))
        val fuel = (sim.getProperty(ScriptedDriveVehicleAdapter.FUEL) as Value.NumberValue).v
        assertTrue(fuel < ScriptedDriveVehicleAdapter.LOW_FUEL_WARNING_PERCENT, "warning and level must agree: $fuel")
    }

    @Test
    fun `the simulated warning is no less restricted than the platform binding it stands in for`() {
        val platform = AaosCapabilityCatalog.DEFAULT.bindings.first { it.capabilityId == "FUEL_LEVEL_LOW" }
        val simulated = ScriptedDriveVehicleAdapter.TELEMETRY_CAPABILITIES.first { it.id == ScriptedDriveVehicleAdapter.FUEL_LOW }
        assertEquals(platform.safetyLevel, simulated.safetyLevel)
        assertEquals(CapabilityDataType.BOOLEAN, simulated.dataType)
        assertFalse(simulated.writable)
    }
}
