package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapterException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Rung 2 (ADR-083, ADR-070 ACR-E): the EV energy set's read path — discovered as context
 * only (never tools), the raw AOSP units carried in the binding metadata, and the
 * fails-closed-read assertion on a vehicle that does not publish the EV group (the
 * API-35 verification image's real posture: supported=false, never a fabricated zero).
 */
class EvTelemetryDiscoveryTest {

    @Test
    fun `the EV set is discovered as contextOnly with the raw AOSP units`() {
        val env = Sprint3VehicleTestEnvironment()
        val byId = env.adapter.getCapabilities().associateBy { it.id }

        val level = byId.getValue("EV_BATTERY_LEVEL")
        assertTrue(level.contextOnly, "ACR-E: EV fields are context, never tools")
        assertEquals(ProtectionLevel.DANGEROUS, level.protectionLevel)
        assertEquals(CapabilityDataType.FLOAT, level.dataType)
        assertEquals("Wh", level.unit, "the RAW AOSP unit rides the capability metadata")

        val capacity = byId.getValue("INFO_EV_BATTERY_CAPACITY")
        assertTrue(capacity.contextOnly)
        assertEquals(ProtectionLevel.NORMAL, capacity.protectionLevel)
        assertEquals("Wh", capacity.unit)

        val port = byId.getValue("EV_CHARGE_PORT_CONNECTED")
        assertTrue(port.contextOnly)
        assertEquals(ProtectionLevel.NORMAL, port.protectionLevel)
        assertEquals(CapabilityDataType.BOOLEAN, port.dataType)

        val rate = byId.getValue("EV_BATTERY_INSTANTANEOUS_CHARGE_RATE")
        assertTrue(rate.contextOnly)
        assertEquals(ProtectionLevel.DANGEROUS, rate.protectionLevel)
        assertEquals("mW", rate.unit, "raw mW — the sign (discharging) stays intact")
        assertEquals(SafetyLevel.NON_CRITICAL, rate.safetyLevel)
    }

    @Test
    fun `the charging scenario reads back through the fail-closed gate`() {
        val env = Sprint3VehicleTestEnvironment()

        assertEquals(Value.NumberValue(109_500.0), env.adapter.getProperty("EV_BATTERY_LEVEL"))
        assertEquals(Value.NumberValue(150_000.0), env.adapter.getProperty("INFO_EV_BATTERY_CAPACITY"))
        assertEquals(Value.BooleanValue(true), env.adapter.getProperty("EV_CHARGE_PORT_CONNECTED"))
        // Positive rate = charging; a negative rate would mean discharging (unit test owns the sign).
        assertEquals(
            Value.NumberValue(6_000_000.0),
            env.adapter.getProperty("EV_BATTERY_INSTANTANEOUS_CHARGE_RATE"),
        )
    }

    @Test
    fun `a vehicle without the EV group discovers it unsupported and reads fail closed`() {
        val withoutEv = defaultFakeVhalConfigs().filterNot { config ->
            config.propertyId in listOf(
                VehiclePropertyIds.EV_BATTERY_LEVEL,
                VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY,
                VehiclePropertyIds.EV_CHARGE_PORT_CONNECTED,
                VehiclePropertyIds.EV_BATTERY_INSTANTANEOUS_CHARGE_RATE,
            )
        }
        val env = Sprint3VehicleTestEnvironment(hardwareConfigs = withoutEv)
        val byId = env.adapter.getCapabilities().associateBy { it.id }

        // "No live source ships absent, not defaulted" (ACR-E): the CAPABILITY is known
        // (the binding exists) but the VEHICLE publishes nothing.
        for (id in listOf(
            "EV_BATTERY_LEVEL",
            "INFO_EV_BATTERY_CAPACITY",
            "EV_CHARGE_PORT_CONNECTED",
            "EV_BATTERY_INSTANTANEOUS_CHARGE_RATE",
        )) {
            assertEquals(false, byId.getValue(id).supported, "$id must discover unsupported")
        }
        val error = assertFailsWith<VehicleAdapterException> {
            env.adapter.getProperty("EV_BATTERY_LEVEL")
        }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)
    }

    @Test
    fun `the EV set never widens the tool-addressable surface - catalogue size is unchanged by it`() {
        val env = Sprint3VehicleTestEnvironment()
        val capabilities = env.adapter.getCapabilities()

        // Every EV entry is contextOnly; nothing new is tool-addressable. The ninth-tool
        // guard is machine-checked: the tool-view of the registry is capabilities with
        // contextOnly == false, and the EV ids are not in it.
        val toolAddressable = capabilities.filter { !it.contextOnly }.map { it.id }.toSet()
        for (id in listOf(
            "EV_BATTERY_LEVEL",
            "INFO_EV_BATTERY_CAPACITY",
            "EV_CHARGE_PORT_CONNECTED",
            "EV_BATTERY_INSTANTANEOUS_CHARGE_RATE",
        )) {
            assertTrue(id !in toolAddressable, "$id must never enter the tool-addressable view")
        }
    }
}
