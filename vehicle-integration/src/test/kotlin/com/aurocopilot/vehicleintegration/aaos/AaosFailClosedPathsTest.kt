package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback
import android.car.hardware.property.CarPropertyManager
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleEvent
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.Value.NumberValue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Remaining fail-closed paths of [AaosVehicleAdapter] (Phase 0.2 Part 26 "Vehicle Adapter
 * Tests" rung) that the main adapter suite does not already pin:
 *  - empty capability discovery (a vehicle exposing nothing) is HONEST, never an error
 *    masquerading as an empty grant list — but also never fabricated state;
 *  - subscription error callbacks (onErrorEvent, non-AVAILABLE change payloads, malformed
 *    payloads) never fabricate a value and never poison the last-known value;
 *  - subscribing to a known capability whose property the vehicle does not expose;
 *  - a non-integral INT argument is a VALIDATION_ERROR with the store untouched;
 *  - emitted wire objects carry schemaVersion (spec §0).
 */
class AaosFailClosedPathsTest {

    // ---- empty capability discovery ----

    @Test
    fun `a vehicle exposing nothing reports every catalog entry unsupported - never an empty list, never fabricated state`() {
        val env = Sprint3VehicleTestEnvironment()
        val emptyManager = object : CarPropertyManager() {
            override fun getPropertyList() = mutableListOf<android.car.hardware.CarPropertyConfig<*>>()
        }
        val adapter = AaosVehicleAdapter(
            managerProvider = { emptyManager },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )

        // Discovery is honest: every catalog entry exists as a CAPABILITY but none is
        // supported by this vehicle (silently returning an empty list would erase the
        // difference between "no capabilities" and "vehicle exposes nothing"). The count is
        // the catalog's, so a new binding cannot quietly pass this by not existing.
        val capabilities = adapter.getCapabilities()
        assertEquals(
            AaosCapabilityCatalog.DEFAULT.bindings.size +
                AaosCapabilityCatalog.DEFAULT.vendorContextBindings.size,
            capabilities.size,
        )
        assertTrue(capabilities.all { !it.supported })
        assertTrue(capabilities.all { it.schemaVersion == CURRENT_SCHEMA_VERSION })

        // The snapshot of an exposing-nothing vehicle is honestly empty — no fabricated
        // fresh state for a property that was never observed.
        assertTrue(adapter.getVehicleState().isEmpty())

        // And no subscription can be minted for a property that does not exist.
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)
    }

    // ---- subscription error callbacks (fail-closed, no fabricated values) ----

    /** CarService-role manager that RECORDS registered callbacks so tests can deliver error events. */
    private class RecordingManager(
        private val delegate: FakeCarPropertyManager,
    ) : CarPropertyManager() {
        val callbacks = mutableListOf<CarPropertyEventCallback>()

        override fun getPropertyList() = delegate.getPropertyList()

        override fun getProperty(
            valueClass: Class<*>,
            propertyId: Int,
            areaId: Int,
        ) = delegate.getProperty(valueClass, propertyId, areaId)

        override fun setProperty(valueClass: Class<*>, propertyId: Int, areaId: Int, value: Any) =
            delegate.setProperty(valueClass, propertyId, areaId, value)

        override fun registerCallback(
            callback: CarPropertyEventCallback,
            propertyId: Int,
            updateRateHz: Float,
        ): Boolean {
            callbacks.add(callback)
            return delegate.registerCallback(callback, propertyId, updateRateHz)
        }

        override fun unregisterCallback(callback: CarPropertyEventCallback) =
            delegate.unregisterCallback(callback)
    }

    @Test
    fun `subscription error callbacks never fabricate a value (onErrorEvent, non-AVAILABLE and malformed payloads ignored)`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        val recording = RecordingManager(env.manager)
        val adapter = AaosVehicleAdapter(
            managerProvider = { recording },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )
        val flow = adapter.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        assertEquals(NumberValue(22.0), flow.first(), "seeded from a real observation")

        val events = Channel<VehicleEvent>(capacity = 1)
        val collector = launch { while (true) events.send(adapter.events.first()) }
        yield()

        val callback = recording.callbacks.single()
        val propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET
        val areaId = AaosAreaIds.SEAT_ROW_1_LEFT

        // 1. onErrorEvent: the last-known value is retained, nothing is emitted.
        callback.onErrorEvent(propertyId, areaId)
        assertEquals(NumberValue(22.0), flow.first())
        assertNull(events.tryReceive().getOrNull(), "no event may be emitted for an error callback")

        // 2. A change event with a non-AVAILABLE status: never becomes a fabricated value.
        callback.onChangeEvent(
            CarPropertyValue(
                propertyId = propertyId,
                areaId = areaId,
                status = CarPropertyValue.STATUS_UNAVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = 99.0f,
            ),
        )
        assertEquals(NumberValue(22.0), flow.first(), "STATUS_UNAVAILABLE must not update the flow")
        assertNull(events.tryReceive().getOrNull())

        // 3. A malformed (null) payload behind an AVAILABLE status: ignored, not defaulted.
        callback.onChangeEvent(
            CarPropertyValue<Any?>(
                propertyId = propertyId,
                areaId = areaId,
                status = CarPropertyValue.STATUS_AVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = null,
            ),
        )
        assertEquals(NumberValue(22.0), flow.first(), "a null payload must not poison the last-known value")
        assertNull(events.tryReceive().getOrNull())

        // Sanity: the subscription still works after all three error deliveries.
        withTimeout(5_000) {
            env.hardware.injectPropertyValue(propertyId, areaId, 25.0f)
        }
        val event = withTimeout(5_000) { events.receive() }
        assertEquals(NumberValue(25.0), event.value)
        assertEquals(CURRENT_SCHEMA_VERSION, event.schemaVersion, "spec §0: wire objects carry schemaVersion")
        assertNull(event.correlationId, "unsolicited change events carry no correlationId (spec §6)")
        collector.cancel()
    }

    // ---- known capability, unexposed property ----

    @Test
    fun `subscribeToProperty for a known capability whose property the vehicle does not expose fails as CAPABILITY_ERROR`() {
        val withoutFan = defaultFakeVhalConfigs()
            .filterNot { it.propertyId == VehiclePropertyIds.HVAC_FAN_SPEED }
        val env = Sprint3VehicleTestEnvironment(hardwareConfigs = withoutFan)

        val error = assertFailsWith<VehicleAdapterException> {
            env.adapter.subscribeToProperty("HVAC_FAN_CONTROL")
        }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)
    }

    // ---- non-integral INT argument ----

    @Test
    fun `executeCommand SET with a non-integral INT argument is a VALIDATION_ERROR and the store is untouched`() {
        val env = Sprint3VehicleTestEnvironment()

        val result = env.adapter.executeCommand(
            env.getCommand(
                action = com.aurocopilot.domain.CommandAction.SET,
                capability = "HVAC_FAN_CONTROL",
                argument = NumberValue(3.5),
            ),
        )

        assertEquals(com.aurocopilot.domain.CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.VALIDATION_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
        assertEquals(
            3,
            env.hardware.read(VehiclePropertyIds.HVAC_FAN_SPEED, AaosAreaIds.SEAT_ROW_1_LEFT).value,
            "no partial conversion, no silent truncation of 3.5 into 3",
        )
    }

    // ---- closed-set discipline on the discovery surface (spec §0) ----

    @Test
    fun `discovered capabilities carry the closed-set protection and safety levels pinned by the catalog`() {
        val env = Sprint3VehicleTestEnvironment()
        val capabilities = env.adapter.getCapabilities().associateBy { it.id }

        assertEquals(ProtectionLevel.SIGNATURE_PRIVILEGED, capabilities.getValue("HVAC_POWER_CONTROL").protectionLevel)
        assertEquals(
            com.aurocopilot.domain.SafetyLevel.NON_CRITICAL,
            capabilities.getValue("HVAC_POWER_CONTROL").safetyLevel,
        )
        assertEquals(
            com.aurocopilot.domain.SafetyLevel.SAFETY_RESTRICTED,
            capabilities.getValue("VEHICLE_SPEED").safetyLevel,
        )
        // The catalog can never smuggle in a capability whose safetyLevel is outside the
        // closed two-value set — VehicleCapability's init rejects it (asserted in :domain);
        // here we pin that the AAOS catalog entries all pass that gate through real discovery.
        assertTrue(capabilities.all { it.value.safetyLevel in com.aurocopilot.domain.SafetyLevel.ALLOWED })
        assertTrue(
            capabilities.values.none { it.dataType.wire !in setOf("float", "int", "boolean", "enum") },
            "dataType stays inside the closed wire literal set (spec §4)",
        )
    }
}
