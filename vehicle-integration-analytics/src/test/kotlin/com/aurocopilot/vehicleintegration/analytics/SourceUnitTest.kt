package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-094: a metric is stated in its own unit or not at all. AOSP FUEL_LEVEL is millilitres and
 * EV_BATTERY_LEVEL is watt-hours; both were headed for a "%" reading. They become a percentage only
 * as the vehicle's own amount over the vehicle's own capacity — and a unit nothing can convert is
 * left out rather than shown under the wrong name.
 */
class SourceUnitTest {

    private val now: Instant = Instant.parse("2026-01-01T00:00:00Z")

    private fun cap(id: String, unit: String?, type: CapabilityDataType = CapabilityDataType.FLOAT, supported: Boolean = true) =
        VehicleCapability(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = id,
            category = "POWERTRAIN",
            readable = true,
            writable = false,
            supported = supported,
            protectionLevel = ProtectionLevel.DANGEROUS,
            safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
            grantableToThisApp = true,
            dataType = type,
            unit = unit,
            source = CapabilitySource.SYSTEM,
        )

    private fun provider(capabilities: List<VehicleCapability>, values: Map<String, Value>) =
        AdapterVehicleDataProvider(MockVehicleAdapter(capabilities = capabilities, initialValues = values), clock = { now })

    private fun number(value: MetricValue): Double = ((value as MetricValue.Success).value as Value.NumberValue).v

    @Test
    fun `fuel in millilitres is stated as the vehicle's level over its own capacity`() {
        val p = provider(
            listOf(cap(MetricIds.FUEL_LEVEL, "mL"), cap("INFO_FUEL_CAPACITY", "mL")),
            mapOf(MetricIds.FUEL_LEVEL to Value.NumberValue(31_000.0), "INFO_FUEL_CAPACITY" to Value.NumberValue(50_000.0)),
        )
        val descriptor = p.getAvailableMetrics().single { it.id == MetricIds.FUEL_LEVEL }
        assertEquals("%", descriptor.unit)
        assertEquals(62.0, number(p.readMetric(MetricIds.FUEL_LEVEL)), 1e-9)
        assertEquals(62.0, number(runBlocking { p.subscribeToMetric(MetricIds.FUEL_LEVEL).first() }), 1e-9)
    }

    @Test
    fun `fuel in millilitres with no readable capacity is not offered and never read as a percentage`() {
        for (capacity in listOf(null, cap("INFO_FUEL_CAPACITY", "mL", supported = false), cap("INFO_FUEL_CAPACITY", "L"))) {
            val p = provider(
                listOfNotNull(cap(MetricIds.FUEL_LEVEL, "mL"), capacity),
                mapOf(MetricIds.FUEL_LEVEL to Value.NumberValue(31_000.0), "INFO_FUEL_CAPACITY" to Value.NumberValue(50.0)),
            )
            assertNull(p.getAvailableMetrics().firstOrNull { it.id == MetricIds.FUEL_LEVEL }, "capacity=$capacity")
            assertIs<MetricValue.Error>(p.readMetric(MetricIds.FUEL_LEVEL), "capacity=$capacity")
        }
    }

    @Test
    fun `an unusable capacity or a level above it is refused, never clamped to full`() {
        for ((level, capacity) in listOf(31_000.0 to 0.0, 60_000.0 to 50_000.0, -5.0 to 50_000.0)) {
            val p = provider(
                listOf(cap(MetricIds.FUEL_LEVEL, "mL"), cap("INFO_FUEL_CAPACITY", "mL")),
                mapOf(MetricIds.FUEL_LEVEL to Value.NumberValue(level), "INFO_FUEL_CAPACITY" to Value.NumberValue(capacity)),
            )
            assertIs<MetricValue.Error>(p.readMetric(MetricIds.FUEL_LEVEL), "level=$level capacity=$capacity")
        }
    }

    @Test
    fun `a source already in percent (the simulator) passes through unchanged`() {
        val p = provider(listOf(cap(MetricIds.FUEL_LEVEL, "%")), mapOf(MetricIds.FUEL_LEVEL to Value.NumberValue(41.0)))
        assertEquals(41.0, number(p.readMetric(MetricIds.FUEL_LEVEL)))
    }

    @Test
    fun `an EV battery in watt-hours is stated over the vehicle's own capacity`() {
        val p = provider(
            listOf(cap(MetricIds.EV_BATTERY_LEVEL, "Wh"), cap("INFO_EV_BATTERY_CAPACITY", "Wh")),
            mapOf(MetricIds.EV_BATTERY_LEVEL to Value.NumberValue(30_000.0), "INFO_EV_BATTERY_CAPACITY" to Value.NumberValue(75_000.0)),
        )
        assertEquals(40.0, number(p.readMetric(MetricIds.EV_BATTERY_LEVEL)), 1e-9)
        // The capacity itself is now discovered under the catalog's id (it never was before).
        assertTrue(p.getAvailableMetrics().any { it.id == MetricIds.EV_BATTERY_CAPACITY })
    }

    @Test
    fun `a unit nothing converts is left out rather than shown under the metric's unit`() {
        // Speed is stated in m/s; a source in km/h has no conversion here, so it is not offered.
        val p = provider(listOf(cap(MetricIds.VEHICLE_SPEED, "km/h")), mapOf(MetricIds.VEHICLE_SPEED to Value.NumberValue(50.0)))
        assertNull(p.getAvailableMetrics().firstOrNull { it.id == MetricIds.VEHICLE_SPEED })
        assertIs<MetricValue.Error>(p.readMetric(MetricIds.VEHICLE_SPEED))
    }

    @Test
    fun `the charge rate binds the catalog's capability, in milliwatts`() {
        val p = provider(
            listOf(cap("EV_BATTERY_INSTANTANEOUS_CHARGE_RATE", "mW")),
            mapOf("EV_BATTERY_INSTANTANEOUS_CHARGE_RATE" to Value.NumberValue(7_400_000.0)),
        )
        val descriptor = p.getAvailableMetrics().single { it.id == MetricIds.EV_INSTANTANEOUS_CHARGE_RATE }
        assertEquals("mW", descriptor.unit)
        assertEquals(7_400_000.0, number(p.readMetric(MetricIds.EV_INSTANTANEOUS_CHARGE_RATE)))
    }
}
