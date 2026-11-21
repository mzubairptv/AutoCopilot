package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Driving-patterns rung (ADR-146): pairs only what was recorded together; time only what was recorded. */
class DrivingPatternsTest {

    private fun metric(id: String, unit: String) = MetricDescriptor(
        id = id, label = id, category = MetricCategory.POWERTRAIN, dataType = MetricDataType.FLOAT, unit = unit,
        propertyId = id, source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, "m/s")
    private val rpm = metric(MetricIds.ENGINE_RPM, "rpm")
    private fun series(id: String, vararg pts: Pair<Long, Double>) = MetricSeries(id, null, pts.map { (t, v) -> MetricPoint(t, v) })

    // ------------------------------------------------------------------ speed and rpm

    @Test
    fun `a speed reading pairs with the nearest rpm reading within the tolerance, in display units`() {
        val pairs = pairSpeedWithRpm(
            series(speed.id, 1_000L to 10.0, 2_000L to 20.0),
            series(rpm.id, 1_200L to 1_500.0, 2_600L to 2_400.0),
            speed, rpm,
        )
        assertEquals(2, pairs.points.size)
        assertEquals(36.0, pairs.points[0].speedKmh, 1e-9) // 10 m/s
        assertEquals(1_500.0, pairs.points[0].rpm, 1e-9)
        assertEquals(2_400.0, pairs.points[1].rpm, 1e-9) // 600 ms away beats 800 ms away
        assertEquals(0, pairs.unpaired)
    }

    @Test
    fun `a speed reading with no rpm reading close enough is counted, never filled in`() {
        val pairs = pairSpeedWithRpm(series(speed.id, 1_000L to 10.0, 10_000L to 12.0), series(rpm.id, 1_100L to 1_800.0), speed, rpm)
        assertEquals(1, pairs.points.size)
        assertEquals(1, pairs.unpaired)
    }

    @Test
    fun `no rpm series pairs nothing and counts every speed reading`() {
        val pairs = pairSpeedWithRpm(series(speed.id, 1_000L to 10.0, 2_000L to 11.0), null, speed, rpm)
        assertTrue(pairs.points.isEmpty())
        assertEquals(2, pairs.unpaired)
    }

    @Test
    fun `copies of one speed reading pair once, and infinities are skipped`() {
        val pairs = pairSpeedWithRpm(
            series(speed.id, 1_000L to 10.0, 1_000L to 10.0, 2_000L to Double.POSITIVE_INFINITY),
            series(rpm.id, 1_000L to 1_500.0),
            speed, rpm,
        )
        assertEquals(1, pairs.points.size)
        assertEquals(0, pairs.unpaired)
    }

    // ------------------------------------------------------------------ time at each speed

    @Test
    fun `each reading counts until the next one, and the newest counts nothing`() {
        // 0 m/s for 2 s, then 10 m/s (36 km/h) for 3 s, then a last reading.
        val time = speedBandTime(series(speed.id, 0L to 0.0, 2_000L to 10.0, 5_000L to 10.0), speed)!!
        assertEquals(2_000L, time.millisByBand[SpeedBand.STOPPED])
        assertEquals(3_000L, time.millisByBand[SpeedBand.TO_40])
        assertEquals(5_000L, time.totalMillis)
        assertEquals(0.4, time.share(SpeedBand.STOPPED), 1e-9)
    }

    @Test
    fun `a gap in the recording counts at most five seconds`() {
        val time = speedBandTime(series(speed.id, 0L to 20.0, 600_000L to 20.0), speed)!!
        assertEquals(MAX_READING_WEIGHT_MS, time.totalMillis)
        assertEquals(1.0, time.share(SpeedBand.TO_80), 1e-9) // 72 km/h
    }

    @Test
    fun `one reading is not a duration`() {
        assertNull(speedBandTime(series(speed.id, 0L to 10.0), speed))
        assertNull(speedBandTime(series(speed.id, 0L to 10.0, 0L to 10.0), speed))
        assertNull(speedBandTime(null, speed))
    }

    @Test
    fun `reverse is left out of both charts and counted, noise below zero is standing still`() {
        // -2 m/s = -7.2 km/h: reverse. -0.1 m/s = -0.36 km/h: noise.
        val s = series(speed.id, 0L to -2.0, 1_000L to -0.1, 2_000L to 10.0, 3_000L to 10.0)
        val r = series(rpm.id, 0L to 1_200.0, 1_000L to 800.0, 2_000L to 1_900.0, 3_000L to 1_900.0)
        val pairs = pairSpeedWithRpm(s, r, speed, rpm)
        assertEquals(1, pairs.reverse)
        assertEquals(3, pairs.points.size)
        assertEquals(0.0, pairs.points[0].speedKmh, 1e-9)
        val time = speedBandTime(s, speed)!!
        assertEquals(1_000L, time.reverseMillis)
        assertEquals(1_000L, time.millisByBand[SpeedBand.STOPPED])
        assertEquals(2_000L, time.totalMillis)
        assertEquals(3_000L, time.spanMillis)
    }

    @Test
    fun `copies of one speed reading never stretch the band time`() {
        val once = speedBandTime(series(speed.id, 0L to 5.0, 2_000L to 5.0, 4_000L to 5.0), speed)!!
        val copied = speedBandTime(series(speed.id, 0L to 5.0, 2_000L to 5.0, 2_000L to 5.0, 2_000L to 5.0, 4_000L to 5.0), speed)!!
        assertEquals(once.totalMillis, copied.totalMillis)
    }

    @Test
    fun `the bands cover every non-negative speed exactly once`() {
        listOf(0.0, 0.99, 1.0, 19.99, 20.0, 59.9, 99.99, 100.0, 250.0).forEach { kmh ->
            assertEquals(1, SpeedBand.entries.count { it.contains(kmh) }, "$kmh km/h")
        }
        assertEquals(0, SpeedBand.entries.count { it.contains(-1.0) })
    }
}
