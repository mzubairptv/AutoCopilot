package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.DtcSystem
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.UnavailableReasons
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.categoryColor
import com.aurocopilot.ui.analytics.theme.statusColor
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * OBD-UI plan P1-P3: the pure rules behind the gauges, tiles and status chips. Every status a
 * value can have is pinned, no gauge is drawn without a stated scale, and the driving glance never
 * shows more than three tiles or a placeholder for an absent signal.
 */
class CockpitPresentationTest {

    private val now: Instant = Instant.parse("2026-10-10T12:00:00Z")

    private fun descriptor(id: String, unit: String?, type: MetricDataType = MetricDataType.FLOAT) = MetricDescriptor(
        id = id,
        label = id,
        category = MetricCategory.POWERTRAIN,
        dataType = type,
        unit = unit,
        propertyId = id,
        source = MetricSource.VEHICLE,
        minSampleIntervalMs = 1_000,
        supportsSubscription = true,
    )

    private val fresh = MetricValue.Success(Value.NumberValue(10.0), now.minusSeconds(5))
    private val old = MetricValue.Success(Value.NumberValue(10.0), now.minus(STALE_AFTER).minusSeconds(1))

    private val readError = MetricValue.Error(
        VehicleError(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            errorId = UUID.nameUUIDFromBytes("cockpit-error".toByteArray()),
            type = ErrorType.TIMEOUT,
            internalDetail = "test",
            userTemplateKey = "error.vehicle.test",
            correlationId = null,
            layer = ErrorLayer.L8,
            timestamp = now,
        ),
        now,
    )

    // ------------------------------------------------------------------ DataStatus

    @Test
    fun `the status table - every outcome has exactly one status`() {
        assertEquals(DataStatus.UNSUPPORTED, dataStatusOf(false, fresh, VehicleDataOrigin.PLATFORM, now))
        assertEquals(DataStatus.WAITING, dataStatusOf(true, null, VehicleDataOrigin.PLATFORM, now))
        assertEquals(
            DataStatus.UNSUPPORTED,
            dataStatusOf(true, MetricValue.Unavailable(UnavailableReasons.NO_SUCH_METRIC, now), VehicleDataOrigin.PLATFORM, now),
        )
        assertEquals(
            DataStatus.UNAVAILABLE,
            dataStatusOf(true, MetricValue.Unavailable(UnavailableReasons.INSUFFICIENT_SAMPLES, now), VehicleDataOrigin.PLATFORM, now),
        )
        assertEquals(DataStatus.UNAVAILABLE, dataStatusOf(true, readError, VehicleDataOrigin.PLATFORM, now))
        assertEquals(DataStatus.STALE, dataStatusOf(true, old, VehicleDataOrigin.PLATFORM, now))
        assertEquals(DataStatus.LIVE, dataStatusOf(true, fresh, VehicleDataOrigin.PLATFORM, now))
        assertEquals(DataStatus.SIMULATED, dataStatusOf(true, fresh, VehicleDataOrigin.SIMULATED, now))
    }

    @Test
    fun `an undeclared origin is current, never live from the car`() {
        assertEquals(DataStatus.CURRENT, dataStatusOf(true, fresh, null, now))
    }

    /**
     * ADR-135 (ACR-H3): an INFO_ONLY binding discovers nothing, so none of this should ever be asked — and if
     * a reading appeared anyway it is never drawn: not LIVE (there is no car), not SIMULATED (nothing simulates).
     */
    @Test
    fun `an INFO_ONLY origin never yields a drawable value`() {
        assertEquals(DataStatus.UNSUPPORTED, dataStatusOf(false, fresh, VehicleDataOrigin.INFO_ONLY, now))
        assertEquals(DataStatus.UNAVAILABLE, dataStatusOf(true, fresh, VehicleDataOrigin.INFO_ONLY, now))
        assertFalse(dataStatusOf(true, fresh, VehicleDataOrigin.INFO_ONLY, now).hasValue())
        assertEquals(DataStatus.UNAVAILABLE, dtcStatus(VehicleDataOrigin.INFO_ONLY, now, now))
        assertFalse(dtcStatus(VehicleDataOrigin.INFO_ONLY, now, now).hasValue())
    }

    @Test
    fun `the staleness boundary is the shared STALE_AFTER`() {
        val atBoundary = MetricValue.Success(Value.NumberValue(1.0), now.minus(STALE_AFTER))
        val justInside = MetricValue.Success(Value.NumberValue(1.0), now.minus(STALE_AFTER).plus(Duration.ofSeconds(1)))
        assertEquals(DataStatus.STALE, dataStatusOf(true, atBoundary, VehicleDataOrigin.PLATFORM, now))
        assertEquals(DataStatus.LIVE, dataStatusOf(true, justInside, VehicleDataOrigin.PLATFORM, now))
    }

    @Test
    fun `only statuses that carry a value are ever drawn as a number`() {
        assertEquals(
            setOf(DataStatus.LIVE, DataStatus.SIMULATED, DataStatus.CURRENT, DataStatus.STALE),
            DataStatus.entries.filter { it.hasValue() }.toSet(),
        )
    }

    @Test
    fun `every status has its own label, test tag and a colour that is not a verdict colour`() {
        assertEquals(DataStatus.entries.size, DataStatus.entries.map(::dataStatusLabelRes).toSet().size)
        assertEquals(DataStatus.entries.size, DataStatus.entries.map(::dataStatusTestTag).toSet().size)
        val verdicts = setOf(AuroColors.Verified, AuroColors.Caveat, AuroColors.Error)
        DataStatus.entries.forEach { assertFalse(statusColor(it) in verdicts, "$it reuses a verdict colour") }
        assertNotEquals(statusColor(DataStatus.LIVE), statusColor(DataStatus.SIMULATED), "live and simulated must look different")
        // ADR-090: a category accent is identity, not a verdict — no red, green or amber hue, so a
        // normal reading is never drawn like an alarm or like a verified success.
        MetricCategory.entries.forEach { category ->
            val c = categoryColor(category)
            // Guardian (ADR-090): a minimum hue DISTANCE from each verdict colour, not a fixed band —
            // a band let TRIP (174°) sit 18° from Verified (156°).
            fun hsb(x: androidx.compose.ui.graphics.Color) =
                java.awt.Color.RGBtoHSB((x.red * 255).toInt(), (x.green * 255).toInt(), (x.blue * 255).toInt(), null)
            val mine = hsb(c)
            if (mine[1] > 0.2f) {
                listOf(AuroColors.Verified, AuroColors.Caveat, AuroColors.Error).forEach { verdict ->
                    val d = kotlin.math.abs(mine[0] - hsb(verdict)[0]) * 360f
                    val distance = minOf(d, 360f - d)
                    assertTrue(distance >= 30f, "$category is only $distance° from a verdict colour")
                }
            }
        }
        // ADR-090: the neutral accent paints buttons and selection everywhere, so it may carry no
        // verdict and must never be mistaken for a data status.
        listOf(AuroColors.Accent, AuroColors.AccentContainer).forEach { accent ->
            assertFalse(accent in verdicts, "the accent reuses a verdict colour")
            DataStatus.entries.forEach { assertNotEquals(statusColor(it), accent, "$it equals the accent") }
        }
    }

    // ------------------------------------------------------------------ gauges

    @Test
    fun `the scale table matches id AND unit - an unexpected unit falls back to a tile`() {
        assertEquals(GaugeScale(0.0, 100.0), gaugeScaleFor(descriptor(MetricIds.FUEL_LEVEL, "%")))
        assertEquals(GaugeScale(0.0, SPEED_SCALE_KPH), gaugeScaleFor(descriptor(MetricIds.VEHICLE_SPEED, "m/s")))
        assertEquals(GaugeScale(0.0, RPM_SCALE), gaugeScaleFor(descriptor(MetricIds.ENGINE_RPM, "rpm", MetricDataType.INT)))
        assertEquals(GaugeScale(0.0, COOLANT_SCALE_C), gaugeScaleFor(descriptor(MetricIds.COOLANT_TEMP, "°C")))
        assertNull(gaugeScaleFor(descriptor(MetricIds.VEHICLE_SPEED, "km/h")))
        assertNull(gaugeScaleFor(descriptor(MetricIds.ODOMETER, "km")))
        assertNull(gaugeScaleFor(descriptor(MetricIds.GEAR_SELECTION, ENUM_CODE_UNIT, MetricDataType.INT)))
        assertNull(gaugeScaleFor(descriptor(MetricIds.HVAC_POWER, "%", MetricDataType.BOOLEAN)))
    }

    @Test
    fun `the fill is clamped and an out-of-range value is flagged, not hidden`() {
        val scale = GaugeScale(0.0, 100.0)
        assertEquals(0.5f, gaugeFraction(50.0, scale))
        assertEquals(1f, gaugeFraction(140.0, scale))
        assertEquals(0f, gaugeFraction(-5.0, scale))
        assertTrue(isBeyondScale(140.0, scale))
        assertTrue(isBeyondScale(-5.0, scale))
        assertFalse(isBeyondScale(100.0, scale))
        assertFailsWith<IllegalArgumentException> { GaugeScale(10.0, 10.0) }
    }

    @Test
    fun `gauges come in priority order and are capped`() {
        val all = listOf(
            descriptor(MetricIds.THROTTLE_POSITION, "%"),
            descriptor(MetricIds.ODOMETER, "km"),
            descriptor(MetricIds.FUEL_LEVEL, "%"),
            descriptor(MetricIds.ENGINE_LOAD, "%"),
            descriptor(MetricIds.VEHICLE_SPEED, "m/s"),
            descriptor(MetricIds.ENGINE_RPM, "rpm", MetricDataType.INT),
        )
        assertEquals(
            listOf(MetricIds.VEHICLE_SPEED, MetricIds.ENGINE_RPM, MetricIds.FUEL_LEVEL, MetricIds.ENGINE_LOAD),
            gaugeMetrics(all).map { it.id },
        )
    }

    @Test
    fun `the driving glance is at most three tiles and never a placeholder`() {
        val all = listOf(MetricIds.COOLANT_TEMP, MetricIds.FUEL_LEVEL, MetricIds.VEHICLE_SPEED, MetricIds.ENGINE_RPM)
            .map { descriptor(it, "%") }
        assertEquals(listOf(MetricIds.VEHICLE_SPEED, MetricIds.FUEL_LEVEL, MetricIds.COOLANT_TEMP), glanceMetrics(all).map { it.id })
        assertTrue(glanceMetrics(all).size <= MAX_GLANCE_TILES)
        assertEquals(listOf(MetricIds.FUEL_LEVEL), glanceMetrics(listOf(descriptor(MetricIds.FUEL_LEVEL, "%"))).map { it.id })
        assertTrue(glanceMetrics(emptyList()).isEmpty())
    }

    // ------------------------------------------------------------------ labels

    @Test
    fun `a known signal the vehicle does not publish is listed, in table order`() {
        val discovered = setOf(MetricIds.VEHICLE_SPEED, MetricIds.FUEL_LEVEL)
        val missing = unsupportedMetricIds(discovered)
        assertEquals(KNOWN_VEHICLE_METRICS.size - 2, missing.size)
        assertFalse(MetricIds.VEHICLE_SPEED in missing)
        assertEquals(KNOWN_VEHICLE_METRICS.filter { it in missing }, missing)
        assertTrue(unsupportedMetricIds(KNOWN_VEHICLE_METRICS.toSet()).isEmpty())
    }

    @Test
    fun `every known signal and every code system has a localized label`() {
        KNOWN_VEHICLE_METRICS.forEach { id -> assertTrue(metricLabelRes(id) != null, "$id has no label") }
        assertEquals(DtcSystem.entries.size, DtcSystem.entries.map(::dtcSystemLabelRes).toSet().size)
    }

    // ------------------------------------------------------------------ guardian F2 / F4

    @Test
    fun `freshness is re-judged well inside the stale window`() {
        assertTrue(NOW_TICK_MS * 10 <= STALE_AFTER.toMillis(), "a stopped feed would keep its Live chip too long")
    }

    @Test
    fun `Live shows the full view only while parked`() {
        assertTrue(liveShowsFullView(UxMode.PARKED))
        assertFalse(liveShowsFullView(UxMode.DRIVING))
        assertFalse(liveShowsFullView(UxMode.UNKNOWN))
    }

    // ------------------------------------------------------------------ warnings

    @Test
    fun `only vehicle-raised warnings are listed, and an absent signal is no line at all`() {
        val low = descriptor(MetricIds.FUEL_LEVEL_LOW, null, MetricDataType.BOOLEAN)
        val active = MetricValue.Success(Value.BooleanValue(true), now.minusSeconds(5))
        val clear = MetricValue.Success(Value.BooleanValue(false), now.minusSeconds(5))
        val staleActive = MetricValue.Success(Value.BooleanValue(true), now.minus(STALE_AFTER).minusSeconds(1))

        assertTrue(warningLines(emptyList(), emptyMap(), VehicleDataOrigin.PLATFORM, now).isEmpty())
        assertEquals(WarningState.ACTIVE, warningLines(listOf(low), mapOf(low.id to active), VehicleDataOrigin.PLATFORM, now).single().state)
        assertEquals(WarningState.CLEAR, warningLines(listOf(low), mapOf(low.id to clear), VehicleDataOrigin.PLATFORM, now).single().state)
        assertEquals(WarningState.UNKNOWN, warningLines(listOf(low), emptyMap(), VehicleDataOrigin.PLATFORM, now).single().state)
        val stale = warningLines(listOf(low), mapOf(low.id to staleActive), VehicleDataOrigin.PLATFORM, now).single()
        assertEquals(WarningState.UNKNOWN, stale.state, "a stale warning is not a current fact")
        assertEquals(DataStatus.STALE, stale.status)
        assertEquals(DataStatus.SIMULATED, warningLines(listOf(low), mapOf(low.id to active), VehicleDataOrigin.SIMULATED, now).single().status)
        KNOWN_WARNING_METRICS.forEach { assertTrue(warningLabelRes(it) != null, "$it has no label") }
    }

    @Test
    fun `the oil-level warning is the vehicle's own classification, and an unknown code is never guessed`() {
        val oil = descriptor(MetricIds.ENGINE_OIL_LEVEL, "code", MetricDataType.INT)
        fun stateFor(code: Double) = warningLines(
            listOf(oil), mapOf(oil.id to MetricValue.Success(Value.NumberValue(code), now.minusSeconds(5))),
            VehicleDataOrigin.PLATFORM, now,
        ).single().state
        assertEquals(WarningState.ACTIVE, stateFor(0.0), "CRITICALLY_LOW")
        assertEquals(WarningState.ACTIVE, stateFor(1.0), "LOW")
        assertEquals(WarningState.CLEAR, stateFor(2.0), "NORMAL")
        assertEquals(WarningState.CLEAR, stateFor(3.0), "HIGH")
        assertEquals(WarningState.UNKNOWN, stateFor(4.0), "ERROR is no reading, not a clear")
        assertEquals(WarningState.UNKNOWN, stateFor(9.0), "a code the table does not know")
        assertEquals(WarningState.UNKNOWN, stateFor(1.5), "a non-integer code")
    }

    @Test
    fun `each code signal is decoded with its own table, never the gear table`() {
        assertEquals(CodeTable.GEAR, codeTableFor(MetricIds.GEAR_SELECTION))
        assertEquals(CodeTable.IGNITION, codeTableFor(MetricIds.IGNITION_STATE))
        assertEquals(CodeTable.OIL_LEVEL, codeTableFor(MetricIds.ENGINE_OIL_LEVEL))
        assertEquals(null, codeTableFor(MetricIds.VEHICLE_SPEED))
        assertEquals(R.string.analytics_ignition_on, ignitionLabelRes(4))
        (0L..5L).forEach { assertTrue(ignitionLabelRes(it) != null, "ignition $it") }
        assertEquals(null, ignitionLabelRes(6))
        assertEquals(R.string.analytics_oil_low, oilLevelLabelRes(1))
        (0L..4L).forEach { assertTrue(oilLevelLabelRes(it) != null, "oil $it") }
        assertEquals(null, oilLevelLabelRes(5))
        // Audit DC-3: a non-integer or NaN is not truncated into a neighbouring gear.
        assertEquals(null, GearLabels.labelFor(4.5))
        assertEquals(null, GearLabels.labelFor(Double.NaN))
        assertEquals("P", GearLabels.labelFor(4.0))
    }

    @Test
    fun `every vehicle signal id has a display name, so no raw id reaches a tile`() {
        val ids = MetricIds::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.isAccessible = true; it.get(null) as String }
            .filter { !it.startsWith("DERIVED_") }
        assertTrue(ids.size >= 18, "reflection found too few ids: $ids")
        ids.forEach { assertTrue(metricLabelRes(it) != null, "$it has no display name") }
        assertEquals(R.string.analytics_warning_oil_low, warningLabelRes(MetricIds.ENGINE_OIL_LEVEL))
    }

    @Test
    fun `energy and charge-rate units are shown at a human scale`() {
        assertEquals(DisplayNumber(75.0, "kWh"), displayNumber(75_000.0, "Wh"))
        assertEquals(DisplayNumber(7.4, "kW"), displayNumber(7_400_000.0, "mW"))
        assertEquals("kWh", displayUnit("Wh"))
        assertEquals("kW", displayUnit("mW"))
    }

    @Test
    fun `the vehicle's range arrives in metres and is shown in km`() {
        assertEquals(DisplayNumber(412.0, "km"), displayNumber(412_000.0, "m"))
        assertEquals("km", displayUnit("m"))
    }
}
