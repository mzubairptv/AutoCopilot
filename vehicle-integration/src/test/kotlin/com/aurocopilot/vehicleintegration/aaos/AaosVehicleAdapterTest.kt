package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback
import android.car.hardware.property.CarPropertyManager
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleEvent
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.Value.BooleanValue
import com.aurocopilot.domain.Value.NumberValue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * AAOSVehicleAdapter tests (Phase 0.2 Part 26 "Vehicle Adapter Tests" rung): the REAL
 * adapter code path against a CarPropertyManager double backed by the Fake VHAL — the
 * same adapter code that runs against the emulator's real CarService + FakeVehicleHardware.
 *
 * Every failure path asserted here lands on the pinned VehicleError taxonomy (fail-closed:
 * unknown properties, unsupported capabilities, denied permissions, unavailable state, and
 * internal errors never become defaults and never become silent successes).
 */
class AaosVehicleAdapterTest {

    // ---- capability discovery ----

    @Test
    fun `getCapabilities binds the catalog to what the fake VHAL exposes`() {
        val env = Sprint3VehicleTestEnvironment()
        val capabilities = env.adapter.getCapabilities()

        assertEquals(
            setOf(
                "HVAC_TEMPERATURE_CONTROL",
                "HVAC_POWER_CONTROL",
                "HVAC_FAN_CONTROL",
                "VEHICLE_SPEED",
                // Powertrain telemetry bindings (Sprint-30 analytics device pass). They are
                // discovered like any other: a vehicle that does not publish the property
                // yields supported=false, never a fabricated reading.
                "ENGINE_RPM",
                "FUEL_LEVEL",
                "INFO_FUEL_CAPACITY",
                "GEAR_SELECTION",
                "IGNITION_STATE",
                // OBD-UI warnings: the platform's own low-fuel indicator (read-only boolean).
                "FUEL_LEVEL_LOW",
                // Fuel/range/oil rung: the vehicle's own range figure and oil-level classification.
                "RANGE_REMAINING",
                "ENGINE_OIL_LEVEL",
                // Vendor context bindings (Rung 1, ACR-070 ACR-B): discovered-but-non-catalog,
                // contextOnly = true — see VendorContextDiscoveryTest for the posture proofs.
                "HVAC_TEMPERATURE_CURRENT",
                "ENV_OUTSIDE_TEMPERATURE",
                // The EV energy set (Rung 2, ADR-070 ACR-E) — context-only bindings; the fake
                // VHAL plays the charging scenario so they discover supported.
                "EV_BATTERY_LEVEL",
                "INFO_EV_BATTERY_CAPACITY",
                "EV_CHARGE_PORT_CONNECTED",
                "EV_BATTERY_INSTANTANEOUS_CHARGE_RATE",
            ),
            capabilities.map { it.id }.toSet(),
        )
        for (capability in capabilities) {
            assertTrue(capability.supported, "${capability.id} must be supported (fake VHAL exposes it)")
            assertTrue(
                capability.grantableToThisApp,
                "${capability.id} must be grantable in the emulator-dev permission model",
            )
            assertEquals(CURRENT_SCHEMA_VERSION, capability.schemaVersion)
        }
        assertEquals(
            ProtectionLevel.SIGNATURE_PRIVILEGED,
            capabilities.first { it.id == "HVAC_TEMPERATURE_CONTROL" }.protectionLevel,
        )
        assertEquals(
            ProtectionLevel.DANGEROUS,
            capabilities.first { it.id == "VEHICLE_SPEED" }.protectionLevel,
        )
    }

    @Test
    fun `getCapabilities is fail-closed on unknown permission state (never defaults to grantable)`() {
        val env = Sprint3VehicleTestEnvironment(permissionState = denyAllPermissionState())
        val capabilities = env.adapter.getCapabilities().associateBy { it.id }

        for ((id, capability) in capabilities) {
            assertTrue(capability.supported, "$id is exposed by the fake VHAL")
            if (capability.protectionLevel == ProtectionLevel.NORMAL) {
                // ADR-095 (the user-accepted ACR amending spec §4): NORMAL is held iff the install
                // declares it, so a denied state fails closed for this tier too. The old rule
                // ("always true") reported two never-declared permissions as grantable.
                assertEquals(false, capability.grantableToThisApp, "$id is NORMAL-tier but not held")
            } else {
                assertEquals(
                    false,
                    capability.grantableToThisApp,
                    "$id must NOT be grantable when the permission state is unknown/denied (fail-closed)",
                )
            }
        }
    }

    @Test
    fun `getCapabilities discovers an absent property as unsupported, not as an error`() {
        // A vehicle without the fan property: same catalog, smaller fake VHAL.
        val withoutFan = defaultFakeVhalConfigs()
            .filterNot { it.propertyId == VehiclePropertyIds.HVAC_FAN_SPEED }
        val env = Sprint3VehicleTestEnvironment(hardwareConfigs = withoutFan)

        val capabilities = env.adapter.getCapabilities().associateBy { it.id }
        assertEquals(false, capabilities.getValue("HVAC_FAN_CONTROL").supported)
        assertEquals(true, capabilities.getValue("HVAC_TEMPERATURE_CONTROL").supported)
    }

    @Test
    fun `getCapabilities fails closed when discovery itself fails (no silent empty list)`() {
        val env = Sprint3VehicleTestEnvironment()
        val brokenManager = object : CarPropertyManager() {
            override fun getPropertyList(): MutableList<android.car.hardware.CarPropertyConfig<*>> =
                throw RuntimeException("CarService connection lost")
        }
        val adapter = AaosVehicleAdapter(
            managerProvider = { brokenManager },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )
        val error = assertFailsWith<VehicleAdapterException> { adapter.getCapabilities() }
        assertEquals(ErrorType.VEHICLE_ERROR, error.error.type)
    }

    // ---- reads ----

    @Test
    fun `getProperty returns the observed fake-VHAL value as a domain Value`() {
        val env = Sprint3VehicleTestEnvironment()
        assertEquals(NumberValue(22.0), env.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun `getProperty for an unknown capability id fails as CAPABILITY_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val error = assertFailsWith<VehicleAdapterException> { env.adapter.getProperty("NOT_A_THING") }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)
    }

    @Test
    fun `getProperty with a denied read permission fails as PERMISSION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        env.manager.readPermissions[VehiclePropertyIds.HVAC_TEMPERATURE_SET] = false
        val error = assertFailsWith<VehicleAdapterException> {
            env.adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertEquals(ErrorType.PERMISSION_ERROR, error.error.type)
    }

    @Test
    fun `getProperty on a faulted (unavailable) property fails as VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        env.hardware.setFault(VehiclePropertyIds.HVAC_TEMPERATURE_SET, FakeVhalFault.NOT_AVAILABLE)
        val error = assertFailsWith<VehicleAdapterException> {
            env.adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertEquals(ErrorType.VEHICLE_ERROR, error.error.type)
    }

    @Test
    fun `getProperty for a catalog entry the vehicle does not expose fails as CAPABILITY_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val catalog = AaosCapabilityCatalog(
            listOf(
                AaosCapabilityCatalog.Binding(
                    capabilityId = "LIGHTING_COLOR",
                    readPermission = com.aurocopilot.vehicleintegration.aaos.AaosPermissions.CONTROL_CAR_CLIMATE,
                    category = "LIGHTING",
                    propertyId = 999999,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = true,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.ENUM,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
            ),
        )
        val adapter = AaosVehicleAdapter(
            managerProvider = { env.manager },
            capabilityCatalog = catalog,
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )
        val error = assertFailsWith<VehicleAdapterException> { adapter.getProperty("LIGHTING_COLOR") }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)
    }

    // ---- writes ----

    @Test
    fun `setProperty ACKs the accepted write and the fake VHAL actually changes`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(24.0))

        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(NumberValue(24.0), result.reportedValue)
        assertNull(result.errorRef)
        assertEquals(
            24.0f,
            env.hardware.read(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT).value,
        )
    }

    @Test
    fun `setProperty denied by CarService returns REPORTED_FAILURE with PERMISSION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        env.manager.writePermissions[VehiclePropertyIds.HVAC_TEMPERATURE_SET] = false

        val result = env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(24.0))

        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertNull(result.reportedValue)
        val error = env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }
        assertEquals(ErrorType.PERMISSION_ERROR, error.type)
        // The store is untouched — no partial write, no silent success.
        assertEquals(
            22.0f,
            env.hardware.read(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT).value,
        )
    }

    @Test
    fun `setProperty on a read-only capability returns REPORTED_FAILURE with CAPABILITY_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.setProperty("VEHICLE_SPEED", NumberValue(80.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.CAPABILITY_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
    }

    @Test
    fun `setProperty with a non-conforming value returns REPORTED_FAILURE with VALIDATION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.StringValue("hot"))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.VALIDATION_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
    }

    @Test
    fun `setProperty through a scripted internal error returns REPORTED_FAILURE with VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        env.hardware.setFault(VehiclePropertyIds.HVAC_TEMPERATURE_SET, FakeVhalFault.INTERNAL_ERROR)
        val result = env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(25.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.VEHICLE_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
    }

    @Test
    fun `setProperty for an unknown capability returns REPORTED_FAILURE with CAPABILITY_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.setProperty("NOT_A_THING", NumberValue(1.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.CAPABILITY_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
    }

    // ---- executeCommand ----

    @Test
    fun `executeCommand GET returns the current value`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.executeCommand(
            env.getCommand(action = CommandAction.GET, capability = "HVAC_POWER_CONTROL"),
        )
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(BooleanValue(false), result.reportedValue)
    }

    @Test
    fun `executeCommand SET with exactly one argument writes through to the fake VHAL`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.executeCommand(
            env.getCommand(action = CommandAction.SET, capability = "HVAC_FAN_CONTROL", argument = NumberValue(5.0)),
        )
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(
            5,
            env.hardware.read(VehiclePropertyIds.HVAC_FAN_SPEED, AaosAreaIds.SEAT_ROW_1_LEFT).value,
        )
    }

    @Test
    fun `executeCommand with multiple arguments is rejected as VALIDATION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.executeCommand(
            env.getCommand(
                action = CommandAction.SET,
                capability = "HVAC_FAN_CONTROL",
                argument = NumberValue(5.0),
                extraArgument = "zone" to Value.StringValue("DRIVER"),
            ),
        )
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.VALIDATION_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
    }

    @Test
    fun `executeCommand for an unknown capability is rejected as CAPABILITY_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.executeCommand(
            env.getCommand(action = CommandAction.GET, capability = "NOT_A_THING"),
        )
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.CAPABILITY_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
    }

    @Test
    fun `executeCommand never accepts a write to a non-writable capability`() {
        val env = Sprint3VehicleTestEnvironment()
        val result = env.adapter.executeCommand(
            env.getCommand(action = CommandAction.SET, capability = "VEHICLE_SPEED", argument = NumberValue(80.0)),
        )
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(
            ErrorType.CAPABILITY_ERROR,
            env.adapter.recentErrorsSnapshot().first { it.errorId == result.errorRef }.type,
        )
    }

    // ---- state snapshot ----

    @Test
    fun `getVehicleState snapshots every exposed capability with freshness and no self-verification`() {
        val env = Sprint3VehicleTestEnvironment()
        val snapshot = env.adapter.getVehicleState()

        assertEquals(AaosCapabilityCatalog.DEFAULT.bindings.size, snapshot.size)
        for (state in snapshot.values) {
            assertEquals(StateStatus.FRESH, state.status)
            assertNull(state.verified, "an adapter NEVER self-verifies (spec §8, Phase 0 Refinement §9)")
            assertNull(state.desired)
            assertTrue(state.consistent)
        }
        assertEquals(NumberValue(22.0), snapshot.getValue("HVAC_TEMPERATURE_CONTROL").current)
    }

    @Test
    fun `getVehicleState fails closed when a single read fails (no lying-by-omission snapshot)`() {
        val env = Sprint3VehicleTestEnvironment()
        env.hardware.setFault(VehiclePropertyIds.HVAC_POWER_ON, FakeVhalFault.NOT_AVAILABLE)
        val error = assertFailsWith<VehicleAdapterException> { env.adapter.getVehicleState() }
        assertEquals(ErrorType.VEHICLE_ERROR, error.error.type)
    }

    // ---- subscriptions / events ----

    @Test
    fun `subscribeToProperty streams injected panel values and republishes unsolicited events`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        val flow = env.adapter.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        assertEquals(NumberValue(22.0), flow.first())

        val events = Channel<VehicleEvent>(capacity = 1)
        val collector = launch { events.send(env.adapter.events.first()) }
        // Let the collector subscribe before injecting (SharedFlow has no replay).
        kotlinx.coroutines.yield()
        withTimeout(5_000) {
            env.hardware.injectPropertyValue(
                VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                AaosAreaIds.SEAT_ROW_1_LEFT,
                25.0f,
            )
        }
        val event = withTimeout(5_000) { events.receive() }
        assertEquals("HVAC_TEMPERATURE_CONTROL", event.propertyId)
        assertEquals(NumberValue(25.0), event.value)
        assertNull(event.correlationId, "change events are unsolicited (spec §6)")
        assertEquals(NumberValue(25.0), flow.first())
        collector.cancel()
    }

    /**
     * The conflation defect this rung's device pass found (AAOS emulator-5554, 2026-10-03):
     * the subscription flow was a StateFlow, which DROPS a write whose value equals the
     * current one. Vehicle properties are change-driven and a CONTINUOUS property at rest
     * re-emits the same number every second, so every one of those real observations was
     * discarded before the analytics collector saw it — the dashboard's freshness froze and
     * a trip could never end. One delivered observation must be one emitted sample.
     */
    @Test(timeout = 30_000)
    fun `a repeated but real observation is emitted again, not conflated away`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        val flow = env.adapter.subscribeToProperty("VEHICLE_SPEED")
        assertEquals(NumberValue(0.0), flow.first())

        val observed = Channel<NumberValue>(capacity = 8)
        val collector = launch {
            flow.collect { value ->
                if (value is NumberValue) observed.send(value)
            }
        }
        kotlinx.coroutines.yield()

        // The replayed last-known-good value arrives first — that is the guarantee the
        // replay-1 buffer replaces StateFlow's current value with, and it is NOT a
        // duplicate delivery of a new observation.
        assertEquals(NumberValue(0.0), withTimeout(5_000) { observed.receive() })

        // Three real observations, the middle one repeating a value the stream already
        // carried. All three must arrive: the analytics layer samples on TIME, and a
        // conflated duplicate would silently delete a sample.
        for (speed in listOf(8.0f, 0.0f, 8.0f)) {
            withTimeout(5_000) {
                env.hardware.injectPropertyValue(
                    VehiclePropertyIds.PERF_VEHICLE_SPEED,
                    AaosAreaIds.GLOBAL,
                    speed,
                )
            }
            assertEquals(NumberValue(speed.toDouble()), withTimeout(5_000) { observed.receive() })
        }
        assertEquals(NumberValue(8.0), env.adapter.getProperty("VEHICLE_SPEED"))
        collector.cancel()
    }

    /**
     * The powertrain reads the Sprint-30 analytics pass added must come off the adapter as
     * the RAW VHAL types — gear as its integer code, not a name. Labelling a code is the
     * presentation layer's job, and this is where a coercion would creep in.
     */
    @Test
    fun `powertrain reads return the raw VHAL values including the gear code`() {
        val env = Sprint3VehicleTestEnvironment()

        assertEquals(NumberValue(800.0), env.adapter.getProperty("ENGINE_RPM"))
        // ADR-094: the adapter returns the RAW platform value — FUEL_LEVEL is millilitres; the
        // analytics provider states it as a percentage of the vehicle's own capacity.
        assertEquals(NumberValue(31_000.0), env.adapter.getProperty("FUEL_LEVEL"))
        assertEquals(NumberValue(50_000.0), env.adapter.getProperty("INFO_FUEL_CAPACITY"))
        assertEquals(NumberValue(4.0), env.adapter.getProperty("GEAR_SELECTION"))
        assertEquals(NumberValue(4.0), env.adapter.getProperty("IGNITION_STATE"))
    }

    /**
     * A powertrain property the vehicle does NOT publish must be discovered as unsupported
     * — never as a capability the dashboard then reads a zero from.
     */
    @Test
    fun `a powertrain binding the vehicle does not expose is discovered as unsupported`() {
        val withoutPowertrain = defaultFakeVhalConfigs()
            .filterNot { it.propertyId == VehiclePropertyIds.ENGINE_RPM }
        val env = Sprint3VehicleTestEnvironment(hardwareConfigs = withoutPowertrain)

        val capabilities = env.adapter.getCapabilities().associateBy { it.id }
        assertEquals(false, capabilities.getValue("ENGINE_RPM").supported)
        assertEquals(true, capabilities.getValue("VEHICLE_SPEED").supported)
    }

    @Test
    fun `subscribeToProperty for an unknown capability fails as CAPABILITY_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val error = assertFailsWith<VehicleAdapterException> {
            env.adapter.subscribeToProperty("NOT_A_THING")
        }
        assertEquals(ErrorType.CAPABILITY_ERROR, error.error.type)
    }

    @Test
    fun `subscribeToProperty fails closed when the manager refuses the registration`() {
        val env = Sprint3VehicleTestEnvironment()
        val refusingManager = object : CarPropertyManager() {
            override fun getPropertyList(): MutableList<android.car.hardware.CarPropertyConfig<*>> =
                env.manager.getPropertyList()

            override fun getProperty(
                valueClass: Class<*>,
                propertyId: Int,
                areaId: Int,
            ): android.car.hardware.CarPropertyValue<*> =
                env.manager.getProperty(valueClass, propertyId, areaId)

            override fun registerCallback(
                callback: CarPropertyEventCallback,
                propertyId: Int,
                updateRateHz: Float,
            ): Boolean = false
        }
        val adapter = AaosVehicleAdapter(
            managerProvider = { refusingManager },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertEquals(ErrorType.VEHICLE_ERROR, error.error.type)
    }

    @Test
    fun `mistyped change-callback payload is dropped fail-closed and a conforming one still flows`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        var registered: CarPropertyEventCallback? = null
        // Manager that forwards discovery/reads to the fake but hands the raw callback to
        // the test, so a deliberately WRONG-TYPED CarPropertyValue can be delivered exactly
        // as a misbehaving VHAL change callback would deliver it (no typed-getProperty
        // class check protects this path).
        val capturingManager = object : CarPropertyManager() {
            override fun getPropertyList() = env.manager.getPropertyList()
            override fun getProperty(
                valueClass: Class<*>,
                propertyId: Int,
                areaId: Int,
            ) = env.manager.getProperty(valueClass, propertyId, areaId)
            override fun registerCallback(
                callback: CarPropertyEventCallback,
                propertyId: Int,
                updateRateHz: Float,
            ): Boolean {
                registered = callback
                return true
            }
        }
        val adapter = AaosVehicleAdapter(
            managerProvider = { capturingManager },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )
        val flow = adapter.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        assertEquals(NumberValue(22.0), flow.first())

        val events = Channel<VehicleEvent>(capacity = 8)
        val collector = launch { adapter.events.collect { events.send(it) } }
        kotlinx.coroutines.yield()

        // A String payload on a FLOAT capability must NOT cross into :domain: no flow
        // update, no VehicleEvent (fail-closed drop, never a fabricated default).
        registered!!.onChangeEvent(
            CarPropertyValue(
                propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                status = CarPropertyValue.STATUS_AVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = "not a float",
            ),
        )
        kotlinx.coroutines.yield()
        assertEquals(NumberValue(22.0), flow.first(), "mistyped payload must not poison the flow")
        assertNull(
            events.tryReceive().getOrNull(),
            "mistyped callback payload must not emit a VehicleEvent",
        )

        // A conforming payload still flows normally.
        registered.onChangeEvent(
            CarPropertyValue(
                propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                status = CarPropertyValue.STATUS_AVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = 25.0f,
            ),
        )
        val event = withTimeout(5_000) { events.receive() }
        assertEquals("HVAC_TEMPERATURE_CONTROL", event.propertyId)
        assertEquals(NumberValue(25.0), event.value)
        assertEquals(NumberValue(25.0), flow.first())
        collector.cancel()
    }

    /**
     * ADR-108: registerCallback subscribes the whole property, so CarService delivers EVERY area's
     * change on one callback. The passenger seat's temperature (SEAT_ROW_1_RIGHT = 0x0004) is not the
     * driver-side capability's observation: it must not update the flow, must not be published as a
     * HVAC_TEMPERATURE_CONTROL event (which a verifier or the dashboard would take as the driver's),
     * and the driver-side read stays the driver's value.
     */
    @Test
    fun `another seat's temperature change neither updates nor verifies the driver-side value`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        var registered: CarPropertyEventCallback? = null
        val capturingManager = object : CarPropertyManager() {
            override fun getPropertyList() = env.manager.getPropertyList()
            override fun getProperty(
                valueClass: Class<*>,
                propertyId: Int,
                areaId: Int,
            ) = env.manager.getProperty(valueClass, propertyId, areaId)
            override fun registerCallback(
                callback: CarPropertyEventCallback,
                propertyId: Int,
                updateRateHz: Float,
            ): Boolean {
                registered = callback
                return true
            }
        }
        val adapter = AaosVehicleAdapter(
            managerProvider = { capturingManager },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )
        val flow = adapter.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        assertEquals(NumberValue(22.0), flow.first())

        val events = Channel<VehicleEvent>(capacity = 8)
        val collector = launch { adapter.events.collect { events.send(it) } }
        val errors = Channel<com.aurocopilot.domain.VehicleError>(capacity = 8)
        val errorCollector = launch { adapter.subscriptionErrors.collect { errors.send(it) } }
        kotlinx.coroutines.yield()

        val passengerSide = 0x0004
        registered!!.onChangeEvent(
            CarPropertyValue(
                propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                areaId = passengerSide,
                status = CarPropertyValue.STATUS_AVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = 18.0f,
            ),
        )
        // Another area's unavailable status is not this capability's error either.
        registered.onChangeEvent(
            CarPropertyValue(
                propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                areaId = passengerSide,
                status = CarPropertyValue.STATUS_UNAVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = 0.0f,
            ),
        )
        kotlinx.coroutines.yield()
        assertEquals(NumberValue(22.0), flow.first(), "the passenger seat must not move the driver-side flow")
        assertNull(events.tryReceive().getOrNull(), "the passenger seat must not be published as the driver's event")
        assertNull(errors.tryReceive().getOrNull(), "the passenger seat's status is not this capability's error")
        assertEquals(NumberValue(22.0), adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))

        // The driver's own area still flows.
        registered.onChangeEvent(
            CarPropertyValue(
                propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                status = CarPropertyValue.STATUS_AVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = 24.0f,
            ),
        )
        val event = withTimeout(5_000) { events.receive() }
        assertEquals("HVAC_TEMPERATURE_CONTROL", event.propertyId)
        assertEquals(NumberValue(24.0), event.value)
        assertEquals(NumberValue(24.0), flow.first())
        collector.cancel()
        errorCollector.cancel()
    }

    @Test
    fun `subscription error dropped on buffer exhaustion is counted and the value stream is untouched`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        var registered: CarPropertyEventCallback? = null
        // Manager that forwards discovery/reads to the fake but hands the raw callback to
        // the test, so CarService-reported onErrorEvent can be delivered exactly as the
        // platform would deliver it.
        val capturingManager = object : CarPropertyManager() {
            override fun getPropertyList() = env.manager.getPropertyList()
            override fun getProperty(
                valueClass: Class<*>,
                propertyId: Int,
                areaId: Int,
            ) = env.manager.getProperty(valueClass, propertyId, areaId)
            override fun registerCallback(
                callback: CarPropertyEventCallback,
                propertyId: Int,
                updateRateHz: Float,
            ): Boolean {
                registered = callback
                return true
            }
        }
        // Deterministic simulation of a saturated subscription-error SharedFlow buffer
        // (ADR-019 D1 disclaims buffer/replay guarantees, so saturation itself is legal):
        // the first error still emits (tryEmit == true), every later one is refused
        // (tryEmit == false) — the exact condition a full buffer produces, without racing
        // a slow collector against the real buffer.
        val bufferFull = java.util.concurrent.atomic.AtomicBoolean(false)
        val adapter = AaosVehicleAdapter(
            managerProvider = { capturingManager },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
            tryEmitSubscriptionErrorOverride = { !bufferFull.get() },
        )
        val flow = adapter.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        assertEquals(NumberValue(22.0), flow.first())
        assertEquals(0L, adapter.droppedSubscriptionErrorCount, "no drops before saturation")

        // First CarService-reported error: the buffer still has room, the error emits and
        // is NOT counted as dropped.
        registered!!.onErrorEvent(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT)
        assertEquals(0L, adapter.droppedSubscriptionErrorCount)

        // Buffer saturated: subsequent errors are dropped from the stream, but the drop is
        // OBSERVABLE — the monotonic counter increments, never a silent failure.
        bufferFull.set(true)
        registered.onErrorEvent(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT)
        registered.onErrorEvent(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT)
        registered.onErrorEvent(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT)
        assertEquals(3L, adapter.droppedSubscriptionErrorCount, "every refused emission is counted")

        // The value stream is untouched by any of it: the last-known-good value is
        // retained, never fabricated, never replaced by an error.
        kotlinx.coroutines.yield()
        assertEquals(NumberValue(22.0), flow.first(), "last-known-good value must be untouched")
    }
}
