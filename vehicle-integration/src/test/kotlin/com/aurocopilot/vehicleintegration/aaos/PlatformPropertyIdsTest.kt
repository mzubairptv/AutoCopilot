package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.ProtectionLevel
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ADR-094: every property id the catalog binds, pinned to the platform's own value (the API-35
 * image's android.car.jar) AND to the VHAL encoding it must satisfy — group | type | area | id.
 * Five ids were once "measured" from a mis-read dumpsys listing and each named a different
 * property (the gear read as RPM, stability control read as fuel). A wrong id now fails here,
 * twice: against the platform value and against its own type bits.
 */
class PlatformPropertyIdsTest {

    private data class Pin(val name: String, val stub: Int, val platform: Int, val type: Int, val id: Int, val area: Int = GLOBAL)

    private val pins = listOf(
        Pin("PERF_VEHICLE_SPEED", VehiclePropertyIds.PERF_VEHICLE_SPEED, 291504647, FLOAT, 0x0207),
        Pin("ENGINE_RPM", VehiclePropertyIds.ENGINE_RPM, 291504901, FLOAT, 0x0305),
        Pin("FUEL_LEVEL", VehiclePropertyIds.FUEL_LEVEL, 291504903, FLOAT, 0x0307),
        Pin("INFO_FUEL_CAPACITY", VehiclePropertyIds.INFO_FUEL_CAPACITY, 291504388, FLOAT, 0x0104),
        Pin("GEAR_SELECTION", VehiclePropertyIds.GEAR_SELECTION, 289408000, INT32, 0x0400),
        Pin("IGNITION_STATE", VehiclePropertyIds.IGNITION_STATE, 289408009, INT32, 0x0409),
        Pin("FUEL_LEVEL_LOW", VehiclePropertyIds.FUEL_LEVEL_LOW, 287310853, BOOLEAN, 0x0405),
        Pin("RANGE_REMAINING", VehiclePropertyIds.RANGE_REMAINING, 291504904, FLOAT, 0x0308),
        Pin("ENGINE_OIL_LEVEL", VehiclePropertyIds.ENGINE_OIL_LEVEL, 289407747, INT32, 0x0303),
        Pin("ENV_OUTSIDE_TEMPERATURE", VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE, 291505923, FLOAT, 0x0703),
        Pin("EV_BATTERY_LEVEL", VehiclePropertyIds.EV_BATTERY_LEVEL, 291504905, FLOAT, 0x0309),
        Pin("INFO_EV_BATTERY_CAPACITY", VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY, 291504390, FLOAT, 0x0106),
        Pin("EV_CHARGE_PORT_CONNECTED", VehiclePropertyIds.EV_CHARGE_PORT_CONNECTED, 287310603, BOOLEAN, 0x030B),
        Pin("EV_BATTERY_INSTANTANEOUS_CHARGE_RATE", VehiclePropertyIds.EV_BATTERY_INSTANTANEOUS_CHARGE_RATE, 291504908, FLOAT, 0x030C),
        Pin("HVAC_POWER_ON", VehiclePropertyIds.HVAC_POWER_ON, 354419984, BOOLEAN, 0x0510, SEAT),
        Pin("HVAC_FAN_SPEED", VehiclePropertyIds.HVAC_FAN_SPEED, 356517120, INT32, 0x0500, SEAT),
        Pin("HVAC_TEMPERATURE_CURRENT", VehiclePropertyIds.HVAC_TEMPERATURE_CURRENT, 358614274, FLOAT, 0x0502, SEAT),
        Pin("HVAC_TEMPERATURE_SET", VehiclePropertyIds.HVAC_TEMPERATURE_SET, 358614275, FLOAT, 0x0503, SEAT),
    )

    @Test
    fun `every bound property id is the platform's own value`() {
        for (pin in pins) assertEquals(pin.platform, pin.stub, "${pin.name}: stub ${"0x%08x".format(pin.stub)}")
    }

    @Test
    fun `every bound property id satisfies the VHAL encoding (group, type, area, id)`() {
        for (pin in pins) {
            val encoded = SYSTEM or pin.area or pin.type or pin.id
            assertEquals(encoded, pin.stub, "${pin.name}: expected ${"0x%08x".format(encoded)}")
        }
    }

    @Test
    fun `the catalog reads each property with the platform's value type and permission tier`() {
        val byId = AaosCapabilityCatalog.DEFAULT.bindings.associateBy { it.capabilityId }
        val expected = mapOf(
            // read permission → tier (CarPermissionProtection; the image's dumpsys package)
            "ENGINE_RPM" to (CapabilityDataType.FLOAT to ProtectionLevel.SIGNATURE_PRIVILEGED), // CAR_ENGINE_DETAILED
            "FUEL_LEVEL" to (CapabilityDataType.FLOAT to ProtectionLevel.DANGEROUS), // CAR_ENERGY
            "INFO_FUEL_CAPACITY" to (CapabilityDataType.FLOAT to ProtectionLevel.NORMAL), // CAR_INFO
            // CAR_POWERTRAIN is NORMAL in AOSP's car-service manifest (ADR-095 corrects ADR-094).
            "GEAR_SELECTION" to (CapabilityDataType.INT to ProtectionLevel.NORMAL),
            "IGNITION_STATE" to (CapabilityDataType.INT to ProtectionLevel.NORMAL),
            "FUEL_LEVEL_LOW" to (CapabilityDataType.BOOLEAN to ProtectionLevel.DANGEROUS), // CAR_ENERGY
            "RANGE_REMAINING" to (CapabilityDataType.FLOAT to ProtectionLevel.DANGEROUS), // CAR_ENERGY
            "ENGINE_OIL_LEVEL" to (CapabilityDataType.INT to ProtectionLevel.SIGNATURE_PRIVILEGED), // CAR_ENGINE_DETAILED
        )
        for ((id, typeAndTier) in expected) {
            val binding = byId.getValue(id)
            assertEquals(typeAndTier.first, binding.dataType, "$id value type")
            assertEquals(typeAndTier.second, binding.protectionLevel, "$id permission tier")
        }
        assertEquals("mL", byId.getValue("FUEL_LEVEL").unit, "AOSP FUEL_LEVEL is millilitres, never a percentage")
    }

    @Test
    fun `on a normal install the signature-tier signals are stated as not grantable, the runtime ones are`() {
        // ADR-082 DC-6 + ADR-094/095: a debug-signed app holding every runtime and install-time
        // permission. Oil level and RPM (CAR_ENGINE_DETAILED, signature|privileged) cannot be held
        // by such an install, so discovery must say so; speed and fuel (dangerous) and gear and
        // ignition (CAR_POWERTRAIN, normal) can.
        val normalInstall = com.aurocopilot.vehicleintegration.MockPermissionState(defaultGranted = true, defaultSystemSigned = false)
        val capabilities = Sprint3VehicleTestEnvironment(permissionState = normalInstall)
            .adapter.getCapabilities().associateBy { it.id }
        for (id in listOf("ENGINE_OIL_LEVEL", "ENGINE_RPM")) {
            assertEquals(false, capabilities.getValue(id).grantableToThisApp, "$id must not be grantable to a normal install")
        }
        for (id in listOf("VEHICLE_SPEED", "FUEL_LEVEL", "INFO_FUEL_CAPACITY", "GEAR_SELECTION", "IGNITION_STATE", "ENV_OUTSIDE_TEMPERATURE", "EV_CHARGE_PORT_CONNECTED")) {
            assertEquals(true, capabilities.getValue(id).grantableToThisApp, "$id is a runtime/normal permission")
        }
    }

    private companion object {
        const val SYSTEM = 0x10000000
        const val GLOBAL = 0x01000000
        const val SEAT = 0x05000000
        const val BOOLEAN = 0x00200000
        const val INT32 = 0x00400000
        const val FLOAT = 0x00600000
    }
}
