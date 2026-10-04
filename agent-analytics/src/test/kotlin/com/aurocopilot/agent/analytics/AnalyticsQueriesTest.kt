package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricValue
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Query-surface tests (post-Sprint-27 extension): [AnalyticsQueries] — the typed,
 * deterministic answers the agent may relay. Every answer must be traceable to recorded
 * telemetry or engine output; a question whose data does not exist answers
 * `available = false` WITH A REASON instead of guessing. These tests drive the queries
 * over port fakes, so they pin the ANSWER SHAPE (flat `Map<String, Value>` records,
 * indexed keys, explicit units and reasons) independently of any storage rung.
 */
class AnalyticsQueriesTest {

    private val t0: Instant = ANALYTICS_T0

    private fun queries(
        repository: FakeAnalyticsRepository,
        provider: FakeAnalyticsProvider,
    ): AnalyticsQueries = analyticsQueries(repository, provider) { t0 }

    // ------------------------------------------------------------------ getVehicleStatus

    @Test
    fun `status lists every discovered metric with explicit availability`() {
        val repository = FakeAnalyticsRepository()
        repository.readings["VEHICLE_SPEED"] = analyticsSuccess(12.0, t0.minusSeconds(1))
        repository.readings["HVAC_TEMPERATURE_CONTROL"] =
            MetricValue.Error(analyticsVehicleError(ErrorType.CAPABILITY_ERROR), t0.minusSeconds(1))
        val provider = FakeAnalyticsProvider(
            listOf(
                analyticsDescriptor("VEHICLE_SPEED", unit = "m/s"),
                analyticsDescriptor("HVAC_TEMPERATURE_CONTROL", unit = null),
                analyticsDescriptor("HVAC_FAN_CONTROL", unit = "level"),
            ),
        )

        val out = queries(repository, provider).getVehicleStatus()

        assertEquals(Value.StringValue("test-provider"), out["provider"])
        assertEquals(Value.StringValue("m/s"), out["metric.VEHICLE_SPEED.unit"])
        assertEquals(Value.BooleanValue(true), out["metric.VEHICLE_SPEED.available"])
        assertEquals(Value.NumberValue(12.0), out["metric.VEHICLE_SPEED.value"])
        assertEquals(
            Value.NumberValue(t0.minusSeconds(1).toEpochMilli().toDouble()),
            out["metric.VEHICLE_SPEED.timestampEpochMs"],
        )

        assertEquals(Value.BooleanValue(false), out["metric.HVAC_TEMPERATURE_CONTROL.available"])
        assertEquals(
            Value.StringValue("read failed (CAPABILITY_ERROR)"),
            out["metric.HVAC_TEMPERATURE_CONTROL.reason"],
        )

        // No reading recorded yet is its own stated state.
        assertEquals(Value.BooleanValue(false), out["metric.HVAC_FAN_CONTROL.available"])
        assertEquals(Value.StringValue("no reading recorded yet"), out["metric.HVAC_FAN_CONTROL.reason"])
    }

    // ------------------------------------------------------------------ trips

    @Test
    fun `the current trip is preferred, and a recent completed trip answers as not current`() {
        val repository = FakeAnalyticsRepository()
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor("VEHICLE_SPEED")))
        val open = analyticsTrip("open", end = null)
        repository.current = open

        val current = queries(repository, provider).getCurrentTrip()
        assertEquals(Value.BooleanValue(true), current["isCurrent"])
        assertEquals(Value.StringValue(open.tripId.toString()), current["tripId"])
        assertEquals(Value.NullValue, current["endTimeEpochMs"])

        repository.current = null
        repository.completedTrips += analyticsTrip("recent", overallScore = 84.0)
        val recent = queries(repository, provider).getCurrentTrip()
        assertEquals(Value.BooleanValue(false), recent["isCurrent"])
        assertEquals(Value.NumberValue(2.0), recent["distanceKm"])
        assertEquals(Value.NumberValue(84.0), recent["drivingScore"])
    }

    @Test
    fun `with no trip at all the answer is unavailable with a reason`() {
        val out = queries(FakeAnalyticsRepository(), FakeAnalyticsProvider(emptyList())).getCurrentTrip()
        assertEquals(Value.BooleanValue(false), out["available"])
        assertTrue((out["reason"] as Value.StringValue).v.contains("no trip recorded"))
    }

    @Test
    fun `trip history is indexed newest-first and bounded`() {
        val repository = FakeAnalyticsRepository()
        val older = analyticsTrip("older", start = t0.minusSeconds(7200))
        val newer = analyticsTrip("newer", start = t0.minusSeconds(3600))
        repository.completedTrips += listOf(older, newer)
        val provider = FakeAnalyticsProvider(emptyList())

        val out = queries(repository, provider).getTripHistory(limit = 10)
        assertEquals(Value.NumberValue(2.0), out["count"])
        assertEquals(Value.StringValue(newer.tripId.toString()), out["trip.0.id"])
        assertEquals(Value.StringValue(older.tripId.toString()), out["trip.1.id"])

        // The limit is coerced into [1, MAX_TRIP_LIST].
        val bounded = queries(repository, provider).getTripHistory(limit = 0)
        assertEquals(Value.NumberValue(1.0), bounded["count"])

        val empty = queries(FakeAnalyticsRepository(), provider).getTripHistory()
        assertEquals(Value.BooleanValue(false), empty["available"])
    }

    // ------------------------------------------------------------------ score

    @Test
    fun `the driving-score answer is explainable - component keys carry weights and formulas`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("scored", overallScore = 84.5)
        val provider = FakeAnalyticsProvider(emptyList())

        val out = queries(repository, provider).getDrivingScore()
        assertEquals(Value.NumberValue(84.5), out["overall"])
        assertEquals(Value.NumberValue(1.0), out["coverage"])
        assertEquals(Value.BooleanValue(true), out["component.smooth_acceleration.available"])
        assertEquals(Value.NumberValue(84.5), out["component.smooth_acceleration.score"])
        val formula = out["component.smooth_acceleration.formula"]
        assertTrue(formula is Value.StringValue && formula.v.isNotBlank())
    }

    @Test
    fun `an unscored history answers with a reason, never a fabricated score`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("unscored")
        val out = queries(repository, FakeAnalyticsProvider(emptyList())).getDrivingScore()
        assertEquals(Value.BooleanValue(false), out["available"])
        assertEquals(Value.StringValue("no scored trip recorded yet"), out["reason"])
    }

    // ------------------------------------------------------------------ efficiency

    @Test
    fun `efficiency states the missing consumption source when the vehicle exposes none`() {
        val out = queries(FakeAnalyticsRepository(), FakeAnalyticsProvider(emptyList())).getEfficiency()
        assertEquals(Value.BooleanValue(false), out["available"])
        assertTrue((out["reason"] as Value.StringValue).v.contains("no fuel/energy-rate signal"))
    }

    @Test
    fun `efficiency returns the measured consumption of the newest measuring trip`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("measured", fuelConsumptionLPer100Km = 7.5)
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor("ENGINE_FUEL_RATE", unit = "L/h")))

        val out = queries(repository, provider).getEfficiency()
        assertEquals(Value.NumberValue(7.5), out["fuelConsumptionLPer100Km"])
        assertNull(out["energyConsumptionWhPerKm"])
    }

    // ------------------------------------------------------------------ health

    @Test
    fun `health distinguishes fresh, stale, and missing data - and makes no fault claim`() {
        val repository = FakeAnalyticsRepository()
        repository.readings["VEHICLE_SPEED"] = analyticsSuccess(12.0, t0.minusSeconds(5))     // fresh (< 10 s)
        repository.readings["HVAC_TEMPERATURE_CONTROL"] = analyticsSuccess(22.0, t0.minusSeconds(60)) // stale
        repository.problem = "trip history file could not be read"
        val provider = FakeAnalyticsProvider(
            listOf(
                analyticsDescriptor("VEHICLE_SPEED"),
                analyticsDescriptor("HVAC_TEMPERATURE_CONTROL"),
                analyticsDescriptor("HVAC_FAN_CONTROL"), // no reading
            ),
        )

        val out = queries(repository, provider).getVehicleHealth()
        assertEquals(Value.StringValue("FRESH"), out["metric.VEHICLE_SPEED.status"])
        assertEquals(Value.StringValue("TELEMETRY"), out["metric.VEHICLE_SPEED.provenance"])
        assertEquals(Value.StringValue("STALE"), out["metric.HVAC_TEMPERATURE_CONTROL.status"])
        assertEquals(Value.StringValue("NO_DATA"), out["metric.HVAC_FAN_CONTROL.status"])
        assertEquals(Value.NumberValue(1.0), out["freshCount"])
        assertEquals(Value.NumberValue(1.0), out["staleCount"])
        assertEquals(Value.NumberValue(1.0), out["noDataCount"])
        assertEquals(Value.StringValue("trip history file could not be read"), out["tripHistoryProblem"])
        // No diagnostic-code source exists: the absence is stated, never a clean bill of health.
        assertEquals(Value.BooleanValue(false), out["diagnosticSourceAvailable"])
    }

    @Test
    fun `health reports a null history problem as data, not as a default`() {
        val repository = FakeAnalyticsRepository()
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor("VEHICLE_SPEED")))
        val out = queries(repository, provider).getVehicleHealth()
        assertTrue(out.containsKey("tripHistoryProblem"))
        assertEquals(Value.NullValue, out["tripHistoryProblem"])
    }

    // ------------------------------------------------------------------ compare & history

    @Test
    fun `compareTrips reports deltas only where both sides have data`() {
        val repository = FakeAnalyticsRepository()
        val first = analyticsTrip("first", distanceKm = 2.0, avgSpeedKph = 12.0, idleSeconds = 30, overallScore = 80.0)
        val second = analyticsTrip("second", distanceKm = 3.0, avgSpeedKph = 15.0, idleSeconds = 20)
        repository.completedTrips += listOf(first, second)

        val out = queries(repository, FakeAnalyticsProvider(emptyList()))
            .compareTrips(first.tripId, second.tripId)
        assertEquals(Value.NumberValue(1.0), out["delta.distanceKm"])
        assertEquals(Value.NumberValue(3.0), out["delta.avgSpeedKph"])
        assertEquals(Value.NumberValue(-10.0), out["delta.idleSeconds"])
        assertFalse(out.containsKey("delta.drivingScore"))
        assertEquals(Value.BooleanValue(false), out["scoreComparisonAvailable"])

        val missing = queries(repository, FakeAnalyticsProvider(emptyList()))
            .compareTrips(first.tripId, UUID.nameUUIDFromBytes("nope".toByteArray()))
        assertEquals(Value.BooleanValue(false), missing["available"])
    }

    @Test
    fun `metric history summarizes the window and refuses an empty one`() {
        val repository = FakeAnalyticsRepository()
        repository.histories["VEHICLE_SPEED"] = listOf(analyticsSuccess(10.0, t0.minusSeconds(1)), analyticsSuccess(5.0, t0.minusSeconds(2)))
        repository.aggregatesByMetric["VEHICLE_SPEED"] = MetricAggregates(
            metricId = "VEHICLE_SPEED",
            windowStart = t0.minusSeconds(60),
            windowEnd = t0,
            count = 2,
            min = 5.0,
            max = 10.0,
            avg = 7.5,
        )
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor("VEHICLE_SPEED")))

        val out = queries(repository, provider)
            .getMetricHistory("VEHICLE_SPEED", t0.minusSeconds(60), t0)
        assertEquals(Value.StringValue("m/s"), out["unit"])
        assertEquals(Value.NumberValue(2.0), out["count"])
        assertEquals(Value.NumberValue(10.0), out["latest"])
        assertEquals(Value.NumberValue(5.0), out["min"])
        assertEquals(Value.NumberValue(10.0), out["max"])
        assertEquals(Value.NumberValue(7.5), out["avg"])

        val empty = queries(FakeAnalyticsRepository(), provider)
            .getMetricHistory("VEHICLE_SPEED", t0.minusSeconds(60), t0)
        assertEquals(Value.BooleanValue(false), empty["available"])
    }

    @Test
    fun `driving analytics sums the period and states score availability per scored trips`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += listOf(
            analyticsTrip("a", distanceKm = 2.0, overallScore = 80.0),
            analyticsTrip("b", distanceKm = 3.0, overallScore = 90.0),
        )
        val provider = FakeAnalyticsProvider(emptyList())

        val out = queries(repository, provider).getDrivingAnalytics(Duration.ofHours(24))
        assertEquals(Value.NumberValue(2.0), out["tripCount"])
        assertEquals(Value.NumberValue(5.0), out["totalDistanceKm"])
        assertEquals(Value.NumberValue(85.0), out["averageDrivingScore"])
        assertEquals(Value.NumberValue(2.0), out["scoredTrips"])
        assertEquals(Value.BooleanValue(true), out["scoreAvailable"])

        val unscored = FakeAnalyticsRepository()
        unscored.completedTrips += analyticsTrip("u")
        val withoutScores = queries(unscored, provider).getDrivingAnalytics(Duration.ofHours(24))
        assertEquals(Value.BooleanValue(false), withoutScores["scoreAvailable"])
        assertEquals(Value.NumberValue(0.0), withoutScores["scoredTrips"])
    }
}
