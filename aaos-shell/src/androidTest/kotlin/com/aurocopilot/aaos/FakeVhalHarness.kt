package com.aurocopilot.aaos

import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.vehicleintegration.aaos.AaosCapabilityCatalog
import com.aurocopilot.vehicleintegration.aaos.FakeVehicleHardware
import com.aurocopilot.vehicleintegration.aaos.FakeVhalAccess
import com.aurocopilot.vehicleintegration.aaos.FakeVhalFault
import com.aurocopilot.vehicleintegration.aaos.FakeVhalProperty
import com.aurocopilot.vehicleintegration.aaos.FakeVhalValueType

/**
 * Rung 22 (ADR-038): the harness that drives the Fake VHAL from an instrumented test.
 *
 * This is the artifact ADR-036 D5 names and the tree did not have. `FakeVehicleHardware` shipped in
 * Sprint 3 as a pure-Kotlin model of the AIDL VHAL's hardware layer, but the only way to drive it
 * was a JVM test in `:vehicle-integration`, and `:aaos-shell` — the module that owns the only
 * instrumented source set — has no access to that module's test sources. So the device rung could
 * not script a VHAL at all. This class closes that.
 *
 * **It configures itself from the production catalog, not from a copied table.** Property ids,
 * area ids, and data types come from [AaosCapabilityCatalog.DEFAULT] — the same bindings the real
 * `AaosVehicleAdapter` uses — so a property the harness drives is a property the adapter binds. A
 * duplicated id table in test code would be free to drift from production and would make every
 * assertion below silently vacuous. (The `android.car` property ids compile into the catalog as
 * inlined `const val` integers, so consuming it here pulls no android.car reference into this
 * module — the boundary freeze principle 8 protects.)
 *
 * **Scripting surface mirrors the emulator's two real levers**, the same pair Phase 0.2 Part 26's
 * "Mock VHAL Tests" rung names:
 *  - [inject] — the "Car data / Vhal properties" panel equivalent (feasibility §13): push a value
 *    in from outside, bypassing VHAL access rules, so a stuck-ECU state can be overridden;
 *  - [setFault] — scripted hardware failure (NOT_AVAILABLE / INTERNAL_ERROR) for the
 *    unavailable- and error-state scenarios.
 *
 * Values are the VHAL's RAW types (`Float`, `Int`, `Boolean`, `String`), not `:domain`'s `Value`,
 * because the fake models the layer BELOW CarService: the domain-value conversion is the adapter's
 * job, and doing it here would test the harness instead of the boundary.
 */
class FakeVhalHarness(
    bindings: List<AaosCapabilityCatalog.Binding> = AaosCapabilityCatalog.DEFAULT.bindings,
    initialValues: Map<String, Any> = emptyMap(),
) {

    private val byCapability: Map<String, AaosCapabilityCatalog.Binding> =
        bindings.associateBy { it.capabilityId }

    /** Every value change the fake pushed to subscribers, in order (the VHAL-side of a callback). */
    val notifications: MutableList<Notification> = mutableListOf()

    data class Notification(val propertyId: Int, val areaId: Int, val value: Any, val timestampNanos: Long)

    val hardware: FakeVehicleHardware = FakeVehicleHardware(
        configs = bindings.map { binding ->
            FakeVhalProperty(
                propertyId = binding.propertyId,
                areaId = binding.areaId,
                valueType = valueTypeOf(binding.dataType),
                access = when {
                    binding.readable && binding.writable -> FakeVhalAccess.READ_WRITE
                    binding.writable -> FakeVhalAccess.WRITE
                    else -> FakeVhalAccess.READ
                },
            )
        },
        initialValues = initialValues.mapKeys { (capabilityId, _) ->
            val binding = requireBinding(capabilityId)
            FakeVehicleHardware.AreaKey(binding.propertyId, binding.areaId)
        },
        // Real time: this harness runs on a device, where the point is that the VHAL model works
        // on a real runtime. Determinism is the JVM suite's job.
        clockNanos = { System.nanoTime() },
    ).also { hardware ->
        hardware.subscribe { propertyId, areaId, value, timestampNanos ->
            notifications += Notification(propertyId, areaId, value, timestampNanos)
        }
    }

    /** The deployment-shaped HVAC write a driver command produces: the SET property. */
    fun inject(capabilityId: String, rawValue: Any) {
        val binding = requireBinding(capabilityId)
        hardware.injectPropertyValue(binding.propertyId, binding.areaId, rawValue)
    }

    fun read(capabilityId: String): Any {
        val binding = requireBinding(capabilityId)
        return hardware.read(binding.propertyId, binding.areaId).value
    }

    fun setFault(capabilityId: String, fault: FakeVhalFault?) {
        val binding = requireBinding(capabilityId)
        hardware.setFault(binding.propertyId, fault)
    }

    /**
     * The production binding for [capabilityId] (property id, area id, access, type). Exposed so a
     * test can address the VHAL directly for the scenarios that are about the VHAL layer rather
     * than about a capability — e.g. a write to a read-only property, which no capability helper
     * should ever offer.
     */
    fun binding(capabilityId: String): AaosCapabilityCatalog.Binding = requireBinding(capabilityId)

    fun clearNotifications() {
        notifications.clear()
    }

    private fun requireBinding(capabilityId: String): AaosCapabilityCatalog.Binding =
        requireNotNull(byCapability[capabilityId]) {
            "the AAOS catalog does not bind capability '$capabilityId' — a test may not invent a " +
                "capability the production adapter does not know about"
        }

    private fun valueTypeOf(dataType: CapabilityDataType): FakeVhalValueType = when (dataType) {
        CapabilityDataType.FLOAT -> FakeVhalValueType.FLOAT
        CapabilityDataType.INT -> FakeVhalValueType.INT
        CapabilityDataType.BOOLEAN -> FakeVhalValueType.BOOLEAN
        // ENUM travels the VHAL as a string union member.
        CapabilityDataType.ENUM -> FakeVhalValueType.STRING
    }

    companion object {
        /** The driver-side HVAC setpoint binding (the MVP's canonical command target). */
        const val HVAC_TEMPERATURE = "HVAC_TEMPERATURE_CONTROL"

        /** The read-only global-area property (dangerous tier), used by the read scenarios. */
        const val VEHICLE_SPEED = "VEHICLE_SPEED"

        /** The driver-side HVAC power binding (Boolean). */
        const val HVAC_POWER = "HVAC_POWER_CONTROL"
    }
}
