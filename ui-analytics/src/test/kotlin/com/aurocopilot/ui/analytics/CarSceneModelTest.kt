package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR-165: a part of the Home car is lit only by a current reading, and a warning on it only by the vehicle. */
class CarSceneModelTest {

    private val now: Instant = Instant.parse("2027-01-01T10:00:00Z")
    private val fresh = now.minusSeconds(2)
    private val old = now.minus(STALE_AFTER).minusSeconds(60)

    private fun metric(id: String, unit: String? = null) = MetricDescriptor(
        id = id, label = id, category = MetricCategory.POWERTRAIN, dataType = MetricDataType.FLOAT, unit = unit,
        propertyId = id, source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private fun n(v: Double, at: Instant = fresh) = MetricValue.Success(Value.NumberValue(v), at)

    private fun parts(metrics: List<MetricDescriptor>, readings: Map<String, MetricValue>, origin: VehicleDataOrigin? = VehicleDataOrigin.PLATFORM) =
        carParts(metrics, readings, origin, now).associateBy { it.part }

    @Test
    fun `a car that offers nothing keeps every part, dark and named`() {
        val scene = carParts(emptyList(), emptyMap(), VehicleDataOrigin.PLATFORM, now)
        assertEquals(CarPart.entries, scene.map { it.part })
        assertEquals(setOf(PartLight.DARK), scene.map { it.light }.toSet())
        assertEquals(setOf(DataStatus.UNSUPPORTED), scene.map { it.status }.toSet())
        assertEquals(CarPart.entries.size, scene.map(::carPartLabelRes).toSet().size)
    }

    @Test
    fun `current lights, stale dims, unread and failed stay dark`() {
        val all = listOf(MetricIds.AMBIENT_TEMP, MetricIds.HVAC_TEMPERATURE, MetricIds.COOLANT_TEMP, MetricIds.RANGE_REMAINING).map { metric(it) }
        val scene = parts(
            all,
            mapOf(
                MetricIds.AMBIENT_TEMP to n(0.0),
                MetricIds.HVAC_TEMPERATURE to n(22.0, old),
                MetricIds.COOLANT_TEMP to MetricValue.Unavailable("off", fresh),
            ),
        )
        assertEquals(PartLight.LIT, scene.getValue(CarPart.OUTSIDE).light, "0 degrees is a reading")
        assertEquals(PartLight.DIM, scene.getValue(CarPart.CABIN).light)
        assertEquals(PartLight.DARK, scene.getValue(CarPart.ENGINE).light)
        assertEquals(PartLight.DARK, scene.getValue(CarPart.RANGE).light, "offered but not read yet")
    }

    @Test
    fun `the tank is the battery only in a car with a battery level and no fuel level`() {
        val fuel = metric(MetricIds.FUEL_LEVEL, "%")
        val battery = metric(MetricIds.EV_BATTERY_LEVEL, "%")
        assertEquals(MetricIds.EV_BATTERY_LEVEL, parts(listOf(battery), emptyMap()).getValue(CarPart.ENERGY).metricId)
        assertEquals(MetricIds.FUEL_LEVEL, parts(listOf(battery, fuel), emptyMap()).getValue(CarPart.ENERGY).metricId)
        assertEquals(MetricIds.FUEL_LEVEL, parts(emptyList(), emptyMap()).getValue(CarPart.ENERGY).metricId)
    }

    @Test
    fun `the tank fills only to a percentage the car reports`() {
        fun level(unit: String?, reading: MetricValue?): Float? {
            val metrics = listOf(metric(MetricIds.FUEL_LEVEL, unit))
            return energyFraction(parts(metrics, reading?.let { mapOf(MetricIds.FUEL_LEVEL to it) }.orEmpty()).getValue(CarPart.ENERGY), reading)
        }
        assertEquals(0.41f, level("%", n(41.0)))
        assertEquals(0f, level("%", n(0.0)))
        assertNull(level("%", null), "no reading is not an empty tank")
        assertNull(level("%", n(140.0)))
        assertNull(level("ml", n(41.0)))
    }

    @Test
    fun `a part is marked only when the vehicle raises its warning`() {
        val metrics = listOf(metric(MetricIds.FUEL_LEVEL, "%"), metric(MetricIds.COOLANT_TEMP), metric(MetricIds.FUEL_LEVEL_LOW), metric(MetricIds.ENGINE_OIL_LEVEL))
        fun warned(readings: Map<String, MetricValue>) = carParts(metrics, readings, VehicleDataOrigin.PLATFORM, now).filter { it.warned }.map { it.part }
        assertEquals(emptyList(), warned(mapOf(MetricIds.FUEL_LEVEL to n(1.0), MetricIds.COOLANT_TEMP to n(140.0))), "a number is not a warning")
        assertEquals(listOf(CarPart.ENERGY), warned(mapOf(MetricIds.FUEL_LEVEL_LOW to MetricValue.Success(Value.BooleanValue(true), fresh))))
        assertEquals(emptyList(), warned(mapOf(MetricIds.ENGINE_OIL_LEVEL to n(1.0), MetricIds.COOLANT_TEMP to n(88.0))), "low oil must not redden the coolant's number")
        assertEquals(emptyList(), warned(mapOf(MetricIds.FUEL_LEVEL_LOW to MetricValue.Success(Value.BooleanValue(true), old))), "stale")
    }
}
