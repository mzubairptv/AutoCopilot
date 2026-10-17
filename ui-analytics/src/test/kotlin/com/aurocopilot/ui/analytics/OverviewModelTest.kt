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
}
