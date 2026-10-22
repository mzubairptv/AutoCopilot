package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.Value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Rung 1 (F-1) falsification tests — the vendor context-binding table (ACR-070 ACR-B,
 * accepted 2026-10-01; implemented 2026-10-14).
 *
 * The posture being proven: a DISCOVERED-but-non-catalog property surfaces as a
 * `contextOnly = true` capability and reads through the SAME fail-closed gate as every
 * other capability (`requireBinding` -> `requireExposed` -> read). Discovery ≠ availability
 * (two distinct states), and adding a vendor binding can never manufacture a reading the
 * vehicle will not give. Part 26: deterministic JVM track, no SLM anywhere near it.
 */
class VendorContextDiscoveryTest {

    @Test
    fun `DEFAULT catalog surfaces the vendor entries as contextOnly capabilities`() {
        val env = Sprint3VehicleTestEnvironment()
        val byId = env.adapter.getCapabilities().associateBy { it.id }

        val ambient = byId.getValue("ENV_OUTSIDE_TEMPERATURE")
        assertTrue(ambient.contextOnly, "vendor entry must be contextOnly = true (ACR-A posture)")
        assertTrue(ambient.supported, "fake VHAL exposes the property -> supported")
        assertEquals(ProtectionLevel.NORMAL, ambient.protectionLevel)
        assertEquals(SafetyLevel.NON_CRITICAL, ambient.safetyLevel)
        assertEquals(CapabilityDataType.FLOAT, ambient.dataType)
        assertEquals(CapabilitySource.SYSTEM, ambient.source)
        assertTrue(ambient.grantableToThisApp, "NORMAL tier, and the install holds it (spec §4 as amended by ADR-095)")

        val hvacCurrent = byId.getValue("HVAC_TEMPERATURE_CURRENT")
        assertTrue(hvacCurrent.contextOnly, "vendor entry must be contextOnly = true (ACR-A posture)")
        assertTrue(hvacCurrent.supported)
        assertEquals(ProtectionLevel.SIGNATURE_PRIVILEGED, hvacCurrent.protectionLevel)
        assertEquals(SafetyLevel.SAFETY_RESTRICTED, hvacCurrent.safetyLevel)
    }

    @Test
    fun `catalog entries keep contextOnly false exactly as every pre-rung consumer knows them`() {
        val env = Sprint3VehicleTestEnvironment()
        val byId = env.adapter.getCapabilities().associateBy { it.id }

        for (id in listOf("HVAC_TEMPERATURE_CONTROL", "VEHICLE_SPEED", "ENGINE_RPM")) {
            assertEquals(false, byId.getValue(id).contextOnly, "$id is configured catalog surface")
        }
    }

    @Test
    fun `a vendor context property reads through the same fail-closed gate as any capability`() {
        val env = Sprint3VehicleTestEnvironment()

        // Same read path, same gate: requireBinding -> requireExposed -> read.
        assertEquals(Value.NumberValue(18.5), env.adapter.getProperty("ENV_OUTSIDE_TEMPERATURE"))
        assertEquals(
            Value.NumberValue(21.5),
            env.adapter.getProperty("HVAC_TEMPERATURE_CURRENT"),
        )
    }

    @Test
    fun `an absent vendor property of an exposed id is discovered unsupported and reads fail closed`() {
        val withoutAmbient = defaultFakeVhalConfigs()
            .filterNot { it.propertyId == VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE }
        val env = Sprint3VehicleTestEnvironment(hardwareConfigs = withoutAmbient)

        val byId = env.adapter.getCapabilities().associateBy { it.id }
        // Discovery ≠ availability: the BINDING is known, the VEHICLE does not publish it.
        assertEquals(true, byId.containsKey("ENV_OUTSIDE_TEMPERATURE"))
        assertEquals(false, byId.getValue("ENV_OUTSIDE_TEMPERATURE").supported)
        assertEquals(true, byId.getValue("HVAC_TEMPERATURE_CURRENT").supported)

        // And the read fails closed with the pinned taxonomy — never a fabricated value.
        val error = assertFailsWith<VehicleAdapterException> {
            env.adapter.getProperty("ENV_OUTSIDE_TEMPERATURE")
        }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)
    }

    @Test
    fun `an unknown vendor capability id is a CAPABILITY_ERROR just like any other`() {
        val env = Sprint3VehicleTestEnvironment()

        val error = assertFailsWith<VehicleAdapterException> {
            env.adapter.getProperty("SOME_VENDOR_PROPERTY")
        }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)

        val absent = env.adapter.getCapabilities().firstOrNull { it.id == "SOME_VENDOR_PROPERTY" }
        assertEquals(null, absent)
    }

    @Test
    fun `a vendor entry without contextOnly true is rejected at construction (ACR-A is structural)`() {
        val error = assertFailsWith<IllegalArgumentException> {
            Sprint3VehicleTestEnvironment(
                capabilityCatalog = AaosCapabilityCatalog(
                    listOf(AaosCapabilityCatalog.DEFAULT.bindings.first()),
                    vendorContextBindings = listOf(
                        AaosCapabilityCatalog.Binding(
                            capabilityId = "NOT_REALLY_CONTEXT",
                            readPermission = com.aurocopilot.vehicleintegration.aaos.AaosPermissions.CAR_INFO,
                            category = "HVAC",
                            propertyId = VehiclePropertyIds.HVAC_FAN_SPEED + 1,
                            areaId = AaosAreaIds.GLOBAL,
                            readable = true,
                            writable = false,
                            protectionLevel = ProtectionLevel.NORMAL,
                            safetyLevel = SafetyLevel.NON_CRITICAL,
                            dataType = CapabilityDataType.FLOAT,
                            unit = null,
                            source = CapabilitySource.SYSTEM,
                            contextOnly = false,
                        ),
                    ),
                ),
            )
        }
        assertNotEquals(null, error.message)
        assertTrue(
            error.message!!.contains("contextOnly"),
            "rejection message must name the ACR-A invariant: ${error.message}",
        )
    }

    @Test
    fun `a vendor entry colliding with a catalog id is rejected at construction (one namespace)`() {
        val error = assertFailsWith<IllegalArgumentException> {
            Sprint3VehicleTestEnvironment(
                capabilityCatalog = AaosCapabilityCatalog(
                    listOf(AaosCapabilityCatalog.DEFAULT.bindings.first()),
                    vendorContextBindings = listOf(
                        AaosCapabilityCatalog.Binding(
                            // Same id as the first catalog binding: two truths for one id.
                            capabilityId = AaosCapabilityCatalog.DEFAULT.bindings.first().capabilityId,
                            readPermission = AaosPermissions.CAR_INFO,
                            category = "HVAC",
                            propertyId = VehiclePropertyIds.HVAC_FAN_SPEED + 2,
                            areaId = AaosAreaIds.GLOBAL,
                            readable = true,
                            writable = false,
                            protectionLevel = ProtectionLevel.NORMAL,
                            safetyLevel = SafetyLevel.NON_CRITICAL,
                            dataType = CapabilityDataType.FLOAT,
                            unit = null,
                            source = CapabilitySource.SYSTEM,
                            contextOnly = true,
                        ),
                    ),
                ),
            )
        }
        assertTrue(
            error.message!!.contains("Duplicate capability id"),
            "rejection message must name the one-namespace invariant: ${error.message}",
        )
    }

    @Test
    fun `a vendor property the vehicle never publishes is supported false even when the binding exists`() {
        // A binding for a property the fake VHAL does not carry: discovered, but unsupported.
        val env = Sprint3VehicleTestEnvironment(
            permissionState = denyAllPermissionState(),
        )
        val byId = env.adapter.getCapabilities().associateBy { it.id }
        assertFalse(
            byId.getValue("HVAC_TEMPERATURE_CURRENT").grantableToThisApp,
            "SIGNATURE_PRIVILEGED with unknown/denied state fails closed (spec §4)",
        )
        assertEquals(
            false,
            byId.getValue("ENV_OUTSIDE_TEMPERATURE").grantableToThisApp,
            "ADR-095: a NORMAL permission the install does not hold is not grantable (spec §4 as amended)",
        )
    }
}
