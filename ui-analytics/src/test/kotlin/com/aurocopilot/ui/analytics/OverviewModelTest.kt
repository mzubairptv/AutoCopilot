package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR-090: the Home overview's pure choices — what it shows, and its scoped warnings headline. */
class OverviewModelTest {

    private fun metric(id: String, unit: String?) = MetricDescriptor(
        id = id, label = id, category = MetricCategory.POWERTRAIN, dataType = MetricDataType.FLOAT, unit = unit,
        propertyId = id, source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    @Test
    fun `the hero gauge is speed, and no speed means no hero - never a placeholder dial`() {
        assertEquals(MetricIds.VEHICLE_SPEED, overviewHeroGauge(listOf(metric(MetricIds.FUEL_LEVEL, "%"), metric(MetricIds.VEHICLE_SPEED, "m/s")))?.id)
        assertNull(overviewHeroGauge(listOf(metric(MetricIds.FUEL_LEVEL, "%"))))
    }

    @Test
    fun `tiles are only discovered signals, in priority order, at most four`() {
        val all = listOf(MetricIds.HVAC_TEMPERATURE, MetricIds.IGNITION_STATE, MetricIds.COOLANT_TEMP, MetricIds.RANGE_REMAINING, MetricIds.FUEL_LEVEL)
            .map { metric(it, null) }
        assertEquals(
            listOf(MetricIds.FUEL_LEVEL, MetricIds.RANGE_REMAINING, MetricIds.COOLANT_TEMP, MetricIds.IGNITION_STATE),
            overviewTiles(all).map { it.id },
        )
        assertEquals(emptyList(), overviewTiles(listOf(metric(MetricIds.ENGINE_RPM, "rpm"))), "a signal outside the set is not promoted")
    }

    @Test
    fun `the headline is scoped - no signals, reported, some unknown, nothing reported`() {
        val active = WarningLine(MetricIds.FUEL_LEVEL_LOW, WarningState.ACTIVE, DataStatus.LIVE)
        val clear = WarningLine(MetricIds.ENGINE_OIL_LEVEL, WarningState.CLEAR, DataStatus.LIVE)
        val unknown = WarningLine(MetricIds.FUEL_LEVEL_LOW, WarningState.UNKNOWN, DataStatus.STALE)
        assertEquals(WarningHeadline.NO_WARNING_SIGNALS, warningHeadline(emptyList()))
        assertEquals(WarningHeadline.REPORTED, warningHeadline(listOf(clear, active)))
        assertEquals(WarningHeadline.REPORTED, warningHeadline(listOf(unknown, active)), "an active warning wins over an unknown one")
        assertEquals(WarningHeadline.SOME_UNKNOWN, warningHeadline(listOf(clear, unknown)))
        assertEquals(WarningHeadline.NOTHING_REPORTED, warningHeadline(listOf(clear)))
    }

    // ------------------------------------------------------------------ ADR-144: the tile sparkline

    private val nowMs = 1_000_000_000L
    private fun series(vararg pts: Pair<Long, Double>) = MetricSeries("m", null, pts.map { (ago, v) -> MetricPoint(nowMs - ago, v) })

    @Test
    fun `a sparkline needs three readings in the window`() {
        assertNull(sparkline(null, nowMs))
        assertNull(sparkline(series(1_000L to 1.0, 2_000L to 2.0), nowMs))
        // Two in the window and one older than it: still too few.
        assertNull(sparkline(series(1_000L to 1.0, 2_000L to 2.0, 500_000L to 3.0), nowMs))
        kotlin.test.assertNotNull(sparkline(series(1_000L to 1.0, 2_000L to 2.0, 3_000L to 3.0), nowMs))
    }

    @Test
    fun `points sit at their time in the window, never stretched across it`() {
        val pts = sparkline(series(30_000L to 10.0, 20_000L to 20.0, 0L to 30.0), nowMs)!!
        // 30 s ago in a 120 s window is x = 0.75; now is x = 1.
        assertEquals(0.75f, pts.first().x, 1e-6f)
        assertEquals(1f, pts.last().x, 1e-6f)
        assertEquals(0f, pts.first().y, 1e-6f)
        assertEquals(1f, pts.last().y, 1e-6f)
    }

    @Test
    fun `copies of one reading count once`() {
        // The live feed re-appends a slow signal's latest reading whenever any signal changes.
        assertNull(sparkline(series(5_000L to 41.0, 5_000L to 41.0, 5_000L to 41.0), nowMs))
        assertNull(sparkline(series(5_000L to 41.0, 5_000L to 41.0, 2_000L to 40.9), nowMs))
    }

    @Test
    fun `a drift below the noise floor draws near-flat, a real change fills the box`() {
        // Fuel 41.6 -> 41.0 %: 1.4 % of the mean, under the 3 % floor.
        val drift = sparkline(series(60_000L to 41.6, 30_000L to 41.3, 0L to 41.0), nowMs)!!
        kotlin.test.assertTrue(drift.first().y - drift.last().y < 0.5f, "a 1.4 % drift must not draw as a full-height fall")
        // Coolant 70 -> 88 °C: a real warm-up.
        val warmUp = sparkline(series(60_000L to 70.0, 30_000L to 80.0, 0L to 88.0), nowMs)!!
        assertEquals(0f, warmUp.first().y, 1e-6f)
        assertEquals(1f, warmUp.last().y, 1e-6f)
    }

    @Test
    fun `a reading newer than the ticking now still ends the line`() {
        // `now` ticks every 10 s; a reading 4 s after it is the tile's current number.
        val pts = sparkline(series(60_000L to 1.0, 30_000L to 2.0, -4_000L to 3.0), nowMs)!!
        assertEquals(3, pts.size)
        assertEquals(1f, pts.last().x, 1e-6f)
    }

    @Test
    fun `an infinite reading is not a reading`() {
        assertNull(sparkline(series(3_000L to Double.POSITIVE_INFINITY, 2_000L to 1.0, 1_000L to 2.0), nowMs))
    }

    @Test
    fun `a flat series is a level line mid-box, and a missing value is skipped`() {
        val flat = sparkline(series(3_000L to 5.0, 2_000L to 5.0, 1_000L to 5.0), nowMs)!!
        kotlin.test.assertTrue(flat.all { it.y == 0.5f })
        assertNull(sparkline(series(3_000L to Double.NaN, 2_000L to 1.0, 1_000L to 2.0), nowMs), "a NaN reading is not a reading")
    }
}
