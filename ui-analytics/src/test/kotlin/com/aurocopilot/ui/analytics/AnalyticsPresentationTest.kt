package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricSource
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Presentation-transform tests (post-Sprint-27 extension rung): every conversion and
 * bucket the dashboard displays must be deterministic and pinned. No invented arrows,
 * no silent unit reinterpretation, and the current value always survives downsampling.
 */
class AnalyticsPresentationTest {

    private fun descriptor(
        id: String,
        dataType: MetricDataType,
    ): MetricDescriptor = MetricDescriptor(
        id = id,
        label = id,
        category = MetricCategory.POWERTRAIN,
        dataType = dataType,
        unit = "m/s",
        propertyId = id,
        source = MetricSource.VEHICLE,
        minSampleIntervalMs = 1_000,
        supportsSubscription = true,
    )

    /** A descriptor bound to an ENUM-CODED vehicle property (gear, ignition). */
    private fun codedDescriptor(id: String, dataType: MetricDataType): MetricDescriptor =
        MetricDescriptor(
            id = id,
            label = id,
            category = MetricCategory.CHASSIS,
            dataType = dataType,
            unit = ENUM_CODE_UNIT,
            propertyId = id,
            source = MetricSource.VEHICLE,
            minSampleIntervalMs = 1_000,
            supportsSubscription = true,
        )

    private fun aggregates(
        min: Double,
        max: Double,
        avg: Double,
    ): MetricAggregates = MetricAggregates(
        metricId = "VEHICLE_SPEED",
        windowStart = Instant.EPOCH,
        windowEnd = Instant.parse("2026-12-01T01:00:00Z"),
        count = 60,
        min = min,
        max = max,
        avg = avg,
    )

    // ------------------------------------------------------------------ displayNumber

    @Test
    fun `m s converts to km h by exactly 3_6`() {
        val out = displayNumber(10.0, "m/s")
        assertEquals(36.0, out.value)
        assertEquals("km/h", out.unit)
    }

    @Test
    fun `a unit with no conversion passes through untouched`() {
        assertEquals(DisplayNumber(22.0, "%"), displayNumber(22.0, "%"))
        assertEquals(DisplayNumber(7.5, null), displayNumber(7.5, null))
        // Zero is the easiest value to accidentally convert twice.
        assertEquals(0.0, displayNumber(0.0, "m/s").value)
    }

    @Test
    fun `display unit matches the conversion half`() {
        assertEquals("km/h", displayUnit("m/s"))
        assertNull(displayUnit(null))
        assertEquals("kW", displayUnit("kW"))
    }

    // ------------------------------------------------------------------ formatNumber

    @Test
    fun `integral data types print whole rounded numbers`() {
        assertEquals("8", formatNumber(7.6, MetricDataType.INT))
        assertEquals("3", formatNumber(3.2, MetricDataType.INT))
    }

    @Test
    fun `floats keep one decimal at and above 1 and two below 1`() {
        assertEquals("42", formatNumber(42.0, MetricDataType.FLOAT))
        assertEquals("1.3", formatNumber(1.26, MetricDataType.FLOAT))
        assertEquals("0.57", formatNumber(0.567, MetricDataType.FLOAT))
        assertEquals("0", formatNumber(0.0, MetricDataType.FLOAT))
    }

    @Test
    fun `kilometre-scale values print without decimals`() {
        assertEquals("123", formatNumber(123.456, MetricDataType.FLOAT))
        assertEquals("3000", formatNumber(3_000.0, MetricDataType.INT))
        assertEquals("62,400", formatNumber(62_400.0, MetricDataType.FLOAT))
    }

    // ------------------------------------------------------------------ displayTrend

    @Test
    fun `trend is up or down only beyond 10 percent of the window range`() {
        val window = aggregates(min = 0.0, max = 10.0, avg = 5.0)
        assertEquals(TrendDirection.UP, displayTrend(7.0, window))
        assertEquals(TrendDirection.DOWN, displayTrend(3.0, window))
        assertEquals(TrendDirection.STABLE, displayTrend(6.0, window))
        assertEquals(TrendDirection.STABLE, displayTrend(4.0, window))
    }

    @Test
    fun `trend is null without history and stable without spread`() {
        assertNull(displayTrend(10.0, null))
        // max == min means no spread: a range-derived threshold cannot exist.
        assertEquals(TrendDirection.STABLE, displayTrend(999.0, aggregates(5.0, 5.0, 5.0)))
    }

    // ------------------------------------------------------------------ relativeUpdate

    @Test
    fun `relative time buckets are exact at their boundaries`() {
        val now = Instant.parse("2026-12-01T12:00:00Z")
        assertEquals(RelativeUpdate(RelativeUnit.JUST_NOW, 0), relativeUpdate(now.minusSeconds(9), now))
        assertEquals(RelativeUpdate(RelativeUnit.SECONDS, 30), relativeUpdate(now.minusSeconds(30), now))
        assertEquals(RelativeUpdate(RelativeUnit.MINUTES, 2), relativeUpdate(now.minusSeconds(120), now))
        assertEquals(RelativeUpdate(RelativeUnit.HOURS, 2), relativeUpdate(now.minusSeconds(7200), now))
        assertEquals(RelativeUpdate(RelativeUnit.DAYS, 3), relativeUpdate(now.minusSeconds(259_200), now))
    }

    @Test
    fun `clock skew reads as just now, never as a future countdown`() {
        val now = Instant.parse("2026-12-01T12:00:00Z")
        assertEquals(RelativeUnit.JUST_NOW, relativeUpdate(now.plusSeconds(30), now).unit)
    }

    // ------------------------------------------------------------------ staleness

    @Test
    fun `a reading is stale exactly at five minutes`() {
        val now = Instant.parse("2026-12-01T12:00:00Z")
        assertFalse(isStale(now.minusSeconds(299), now))
        assertTrue(isStale(now.minusSeconds(300), now))
        assertTrue(isStale(now.minusSeconds(3600), now))
    }

    // ------------------------------------------------------------------ downsample

    private fun series(count: Int): List<MetricPoint> =
        (0 until count).map { MetricPoint(it.toLong(), it.toDouble()) }

    @Test
    fun `a series within the budget is returned unchanged`() {
        val points = series(10)
        assertEquals(points, downsample(points, 10))
        assertEquals(points, downsample(points, 64))
    }

    @Test
    fun `downsampling keeps the current value and respects the budget`() {
        val points = series(1_000)
        val sampled = downsample(points, 60)
        assertEquals(points.last(), sampled.last())
        assertTrue(sampled.size <= 61, "was ${sampled.size}")
        // Order is preserved and points are a subset of the original.
        assertEquals(sampled, sampled.sortedBy { it.timestampEpochMs })
        assertTrue(sampled.all { it in points })
    }

    @Test
    fun `downsample refuses an unusable budget`() {
        assertFailsWith<IllegalArgumentException> { downsample(series(10), 1) }
    }

    // ------------------------------------------------------------------ scoreBand

    @Test
    fun `score bands are stated at their exact thresholds`() {
        assertEquals(ScoreBand.EXCELLENT, scoreBand(85.0))
        assertEquals(ScoreBand.GOOD, scoreBand(84.9))
        assertEquals(ScoreBand.GOOD, scoreBand(70.0))
        assertEquals(ScoreBand.FAIR, scoreBand(69.9))
        assertEquals(ScoreBand.FAIR, scoreBand(50.0))
        assertEquals(ScoreBand.POOR, scoreBand(49.9))
    }

    // ------------------------------------------------------------------ chartableMetrics

    @Test
    fun `only numeric metrics are chartable`() {
        val chartable = chartableMetrics(
            listOf(
                descriptor("VEHICLE_SPEED", MetricDataType.FLOAT),
                descriptor("GEAR", MetricDataType.INT),
                descriptor("HVAC_POWER", MetricDataType.BOOLEAN),
                descriptor("DRIVE_MODE", MetricDataType.ENUM),
            ),
        )
        assertEquals(listOf("VEHICLE_SPEED", "GEAR"), chartable.map { it.id })
    }

    /**
     * An enum-coded signal is INT but is not a QUANTITY: charting it would draw a
     * meaningless slope between codes, so it is excluded from the sparkline and carries no
     * trend arrow.
     */
    @Test
    fun `an enum-coded metric is not chartable and has no trend`() {
        val gear = codedDescriptor("GEAR_SELECTION", MetricDataType.INT)
        val speed = descriptor("VEHICLE_SPEED", MetricDataType.FLOAT)

        assertEquals(listOf("VEHICLE_SPEED"), chartableMetrics(listOf(gear, speed)).map { it.id })
        assertFalse(isQuantifiable(gear))
        assertTrue(isQuantifiable(speed))
    }

    // ------------------------------------------------------------------ GearLabels

    /**
     * ADR-097: the platform's own `VehicleGear` values (API-35 android.car jar). The table used to be
     * shifted one bit, so PARK (4) read "R" and DRIVE (8) read "P" on a real car.
     */
    @Test
    fun `gear codes decode to the platform's VehicleGear names`() {
        assertEquals("N", GearLabels.labelFor(1.0))
        assertEquals("R", GearLabels.labelFor(2.0))
        assertEquals("P", GearLabels.labelFor(4.0))
        assertEquals("D", GearLabels.labelFor(8.0))
        assertEquals("1st", GearLabels.labelFor(16.0))
        assertEquals("2nd", GearLabels.labelFor(32.0))
        assertEquals("9th", GearLabels.labelFor(4096.0))
        // The simulator's PARK (ScriptedDriveVehicleAdapter.GEAR_PARK = 4) reads as P.
        assertEquals("P", GearLabels.labelFor(4.0))
    }

    /**
     * The rest of the platform range decodes too, so a real vehicle's higher gears are not
     * blanked — the third failure mode this table exists to avoid (aaos-monitor coerces
     * unknown to Drive, AndroidAutomotive renders a blank label).
     */
    @Test
    fun `the whole AOSP gear range decodes to a non-empty label`() {
        for (code in GearLabels.knownCodes) {
            assertTrue(
                GearLabels.labelFor(code.toDouble())!!.isNotBlank(),
                "gear code $code decoded to a blank label",
            )
        }
        assertEquals(13, GearLabels.knownCodes.size)
    }

    /**
     * An unrecognised code stays unrecognised. This is the closed-enum rule (spec §0): the
     * UI shows the code, never a neighbouring gear.
     */
    @Test
    fun `an unrecognised gear code is rejected, not coerced`() {
        for (code in listOf(0.0, 3.0, 5.0, 24.0, 999.0, 8192.0, -2.0)) {
            assertNull(
                GearLabels.labelFor(code),
                "gear code $code is not a real VehicleGear and must not become one",
            )
        }
    }
}
