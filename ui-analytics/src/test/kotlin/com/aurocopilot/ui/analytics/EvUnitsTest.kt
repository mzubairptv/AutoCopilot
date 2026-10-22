package com.aurocopilot.ui.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Rung 2 (ADR-083, ADR-070 ACR-E): the EV field conversions — one named test per
 * conversion, the source unit in the name, per the port rule.
 */
class EvUnitsTest {

    @Test
    fun `battery percentage divides by the RUNTIME capacity - never a compile-time constant`() {
        assertEquals(73, EvUnits.batteryPercent(batteryLevelWattHours = 109_500.0, capacityWattHoursWhenNew = 150_000.0))
        // The divisor is whatever the runtime read says, not the reference vehicle's 150 kWh.
        assertEquals(50, EvUnits.batteryPercent(50_000.0, 100_000.0))
    }

    @Test
    fun `a zero or negative or NaN capacity is a typed rejection - no fabricated percentage`() {
        // 0 capacity would divide by zero.
        assertFailsWith<IllegalArgumentException> {
            EvUnits.batteryPercent(batteryLevelWattHours = 10_000.0, capacityWattHoursWhenNew = 0.0)
        }
        // Negative capacity would flip the sign of the percentage.
        assertFailsWith<IllegalArgumentException> {
            EvUnits.batteryPercent(batteryLevelWattHours = 10_000.0, capacityWattHoursWhenNew = -150_000.0)
        }
        // NaN capacity would fabricate NaN percentage.
        assertFailsWith<IllegalArgumentException> {
            EvUnits.batteryPercent(batteryLevelWattHours = 10_000.0, capacityWattHoursWhenNew = Double.NaN)
        }
    }

    @Test
    fun `a battery level above its capacity or below zero is refused, never clamped (ADR-094)`() {
        kotlin.test.assertFailsWith<IllegalArgumentException> { EvUnits.batteryPercent(160_000.0, 150_000.0) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { EvUnits.batteryPercent(-5_000.0, 150_000.0) }
        // Inside the half-point band a full battery still reads 100.
        assertEquals(100, EvUnits.batteryPercent(150_400.0, 150_000.0))
    }

    @Test
    fun `mW to kW is sign-preserving - discharge is never shown as charging speed`() {
        assertEquals(11.0, EvUnits.milliwattsToKilowatts(11_000_000.0), 0.000_001)
        assertEquals(-4.5, EvUnits.milliwattsToKilowatts(-4_500_000.0), 0.000_001)
        assertTrue(EvUnits.isDischarging(-4_500_000.0))
        assertFalse(EvUnits.isDischarging(11_000_000.0))
    }

    @Test
    fun `Wh to kWh keeps the exact named divisor`() {
        assertEquals(75.0, EvUnits.wattHoursToKilowattHours(75_000.0), 0.000_001)
        assertEquals(0.15, EvUnits.wattHoursToKilowattHours(150.0), 0.000_001)
    }
}
