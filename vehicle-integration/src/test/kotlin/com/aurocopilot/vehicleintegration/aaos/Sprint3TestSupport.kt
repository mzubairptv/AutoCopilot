package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ToleranceConfiguration
import com.aurocopilot.domain.VerificationEngine
import com.aurocopilot.vehicleintegration.MockPermissionState
import java.time.Instant
import java.util.UUID

/**
 * Shared deterministic fixtures for the Sprint 3 vehicle-adapter / emulator-layer tests
 * (Phase 0.2 Part 26: "Vehicle Adapter Tests" and "Mock VHAL Tests" rungs are deterministic
 * JVM tests — the SLM is nowhere near this suite, per the Part 26 isolation strategy).
 */

/** Deterministic time: every tick advances one millisecond; nanos derive from the clock. */
internal class DeterministicClock(startMillis: Long = 1_700_000_000_000L) {
    private var millis: Long = startMillis

    fun tickMillis(): Instant = Instant.ofEpochMilli(millis).also { millis += 1 }

    fun nanos(): Long = millis * 1_000_000L
}

/** Deterministic UUID source: counter-based, unique within the process. */
internal class SequentialIds {
    private var counter: Long = 0

    fun next(): UUID = UUID(0x5E3E700000000000L + counter, counter).also { counter += 1 }
}

internal fun defaultFakeVhalConfigs(): List<FakeVhalProperty> = listOf(
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
        areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ_WRITE,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.HVAC_POWER_ON,
        areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
        valueType = FakeVhalValueType.BOOLEAN,
        access = FakeVhalAccess.READ_WRITE,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.HVAC_FAN_SPEED,
        areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
        valueType = FakeVhalValueType.INT,
        access = FakeVhalAccess.READ_WRITE,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.PERF_VEHICLE_SPEED,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.ENGINE_RPM,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.FUEL_LEVEL,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.INFO_FUEL_CAPACITY,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.GEAR_SELECTION,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.INT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.IGNITION_STATE,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.INT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.FUEL_LEVEL_LOW,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.BOOLEAN,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.RANGE_REMAINING,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.ENGINE_OIL_LEVEL,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.INT,
        access = FakeVhalAccess.READ,
    ),
    // Vendor context bindings (Rung 1, ACR-070 ACR-B): ambient temperature (global) and the
    // HVAC current-temperature read (driver seat), both float READs the image publishes.
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_CURRENT,
        areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    // EV energy set (Rung 2, ACR-E): the fake VHAL plays the EV scenario so the JVM suite
    // proves the read path end to end — the real API-35 image does NOT publish these, where
    // they discover supported=false by design.
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.EV_BATTERY_LEVEL,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.EV_CHARGE_PORT_CONNECTED,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.BOOLEAN,
        access = FakeVhalAccess.READ,
    ),
    FakeVhalProperty(
        propertyId = VehiclePropertyIds.EV_BATTERY_INSTANTANEOUS_CHARGE_RATE,
        areaId = AaosAreaIds.GLOBAL,
        valueType = FakeVhalValueType.FLOAT,
        access = FakeVhalAccess.READ,
    ),
)

/** Deterministic seed values (22.0 Celsius-equivalent, power off, fan 3, speed 0). */
internal fun defaultFakeVhalValues(): Map<FakeVehicleHardware.AreaKey, Any> = mapOf(
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.HVAC_TEMPERATURE_SET,
        AaosAreaIds.SEAT_ROW_1_LEFT,
    ) to 22.0f,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.HVAC_POWER_ON,
        AaosAreaIds.SEAT_ROW_1_LEFT,
    ) to false,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.HVAC_FAN_SPEED,
        AaosAreaIds.SEAT_ROW_1_LEFT,
    ) to 3,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.PERF_VEHICLE_SPEED,
        AaosAreaIds.GLOBAL,
    ) to 0.0f,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.ENGINE_RPM,
        AaosAreaIds.GLOBAL,
    ) to 800.0f,
    // ADR-094: AOSP FUEL_LEVEL is millilitres. 31 L of a 50 L tank = the 62% this fixture always meant.
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.FUEL_LEVEL,
        AaosAreaIds.GLOBAL,
    ) to 31_000.0f,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.INFO_FUEL_CAPACITY,
        AaosAreaIds.GLOBAL,
    ) to 50_000.0f,
    // VehicleGear.REVERSE (4) — the raw VHAL code, not a label: labelling is presentation's
    // job, via GearLabels the unknown-rejecting decode table. (The comment used to say PARK:
    // VehicleGear.PARK is 8, caught in the Rung-2 comment audit.)
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.GEAR_SELECTION,
        AaosAreaIds.GLOBAL,
    ) to 4,
    // VehicleIgnitionState.ON (4). The value used to be 2, which is OFF, under an "ON" comment.
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.IGNITION_STATE,
        AaosAreaIds.GLOBAL,
    ) to 4,
    // The platform's own low-fuel warning, not raised at 62%.
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.FUEL_LEVEL_LOW,
        AaosAreaIds.GLOBAL,
    ) to false,
    // The vehicle's own range estimate (metres) and oil level (VehicleOilLevel.NORMAL).
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.RANGE_REMAINING,
        AaosAreaIds.GLOBAL,
    ) to 412_000.0f,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.ENGINE_OIL_LEVEL,
        AaosAreaIds.GLOBAL,
    ) to 2,
    // Vendor context bindings (Rung 1, ACR-070 ACR-B): ambient temperature (global) and
    // the HVAC current-temperature read (driver seat) — both float properties exposed by
    // the fake VHAL, so DEFAULT-catalog discovery reports them supported.
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE,
        AaosAreaIds.GLOBAL,
    ) to 18.5f,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.HVAC_TEMPERATURE_CURRENT,
        AaosAreaIds.SEAT_ROW_1_LEFT,
    ) to 21.5f,
    // EV scenario seeds (Rung 2): plugged in and charging at +6 kW, 73% of a 150 kWh pack.
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.EV_BATTERY_LEVEL,
        AaosAreaIds.GLOBAL,
    ) to 109_500.0f,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY,
        AaosAreaIds.GLOBAL,
    ) to 150_000.0f,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.EV_CHARGE_PORT_CONNECTED,
        AaosAreaIds.GLOBAL,
    ) to true,
    FakeVehicleHardware.AreaKey(
        VehiclePropertyIds.EV_BATTERY_INSTANTANEOUS_CHARGE_RATE,
        AaosAreaIds.GLOBAL,
    ) to 6_000_000.0f,
)

/**
 * The dev/emulator permission model (feasibility §14): the locally-built image self-signs
 * the app as a priv-app with the HVAC (signature|privileged) allowlist entries, and the
 * dangerous-tier speed read is runtime-granted. A real locked-down commercial vehicle
 * would deny the privileged slice — that scenario is covered by tests using
 * [denyAllPermissionState].
 */
internal fun emulatorDevPermissionState(): PermissionState = MockPermissionState(
    systemSignedById = mapOf(
        "HVAC_TEMPERATURE_CONTROL" to true,
        "HVAC_POWER_CONTROL" to true,
        "HVAC_FAN_CONTROL" to true,
        // The oil level is signature|privileged; the self-signed dev image grants it.
        "ENGINE_OIL_LEVEL" to true,
        // ADR-094: RPM (CAR_ENGINE_DETAILED) and gear/ignition (CAR_POWERTRAIN) are
        // signature|privileged too; the self-signed dev image grants them the same way.
        "ENGINE_RPM" to true,
        "GEAR_SELECTION" to true,
        "IGNITION_STATE" to true,
        // Vendor context binding in the same HVAC permission family (signature|privileged);
        // the self-signed priv-app grants it the same way (Rung 1).
        "HVAC_TEMPERATURE_CURRENT" to true,
    ),
)

/** No grants at all: privileged unknown (fail-closed -> false), dangerous denied. */
internal fun denyAllPermissionState(): PermissionState = MockPermissionState(
    defaultGranted = false,
    defaultSystemSigned = false,
)

/** Fully wired deterministic environment: fake VHAL -> fake manager -> real adapter. */
internal class Sprint3VehicleTestEnvironment(
    permissionState: PermissionState = emulatorDevPermissionState(),
    hardwareConfigs: List<FakeVhalProperty> = defaultFakeVhalConfigs(),
    hardwareValues: Map<FakeVehicleHardware.AreaKey, Any> = defaultFakeVhalValues(),
    // Rung 1: tests that need an inline catalog (falsifying the vendor-table posture) inject
    // it here; the default stays the production DEFAULT catalog.
    capabilityCatalog: AaosCapabilityCatalog = AaosCapabilityCatalog.DEFAULT,
) {
    val clock = DeterministicClock()
    val ids = SequentialIds()
    val hardware: FakeVehicleHardware = FakeVehicleHardware(
        hardwareConfigs,
        // Drop seed values for properties the custom config set does not expose.
        hardwareValues.filterKeys { key ->
            hardwareConfigs.any { it.propertyId == key.propertyId && it.areaId == key.areaId }
        },
        clockNanos = { clock.nanos() },
    )
    val manager: FakeCarPropertyManager = FakeCarPropertyManager(hardware)
    val adapter: AaosVehicleAdapter = AaosVehicleAdapter(
        managerProvider = { manager },
        capabilityCatalog = capabilityCatalog,
        permissionState = permissionState,
        clock = { clock.tickMillis() },
        idGenerator = { ids.next() },
    )
    val registry: CapabilityRegistry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
    val policyEngine: com.aurocopilot.domain.PolicyEngine =
        com.aurocopilot.domain.PolicyEngine(
            registry,
            idGenerator = { ids.next() },
            clock = { clock.tickMillis() },
        )
    val verificationEngine: VerificationEngine = VerificationEngine(ToleranceConfiguration.PROVISIONAL)

    /** Builds a VehicleCommand carrying the environment's deterministic ids and clock. */
    fun getCommand(
        action: com.aurocopilot.domain.CommandAction,
        capability: String,
        argument: com.aurocopilot.domain.Value? = null,
        extraArgument: Pair<String, com.aurocopilot.domain.Value>? = null,
    ): com.aurocopilot.domain.VehicleCommand {
        val arguments: Map<String, com.aurocopilot.domain.Value> = when {
            argument == null -> emptyMap()
            extraArgument == null -> mapOf("value" to argument)
            else -> mapOf("value" to argument, extraArgument.first to extraArgument.second)
        }
        return com.aurocopilot.domain.VehicleCommand(
            schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
            commandId = ids.next(),
            correlationId = ids.next(),
            capability = capability,
            action = action,
            arguments = arguments,
            safetyClassification = com.aurocopilot.domain.SafetyClassification.COMFORT,
            authorizationRef = ids.next(),
            timestamp = clock.tickMillis(),
            timeout = 5_000,
        )
    }
}
