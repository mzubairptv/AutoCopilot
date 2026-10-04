package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Fake VHAL unit tests (Phase 0.2 Part 26 "Mock VHAL Tests" rung, VHAL-layer half): the
 * in-memory store, access rules, scenario faults, and panel-style injection — all pure
 * JVM, deterministic, no android.car involvement at this layer.
 */
class FakeVehicleHardwareTest {

    private val clock = DeterministicClock()

    private fun hardware(
        configs: List<FakeVhalProperty> = defaultFakeVhalConfigs(),
        values: Map<FakeVehicleHardware.AreaKey, Any> = defaultFakeVhalValues(),
    ): FakeVehicleHardware = FakeVehicleHardware(
        configs,
        // Seed values for properties a narrowed config set does not expose are dropped by
        // the fake itself, but a caller passing a filtered pair should not have to repeat
        // that: mirror Sprint3VehicleTestEnvironment so a "smaller vehicle" scenario states
        // only the configs it removed.
        values.filterKeys { key ->
            configs.any { it.propertyId == key.propertyId && it.areaId == key.areaId }
        },
        clockNanos = { clock.nanos() },
    )

    private val tempKey =
        FakeVehicleHardware.AreaKey(VehiclePropertyIds.HVAC_TEMPERATURE_SET, AaosAreaIds.SEAT_ROW_1_LEFT)

    private val speedKey =
        FakeVehicleHardware.AreaKey(VehiclePropertyIds.PERF_VEHICLE_SPEED, AaosAreaIds.GLOBAL)

    @Test
    fun `seeded property reads back its value with the observation timestamp`() {
        val vhal = hardware()
        val result = vhal.read(tempKey.propertyId, tempKey.areaId)
        assertEquals(22.0f, result.value)
        assertEquals(clock.nanos(), result.timestampNanos)
    }

    @Test
    fun `supported property without a seed reads as NOT_AVAILABLE (never a default value)`() {
        val vhal = hardware(values = emptyMap<FakeVehicleHardware.AreaKey, Any>())
        val error = assertFailsWith<FakeVhalException> {
            vhal.read(tempKey.propertyId, tempKey.areaId)
        }
        assertEquals(FakeVhalErrorCode.NOT_AVAILABLE, error.code)
    }

    @Test
    fun `unconfigured property reads as NOT_SUPPORTED (capability absent scripting)`() {
        val vhal = hardware(
            // Named by property id, not by position: a positional dropLast would silently
            // unconfigure whatever binding was appended last.
            configs = defaultFakeVhalConfigs()
                .filterNot { it.propertyId == VehiclePropertyIds.PERF_VEHICLE_SPEED },
        )
        val error = assertFailsWith<FakeVhalException> {
            vhal.read(speedKey.propertyId, speedKey.areaId)
        }
        assertEquals(FakeVhalErrorCode.NOT_SUPPORTED, error.code)
    }

    @Test
    fun `write updates the store and notifies subscribers synchronously`() {
        val vhal = hardware()
        val seen = mutableListOf<Pair<Int, Any>>()
        vhal.subscribe { propertyId, _, value, _ -> seen.add(propertyId to value) }

        vhal.write(tempKey.propertyId, tempKey.areaId, 24.0f)

        assertEquals(24.0f, vhal.read(tempKey.propertyId, tempKey.areaId).value)
        assertEquals(listOf<Pair<Int, Any>>(tempKey.propertyId to 24.0f), seen)
    }

    @Test
    fun `write to a read-only property is rejected (VHAL access rule)`() {
        val vhal = hardware()
        val error = assertFailsWith<FakeVhalException> {
            vhal.write(speedKey.propertyId, speedKey.areaId, 55.0f)
        }
        assertEquals(FakeVhalErrorCode.NOT_SUPPORTED, error.code)
        assertEquals(0.0f, vhal.read(speedKey.propertyId, speedKey.areaId).value)
    }

    @Test
    fun `write with a wrongly-typed value is rejected as INVALID_ARGUMENT`() {
        val vhal = hardware()
        val error = assertFailsWith<IllegalArgumentException> {
            vhal.write(tempKey.propertyId, tempKey.areaId, "hot")
        }
        assertTrue(error.message!!.contains("does not match configured FLOAT"))
    }

    @Test
    fun `panel injection bypasses access rules but never existence or type rules`() {
        val vhal = hardware()
        // Panel CAN push a value into a read-only property (panel edits override).
        vhal.injectPropertyValue(speedKey.propertyId, speedKey.areaId, 55.0f)
        assertEquals(55.0f, vhal.read(speedKey.propertyId, speedKey.areaId).value)

        // Panel CANNOT invent a property or push a wrong type (fail-closed scripting).
        assertFailsWith<FakeVhalException> {
            vhal.injectPropertyValue(999999, AaosAreaIds.GLOBAL, 1.0f)
        }
        assertFailsWith<IllegalArgumentException> {
            vhal.injectPropertyValue(tempKey.propertyId, tempKey.areaId, 42)
        }
    }

    @Test
    fun `scripted NOT_AVAILABLE fault fails reads and writes until cleared`() {
        val vhal = hardware()
        vhal.setFault(tempKey.propertyId, FakeVhalFault.NOT_AVAILABLE)

        val readError = assertFailsWith<FakeVhalException> {
            vhal.read(tempKey.propertyId, tempKey.areaId)
        }
        assertEquals(FakeVhalErrorCode.NOT_AVAILABLE, readError.code)

        val writeError = assertFailsWith<FakeVhalException> {
            vhal.write(tempKey.propertyId, tempKey.areaId, 25.0f)
        }
        assertEquals(FakeVhalErrorCode.NOT_AVAILABLE, writeError.code)

        vhal.setFault(tempKey.propertyId, null)
        assertEquals(22.0f, vhal.read(tempKey.propertyId, tempKey.areaId).value)
    }

    @Test
    fun `scripted INTERNAL_ERROR fault surfaces as INTERNAL_ERROR`() {
        val vhal = hardware()
        vhal.setFault(tempKey.propertyId, FakeVhalFault.INTERNAL_ERROR)
        val error = assertFailsWith<FakeVhalException> {
            vhal.read(tempKey.propertyId, tempKey.areaId)
        }
        assertEquals(FakeVhalErrorCode.INTERNAL_ERROR, error.code)
    }

    @Test
    fun `fault scripting on an unknown property is rejected`() {
        val vhal = hardware()
        assertFailsWith<IllegalArgumentException> {
            vhal.setFault(999999, FakeVhalFault.INTERNAL_ERROR)
        }
    }

    @Test
    fun `unsubscribe stops change notifications`() {
        val vhal = hardware()
        val seen = mutableListOf<Any>()
        val listener: (Int, Int, Any, Long) -> Unit = { _, _, value, _ -> seen.add(value) }
        vhal.subscribe(listener)
        vhal.unsubscribe(listener)

        vhal.write(tempKey.propertyId, tempKey.areaId, 26.0f)

        assertTrue(seen.isEmpty())
    }

    // ---- property identity is (propertyId, areaId) — the VHAL access rule is per-area ----

    @Test
    fun `a property configured at one area is invisible at another (read, write, and inject all fail NOT_SUPPORTED)`() {
        val vhal = hardware()
        val wrongArea = FakeVehicleHardware.AreaKey(tempKey.propertyId, AaosAreaIds.GLOBAL)

        val readError = assertFailsWith<FakeVhalException> { vhal.read(wrongArea.propertyId, wrongArea.areaId) }
        assertEquals(FakeVhalErrorCode.NOT_SUPPORTED, readError.code)

        val writeError = assertFailsWith<FakeVhalException> {
            vhal.write(wrongArea.propertyId, wrongArea.areaId, 24.0f)
        }
        assertEquals(FakeVhalErrorCode.NOT_SUPPORTED, writeError.code)

        val injectError = assertFailsWith<FakeVhalException> {
            vhal.injectPropertyValue(wrongArea.propertyId, wrongArea.areaId, 24.0f)
        }
        assertEquals(FakeVhalErrorCode.NOT_SUPPORTED, injectError.code)

        // The correctly-addressed property is untouched by all three attempts.
        assertEquals(22.0f, vhal.read(tempKey.propertyId, tempKey.areaId).value)
    }

    // ---- construction-time validation (fail-closed scripting surface) ----

    @Test
    fun `an initial value for an unconfigured property is rejected at construction`() {
        assertFailsWith<IllegalArgumentException> {
            FakeVehicleHardware(
                defaultFakeVhalConfigs(),
                mapOf(FakeVehicleHardware.AreaKey(999999, AaosAreaIds.GLOBAL) to 1.0f),
                clockNanos = { clock.nanos() },
            )
        }
    }

    @Test
    fun `a wrongly-typed initial value is rejected at construction`() {
        assertFailsWith<IllegalArgumentException> {
            FakeVehicleHardware(
                defaultFakeVhalConfigs(),
                mapOf(tempKey to "22"), // FLOAT property, String seed
                clockNanos = { clock.nanos() },
            )
        }
    }

    @Test
    fun `an empty config list and duplicate configs are rejected at construction`() {
        assertFailsWith<IllegalArgumentException> {
            FakeVehicleHardware(emptyList(), clockNanos = { clock.nanos() })
        }
        assertFailsWith<IllegalArgumentException> {
            FakeVehicleHardware(
                defaultFakeVhalConfigs() + defaultFakeVhalConfigs().first(), // duplicate temp config
                defaultFakeVhalValues(),
                clockNanos = { clock.nanos() },
            )
        }
    }

    // ---- subscription lifecycle: idempotence ----

    @Test
    fun `subscribing the same listener twice notifies it once per change (idempotent registration)`() {
        val vhal = hardware()
        val seen = mutableListOf<Any>()
        val listener: (Int, Int, Any, Long) -> Unit = { _, _, value, _ -> seen.add(value) }
        vhal.subscribe(listener)
        vhal.subscribe(listener)

        vhal.write(tempKey.propertyId, tempKey.areaId, 25.0f)

        assertEquals(listOf<Any>(25.0f), seen)
    }
}
