package com.aurocopilot.domain.analytics

import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Invariant tests (post-Sprint-27 extension rung): the domain model's fail-closed rules are
 * what keep fabricated numbers out of the analytics surface. Every `require` here is a
 * boundary the rung's other layers rely on — a score with no data must state why, a weight
 * set must be a partition, and a value must match its declared data type.
 */
class AnalyticsDomainModelTest {

    private val t0: Instant = Instant.parse("2026-12-01T00:00:00Z")

    // ------------------------------------------------------------------ ScoreWeights

    @Test
    fun `default score weights form a partition of unity`() {
        val weights = ScoreWeights()
        val sum = weights.asMap().values.sum()
        assertEquals(1.0, sum, 1e-9)
        assertEquals(weights.smoothAcceleration, weights.asMap()[ScoreComponentIds.SMOOTH_ACCELERATION])
        assertEquals(weights.efficiency, weights.asMap()[ScoreComponentIds.EFFICIENCY])
    }

    @Test
    fun `weights that do not sum to 1 are rejected - renormalization needs a partition`() {
        assertFailsWith<IllegalArgumentException> {
            ScoreWeights(smoothAcceleration = 0.50, brakingBehavior = 0.25)
        }
    }

    // ------------------------------------------------------------------ Value.matches

    @Test
    fun `a value matches exactly the data types its variant admits`() {
        assertTrue(Value.NumberValue(1.0).matches(MetricDataType.FLOAT))
        assertTrue(Value.NumberValue(1.0).matches(MetricDataType.INT))
        assertFalse(Value.NumberValue(1.0).matches(MetricDataType.BOOLEAN))
        assertFalse(Value.NumberValue(1.0).matches(MetricDataType.ENUM))
        assertTrue(Value.BooleanValue(true).matches(MetricDataType.BOOLEAN))
        assertFalse(Value.BooleanValue(true).matches(MetricDataType.FLOAT))
        assertTrue(Value.StringValue("P").matches(MetricDataType.ENUM))
        assertTrue(Value.StringValue("2CNYL001XN7123456").matches(MetricDataType.STRING))
        assertFalse(Value.StringValue("P").matches(MetricDataType.INT))
        assertFalse(Value.NullValue.matches(MetricDataType.FLOAT))
    }

    // ------------------------------------------------------------------ fail-closed constructors

    @Test
    fun `an unavailable score must state its reason`() {
        assertFailsWith<IllegalArgumentException> {
            DrivingScore(overall = null, components = emptyList(), coverage = 0.0, unavailableReason = null)
        }
    }

    @Test
    fun `a score component's availability and value must agree`() {
        assertFailsWith<IllegalArgumentException> {
            DrivingScoreComponent(
                id = "idle_time",
                label = "Idle",
                weight = 0.15,
                score = 80.0,
                available = false, // contradicts score != null
                unavailableReason = null,
                formula = "…",
                detail = null,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            DrivingScoreComponent(
                id = "idle_time",
                label = "Idle",
                weight = 0.0, // weights are strictly positive
                score = null,
                available = false,
                unavailableReason = "trip too short to score",
                formula = "…",
                detail = null,
            )
        }
    }

    @Test
    fun `a derived metric must state its value or its reason, never neither`() {
        assertFailsWith<IllegalArgumentException> {
            derivedMetric(value = null, available = true, reason = null)
        }
        assertFailsWith<IllegalArgumentException> {
            derivedMetric(value = null, available = false, reason = null)
        }
        // Both legal shapes construct.
        derivedMetric(value = null, available = false, reason = "no speed signal")
        derivedMetric(value = Value.NumberValue(1.5), available = true, reason = null)
    }

    private fun derivedMetric(
        value: Value?,
        available: Boolean,
        reason: String?,
    ): DerivedMetric = DerivedMetric(
        metricId = "DERIVED_DISTANCE",
        label = "Distance",
        category = MetricCategory.TRIP,
        unit = "km",
        value = value,
        available = available,
        unavailableReason = reason,
        confidence = ConfidenceLevel.UNAVAILABLE,
        computation = "trapezoidal integration of speed samples",
        sourceMetrics = listOf("VEHICLE_SPEED"),
        timestamp = t0,
    )

    @Test
    fun `vehicle-sourced descriptors must name their property`() {
        assertFailsWith<IllegalArgumentException> {
            MetricDescriptor(
                id = "VEHICLE_SPEED",
                label = "Speed",
                category = MetricCategory.CHASSIS,
                dataType = MetricDataType.FLOAT,
                unit = "m/s",
                propertyId = null,
                source = MetricSource.VEHICLE,
                minSampleIntervalMs = 100,
                supportsSubscription = true,
            )
        }
        // A derived metric legitimately has no property.
        MetricDescriptor(
            id = "DERIVED_TRIP_DISTANCE",
            label = "Trip distance",
            category = MetricCategory.TRIP,
            dataType = MetricDataType.FLOAT,
            unit = "km",
            propertyId = null,
            source = MetricSource.DERIVED,
            minSampleIntervalMs = 1_000,
            supportsSubscription = false,
        )
    }

    @Test
    fun `aggregates over an empty window are rejected`() {
        assertFailsWith<IllegalArgumentException> {
            MetricAggregates(
                metricId = "VEHICLE_SPEED",
                windowStart = t0,
                windowEnd = t0,
                count = 0,
                min = 0.0,
                max = 0.0,
                avg = 0.0,
            )
        }
    }

    // ------------------------------------------------------------------ trip progress

    @Test
    fun `a trip is in progress exactly while it has no end time`() {
        val open = TripSummary(
            tripId = UUID.nameUUIDFromBytes("open".toByteArray()),
            vehicleScope = "test_vehicle",
            startTime = t0,
            endTime = null,
        )
        assertTrue(open.isInProgress)
        val done = open.copy(endTime = t0.plusSeconds(600))
        assertFalse(done.isInProgress)
    }
}
