package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.analytics.MetricIds
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guardian F1 (2026-10-11): every VEHICLE metric id has a reply name, so no typed or spoken answer
 * ever says a raw id like "FUEL_LEVEL_LOW off". Enumerated from [MetricIds] itself, so a signal
 * added later without a name fails here rather than in a driver's ear.
 */
class MetricLabelsCoverageTest {

    private val vehicleMetricIds: List<String> = MetricIds::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
        .map { it.get(null) as String }
        .filterNot { it.startsWith("DERIVED_") }

    @Test
    fun `every vehicle metric id has a reply name that is not the id itself`() {
        assertTrue(vehicleMetricIds.size >= 15, "reflection found too few ids: $vehicleMetricIds")
        val missing = vehicleMetricIds.filter { MetricLabels.forMetric(it).isNullOrBlank() }
        assertTrue(missing.isEmpty(), "unnamed vehicle metrics: $missing")
        vehicleMetricIds.forEach { id ->
            val name = MetricLabels.forMetric(id)!!
            assertTrue(name != id && name.none { it == '_' }, "$id is named '$name' — still an id, not a name")
        }
    }
}
