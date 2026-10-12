package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.analytics.MetricIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests (Phase 16).
 *
 * Every conversion the product offers is applied here, by code, and each case is written
 * from the DEFINED factor rather than from a remembered answer — 1 mile is exactly
 * 1.609344 km, and a test that hard-codes 1.6093 would pass while the product drifted.
 */
class UnitsTest {

    @Test
    fun `range is stated as a distance and the oil level as a code, in both unit systems`() {
        assertEquals("km", Units.METRIC.unitFor(MetricIds.RANGE_REMAINING))
        assertEquals("mi", Units.IMPERIAL.unitFor(MetricIds.RANGE_REMAINING))
        assertNull(Units.METRIC.unitFor(MetricIds.ENGINE_OIL_LEVEL))
        assertEquals("L/h", Units.METRIC.unitFor(MetricIds.ENGINE_FUEL_RATE))
    }

    @Test
    fun `metric conversion is the identity in the metric system`() {
        assertEquals(42.0, Units.METRIC.distanceKmToDisplay(42.0))
        assertEquals(42.0, Units.METRIC.speedKphToDisplay(42.0))
        assertEquals(90.0, Units.METRIC.celsiusToDisplay(90.0))
        assertEquals(7.5, Units.METRIC.fuelPer100KmToDisplay(7.5))
    }

    @Test
    fun `imperial distance and speed use the defined mile factor`() {
        assertEquals(1.0 / Units.MILES_TO_KM, Units.IMPERIAL.distanceKmToDisplay(1.0), 1e-12)
        assertEquals(Units.MILES_TO_KM, Units.IMPERIAL.distanceDisplayToKm(1.0), 1e-12)
        assertEquals(100.0 / Units.MILES_TO_KM, Units.IMPERIAL.speedKphToDisplay(100.0), 1e-12)
        assertEquals(Units.MILES_TO_KM, Units.IMPERIAL.speedDisplayToKph(1.0), 1e-12)
    }

    @Test
    fun `every imperial conversion round-trips back to the stored metric value`() {
        val stored = listOf(0.7, 5.0, 62.1, 184.6)
        stored.forEach { km ->
            assertEquals(km, Units.IMPERIAL.distanceDisplayToKm(Units.IMPERIAL.distanceKmToDisplay(km)), 1e-9)
            assertEquals(km, Units.IMPERIAL.speedDisplayToKph(Units.IMPERIAL.speedKphToDisplay(km)), 1e-9)
        }
    }

    @Test
    fun `celsius and fahrenheit convert in both directions`() {
        assertEquals(32.0, Units.IMPERIAL.celsiusToDisplay(0.0), 1e-12)
        assertEquals(212.0, Units.IMPERIAL.celsiusToDisplay(100.0), 1e-12)
        assertEquals(0.0, Units.METRIC.fahrenheitToDisplay(32.0), 1e-12)
        assertEquals(100.0, Units.METRIC.fahrenheitToDisplay(212.0), 1e-12)
    }

    @Test
    fun `L-per-100km and km-per-litre are inverses, in both directions`() {
        val per100Km = 7.5
        val kmPerLitre = Units.METRIC.per100KmToKmPerLitre(per100Km)
        assertEquals(100.0 / 7.5, kmPerLitre, 1e-12)
        assertEquals(per100Km, Units.METRIC.kmPerLitreToPer100Km(kmPerLitre), 1e-12)
    }

    @Test
    fun `a zero or negative consumption never produces an infinite MPG figure`() {
        // The inversion divides; the guard is what stops a missing measurement from being
        // rendered as the most efficient car on the road.
        assertEquals(0.0, Units.METRIC.per100KmToKmPerLitre(0.0))
        assertEquals(0.0, Units.METRIC.per100KmToKmPerLitre(-1.0))
        assertEquals(0.0, Units.IMPERIAL.fuelPer100KmToDisplay(0.0))
        assertEquals(0.0, Units.METRIC.kmPerLitreToPer100Km(0.0))
    }

    @Test
    fun `display rounding follows the MAGNITUDE, not the unit`() {
        assertEquals("4", Units.formatNumber(4.0))
        assertEquals("62.5", Units.formatNumber(62.5))
        assertEquals("100", Units.formatNumber(99.99))
        assertEquals("0.25", Units.formatNumber(0.25))
        assertEquals("1800", Units.formatNumber(1800.4))
        assertEquals("-3.5", Units.formatNumber(-3.5))
    }

    @Test
    fun `unit lookup names only real quantities`() {
        assertEquals("km/h", Units.METRIC.unitFor(MetricIds.VEHICLE_SPEED))
        assertEquals("mph", Units.IMPERIAL.unitFor(MetricIds.VEHICLE_SPEED))
        assertEquals("°C", Units.METRIC.unitFor(MetricIds.COOLANT_TEMP))
        assertEquals("°F", Units.IMPERIAL.unitFor(MetricIds.AMBIENT_TEMP))
        assertEquals("rpm", Units.METRIC.unitFor(MetricIds.ENGINE_RPM))
        assertEquals("%", Units.METRIC.unitFor(MetricIds.FUEL_LEVEL))
        // Codes are not quantities: giving them a unit is how "gear 4" becomes "4 km/h".
        assertNull(Units.METRIC.unitFor(MetricIds.GEAR_SELECTION))
        assertNull(Units.METRIC.unitFor(MetricIds.IGNITION_STATE))
        assertNull(Units.METRIC.unitFor("NOT_A_METRIC"))
    }

    @Test
    fun `a stored preference name resolves, and an unreadable one falls back to the default`() {
        assertEquals(Units.IMPERIAL, Units.byName("IMPERIAL"))
        assertEquals(Units.IMPERIAL, Units.byName("imperial"))
        assertEquals(Units.METRIC, Units.byName(null))
        assertEquals(Units.METRIC, Units.byName("FURLONGS"))
        assertEquals(Units.METRIC, Units.DEFAULT)
        assertEquals(2, Units.ALL.size)
        assertEquals(listOf("METRIC", "IMPERIAL"), Units.ALL.map { it.id })
    }

    @Test
    fun `m-per-second to km-per-hour uses the exact factor`() {
        assertEquals(36.0, 10.0 * Units.MPS_TO_KPH, 1e-12)
        assertTrue(Units.MPS_TO_KPH > 3.5)
    }
}