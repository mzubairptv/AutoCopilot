package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Graphs rung (ADR-102): the plotter's pure half — windowing, units, axes, selection, observations. */
class GraphsModelTest {

    private fun metric(id: String, unit: String?, type: MetricDataType = MetricDataType.FLOAT) = MetricDescriptor(
        id = id, label = id, category = MetricCategory.POWERTRAIN, dataType = type, unit = unit, propertyId = id,
        source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, "m/s")
    private val rpm = metric(MetricIds.ENGINE_RPM, "rpm", MetricDataType.INT)
    private val coolant = metric(MetricIds.COOLANT_TEMP, "°C")
    private val fuel = metric(MetricIds.FUEL_LEVEL, "%")
    private val load = metric(MetricIds.ENGINE_LOAD, "%")
    private val gear = metric(MetricIds.GEAR_SELECTION, ENUM_CODE_UNIT, MetricDataType.INT)
    private val cabin = metric(MetricIds.HVAC_TEMPERATURE, "°C")

    private val edge = 1_000_000L
    private fun series(id: String, unit: String?, vararg pts: Pair<Long, Double>) =
        MetricSeries(id, unit, pts.map { (ago, v) -> MetricPoint(edge - ago * 1_000L, v) })

    @Test
    fun `the window is cut on the readings' own timestamps and converted to display units`() {
        val s = series(speed.id, "m/s", 90L to 1.0, 50L to 10.0, 20L to 12.5, 0L to 15.0)
        val view = graphSeries(s, speed, GraphWindow.MINUTE_1, edge)
        assertEquals(listOf(36.0, 45.0, 54.0), view.points.map { it.value }, "the 90 s reading is outside a 1 min window; m/s shown as km/h")
        assertEquals("km/h", view.unit)
        val stats = assertNotNull(view.stats)
        assertEquals(36.0, stats.min)
        assertEquals(54.0, stats.max)
        assertEquals(45.0, stats.avg)
        assertEquals(18.0, stats.delta)
        assertEquals(3, stats.count)
    }

    @Test
    fun `an empty or absent window states no stats instead of a zero`() {
        assertNull(graphSeries(null, speed, GraphWindow.MINUTE_1, edge).stats)
        val old = series(speed.id, "m/s", 400L to 10.0)
        val view = graphSeries(old, speed, GraphWindow.MINUTE_1, edge)
        assertTrue(view.points.isEmpty())
        assertNull(view.stats)
    }

    @Test
    fun `drawing points are bounded but the stats see every reading`() {
        val many = MetricSeries(rpm.id, "rpm", (0 until 600).map { i -> MetricPoint(edge - (599 - i) * 1_000L, if (i == 301) 6_000.0 else 2_000.0) })
        val view = graphSeries(many, rpm, GraphWindow.MINUTES_10, edge)
        assertTrue(view.points.size <= GRAPH_MAX_DRAW_POINTS + 1, "drawn: ${view.points.size}")
        assertEquals(edge, view.points.last().timestampEpochMs, "the newest reading is never dropped")
        assertEquals(6_000.0, view.stats!!.max, "a peak between drawn points is still the reported maximum")
    }

    @Test
    fun `nice axes land on round steps and contain the data`() {
        val a = niceAxis(83.2, 91.7)
        assertTrue(a.min <= 83.2 && a.max >= 91.7)
        assertEquals(listOf(80.0, 85.0, 90.0, 95.0), a.ticks)
        val r = niceAxis(0.0, 3_100.0)
        assertEquals(0.0, r.min)
        assertTrue(r.ticks.all { it % 500.0 == 0.0 }, "ticks ${r.ticks}")
    }

    @Test
    fun `a flat signal gets a band, not a zero-height axis`() {
        val a = niceAxis(50.0, 50.0)
        assertTrue(a.min < 50.0 && a.max > 50.0)
        assertEquals(0.5f, yFraction(50.0, a), 0.15f)
        assertFailsWith<IllegalArgumentException> { niceAxis(2.0, 1.0) }
    }

    @Test
    fun `x and y fractions are clamped to the plot`() {
        assertEquals(1f, xFraction(edge, edge, GraphWindow.SECONDS_30))
        assertEquals(0f, xFraction(edge - 60_000, edge, GraphWindow.SECONDS_30))
        assertEquals(0.5f, xFraction(edge - 15_000, edge, GraphWindow.SECONDS_30))
        val axis = AxisRange(0.0, 100.0, listOf(0.0, 100.0))
        assertEquals(1f, yFraction(140.0, axis))
        assertEquals(0f, yFraction(-5.0, axis))
    }

    @Test
    fun `the marker reads the nearest reading`() {
        val pts = listOf(MetricPoint(1_000, 1.0), MetricPoint(2_000, 2.0), MetricPoint(4_000, 4.0))
        assertEquals(2.0, nearestPoint(pts, 2_400)!!.value)
        assertEquals(4.0, nearestPoint(pts, 3_600)!!.value)
        assertNull(nearestPoint(emptyList(), 1))
    }

    @Test
    fun `the default selection is the classic OBD four, and enum codes are never plotted`() {
        val all = listOf(cabin, gear, fuel, coolant, load, rpm, speed)
        assertEquals(listOf(speed.id, rpm.id, coolant.id, load.id), defaultGraphSelection(all))
        assertTrue(gear !in graphableMetrics(all))
        assertEquals(cabin, graphableMetrics(all).last(), "unlisted signals follow the priority set")
    }

    @Test
    fun `selection toggles and is capped`() {
        val four = listOf("a", "b", "c", "d")
        assertEquals(listOf("a", "c", "d"), toggleGraphSelection(four, "b"))
        assertEquals(four, toggleGraphSelection(four, "e"), "a fifth signal is refused, not swapped in")
        assertEquals(listOf("a", "e"), toggleGraphSelection(listOf("a"), "e"))
    }

    @Test
    fun `a restored selection keeps only signals the car still offers`() {
        val offered = listOf(speed, rpm, gear)
        assertEquals(listOf(speed.id), restoreGraphSelection(listOf(speed.id, "gone", gear.id, speed.id), offered))
    }

    private fun view(vararg values: Double, stepS: Long = 5L) = GraphSeries(
        coolant.id, "°C",
        values.mapIndexed { i, v -> MetricPoint(edge - (values.size - 1 - i) * stepS * 1_000L, v) },
        null,
    )

    @Test
    fun `observations describe movement past the noise floor`() {
        val rising = assertNotNull(trendNote(view(84.0, 84.5, 85.0, 86.0, 87.0, 88.0, 88.5, 89.0, 90.0, 91.0)))
        assertEquals(GraphTrend.RISING, rising.direction)
        assertEquals(45, rising.spanSeconds.toInt())
        assertTrue(rising.change in 6.0..7.0, "change ${rising.change}")

        assertEquals(GraphTrend.FALLING, trendNote(view(60.0, 58.0, 55.0, 50.0, 45.0, 40.0))!!.direction)

        val steady = assertNotNull(trendNote(view(50.0, 50.4, 49.8, 50.2, 49.9, 50.1, 50.0)))
        assertEquals(GraphTrend.STEADY, steady.direction)
        assertEquals(50.0, steady.average, 0.2)
    }

    @Test
    fun `every plotted line has its own colour and none is a verdict hue`() {
        val palette = com.aurocopilot.ui.analytics.theme.GraphSeriesPalette
        assertEquals(MAX_GRAPH_SIGNALS, palette.toSet().size, "four lines, four colours")
        val verdicts = with(com.aurocopilot.ui.analytics.theme.AuroColors) { listOf(Verified, Caveat, Error) }
        fun hsb(c: androidx.compose.ui.graphics.Color) =
            java.awt.Color.RGBtoHSB((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), null)
        palette.forEach { c ->
            val mine = hsb(c)
            if (mine[1] > 0.2f) verdicts.forEach { v ->
                val d = kotlin.math.abs(mine[0] - hsb(v)[0]) * 360f
                assertTrue(minOf(d, 360f - d) >= 30f, "$c is within 30° of a verdict colour")
            }
        }
    }

    @Test
    fun `too few readings or too short a span says nothing`() {
        assertNull(trendNote(view(1.0, 2.0, 3.0)))
        assertNull(trendNote(view(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, stepS = 1L)), "a 5 s span is too short to describe")
    }
}
