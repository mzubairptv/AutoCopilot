package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.AnalyticsEngineConfig
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.VehicleRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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

    private val t0: Instant = Instant.parse("2026-12-01T00:00:00Z")

    // ------------------------------------------------------------------ helpers

    private fun success(value: Double, at: Instant): MetricValue.Success =
        MetricValue.Success(Value.NumberValue(value), at)

    private fun vehicleError(type: ErrorType): VehicleError = VehicleError(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        errorId = UUID.nameUUIDFromBytes("query-error".toByteArray()),
        type = type,
        internalDetail = "test",
        userTemplateKey = "error.vehicle.${type.name.lowercase()}",
        correlationId = null,
        layer = ErrorLayer.L8,
        timestamp = t0.minusSeconds(1),
    )

    private fun descriptor(
        id: String,
        unit: String? = "m/s",
        minSampleIntervalMs: Long = 1_000,
    ): MetricDescriptor = MetricDescriptor(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        label = id,
        category = MetricCategory.POWERTRAIN,
        dataType = MetricDataType.FLOAT,
        unit = unit,
        propertyId = id,
        source = MetricSource.VEHICLE,
        minSampleIntervalMs = minSampleIntervalMs,
        supportsSubscription = true,
    )

    private fun score(overall: Double): DrivingScore = DrivingScore(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        overall = overall,
        components = listOf(
            DrivingScoreComponent(
                id = "smooth_acceleration",
                label = "Smooth acceleration",
                weight = 1.0,
                score = overall,
                available = true,
                unavailableReason = null,
                formula = "100 - 25 x hard acceleration events/hour, clamped to [0, 100]",
                detail = "0 hard acceleration events",
            ),
        ),
        coverage = 1.0,
        unavailableReason = null,
    )

    private fun trip(
        seed: String,
        start: Instant = t0.minusSeconds(3600),
        end: Instant? = start.plusSeconds(600),
        distanceKm: Double? = 2.0,
        durationSeconds: Long? = 600,
        avgSpeedKph: Double? = 12.0,
        idleSeconds: Long? = 30,
        overallScore: Double? = null,
        fuelConsumptionLPer100Km: Double? = null,
    ): TripSummary = TripSummary(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        tripId = UUID.nameUUIDFromBytes(seed.toByteArray()),
        vehicleScope = "test_vehicle",
        startTime = start,
        endTime = end,
        distanceKm = distanceKm,
        durationSeconds = durationSeconds,
        avgSpeedKph = avgSpeedKph,
        maxSpeedKph = 20.0,
        idleSeconds = idleSeconds,
        hardAccelerationEvents = 1,
        hardBrakingEvents = 0,
        speedConsistency = 90.0,
        fuelConsumptionLPer100Km = fuelConsumptionLPer100Km,
        drivingScore = overallScore?.let { score(it) },
    )

    private fun queries(
        repository: FakeRepository,
        provider: FakeProvider,
    ): AnalyticsQueries = AnalyticsQueries(
        repository = repository,
        provider = provider,
        config = AnalyticsEngineConfig(),
        clock = { t0 },
    )

    private class FakeProvider(
        private val descriptors: List<MetricDescriptor>,
    ) : VehicleDataProvider {
        override val providerId: String = "test-provider"
        override fun getAvailableMetrics(): List<MetricDescriptor> = descriptors
        override fun readMetric(metricId: String): MetricValue =
            MetricValue.Unavailable("not read in this test", Instant.EPOCH)
        override fun readMetrics(metricIds: Set<String>): Map<String, MetricValue> =
            metricIds.associateWith { readMetric(it) }
        override fun subscribeToMetric(metricId: String): Flow<MetricValue> = emptyFlow()
    }

    private class FakeRepository : VehicleRepository {
        val readings = linkedMapOf<String, MetricValue>()
        val histories = mutableMapOf<String, List<MetricValue.Success>>()
        val errorHistory = mutableMapOf<String, List<MetricValue.Error>>()
        val aggregatesByMetric = mutableMapOf<String, MetricAggregates>()
        val completedTrips = mutableListOf<TripSummary>()
        var current: TripSummary? = null
        var problem: String? = null

        override fun recordSnapshot(snapshot: TelemetrySnapshot) = Unit
        override fun getLatest(metricId: String): MetricValue.Success? =
            histories[metricId]?.firstOrNull()
        override fun getLatestOrError(metricId: String): MetricValue? = readings[metricId]
        override fun getHistory(
            metricId: String,
            start: Instant,
            end: Instant,
            limit: Int,
        ): List<MetricValue.Success> =
            histories[metricId].orEmpty().filter { it.timestamp >= start && it.timestamp <= end }.take(limit)
        override fun getAggregates(metricId: String, start: Instant, end: Instant): MetricAggregates? =
            aggregatesByMetric[metricId]
        override fun getErrors(metricId: String, start: Instant, end: Instant): List<MetricValue.Error> =
            errorHistory[metricId].orEmpty().filter { it.timestamp >= start && it.timestamp <= end }
        override fun getTrips(start: Instant, end: Instant): List<TripSummary> =
            (completedTrips + listOfNotNull(current))
                .filter { it.startTime >= start && it.startTime <= end }
                .sortedByDescending { it.startTime }
        override fun getTrip(tripId: UUID): TripSummary? =
            (completedTrips + listOfNotNull(current)).firstOrNull { it.tripId == tripId }
        override fun getCurrentTrip(): TripSummary? = current
        override fun getTripHistoryProblem(): String? = problem
        override fun observeLatest(metricId: String): Flow<MetricValue.Success> = emptyFlow()
        override fun observeLatestMetrics(metricIds: Set<String>): Flow<Map<String, MetricValue>> = emptyFlow()
        override fun observeTrips(): Flow<TripSummary> = emptyFlow()
        override fun close() = Unit
    }

    // ------------------------------------------------------------------ getVehicleStatus

    @Test
    fun `status lists every discovered metric with explicit availability`() {
        val repository = FakeRepository()
        repository.readings["VEHICLE_SPEED"] = success(12.0, t0.minusSeconds(1))
        repository.readings["HVAC_TEMPERATURE_CONTROL"] =
            MetricValue.Error(vehicleError(ErrorType.CAPABILITY_ERROR), t0.minusSeconds(1))
        val provider = FakeProvider(
            listOf(
                descriptor("VEHICLE_SPEED", unit = "m/s"),
                descriptor("HVAC_TEMPERATURE_CONTROL", unit = null),
                descriptor("HVAC_FAN_CONTROL", unit = "level"),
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
        val repository = FakeRepository()
        val provider = FakeProvider(listOf(descriptor("VEHICLE_SPEED")))
        val open = trip("open", end = null)
        repository.current = open

        val current = queries(repository, provider).getCurrentTrip()
        assertEquals(Value.BooleanValue(true), current["isCurrent"])
        assertEquals(Value.StringValue(open.tripId.toString()), current["tripId"])
        assertEquals(Value.NullValue, current["endTimeEpochMs"])

        repository.current = null
        repository.completedTrips += trip("recent", overallScore = 84.0)
        val recent = queries(repository, provider).getCurrentTrip()
        assertEquals(Value.BooleanValue(false), recent["isCurrent"])
        assertEquals(Value.NumberValue(2.0), recent["distanceKm"])
        assertEquals(Value.NumberValue(84.0), recent["drivingScore"])
    }

    @Test
    fun `with no trip at all the answer is unavailable with a reason`() {
        val out = queries(FakeRepository(), FakeProvider(emptyList())).getCurrentTrip()
        assertEquals(Value.BooleanValue(false), out["available"])
        assertTrue((out["reason"] as Value.StringValue).v.contains("no trip recorded"))
    }

    @Test
    fun `trip history is indexed newest-first and bounded`() {
        val repository = FakeRepository()
        val older = trip("older", start = t0.minusSeconds(7200))
        val newer = trip("newer", start = t0.minusSeconds(3600))
        repository.completedTrips += listOf(older, newer)
        val provider = FakeProvider(emptyList())

        val out = queries(repository, provider).getTripHistory(limit = 10)
        assertEquals(Value.NumberValue(2.0), out["count"])
        assertEquals(Value.StringValue(newer.tripId.toString()), out["trip.0.id"])
        assertEquals(Value.StringValue(older.tripId.toString()), out["trip.1.id"])

        // The limit is coerced into [1, MAX_TRIP_LIST].
        val bounded = queries(repository, provider).getTripHistory(limit = 0)
        assertEquals(Value.NumberValue(1.0), bounded["count"])

        val empty = queries(FakeRepository(), provider).getTripHistory()
        assertEquals(Value.BooleanValue(false), empty["available"])
    }

    // ------------------------------------------------------------------ score

    @Test
    fun `the driving-score answer is explainable - component keys carry weights and formulas`() {
        val repository = FakeRepository()
        repository.completedTrips += trip("scored", overallScore = 84.5)
        val provider = FakeProvider(emptyList())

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
        val repository = FakeRepository()
        repository.completedTrips += trip("unscored")
        val out = queries(repository, FakeProvider(emptyList())).getDrivingScore()
        assertEquals(Value.BooleanValue(false), out["available"])
        assertEquals(Value.StringValue("no scored trip recorded yet"), out["reason"])
    }

    // ------------------------------------------------------------------ efficiency

    @Test
    fun `efficiency states the missing consumption source when the vehicle exposes none`() {
        val out = queries(FakeRepository(), FakeProvider(emptyList())).getEfficiency()
        assertEquals(Value.BooleanValue(false), out["available"])
        assertTrue((out["reason"] as Value.StringValue).v.contains("no fuel/energy-rate signal"))
    }

    @Test
    fun `efficiency returns the measured consumption of the newest measuring trip`() {
        val repository = FakeRepository()
        repository.completedTrips += trip("measured", fuelConsumptionLPer100Km = 7.5)
        val provider = FakeProvider(listOf(descriptor("ENGINE_FUEL_RATE", unit = "L/h")))

        val out = queries(repository, provider).getEfficiency()
        assertEquals(Value.NumberValue(7.5), out["fuelConsumptionLPer100Km"])
        assertNull(out["energyConsumptionWhPerKm"])
    }

    // ------------------------------------------------------------------ health

    @Test
    fun `health distinguishes fresh, stale, and missing data - and makes no fault claim`() {
        val repository = FakeRepository()
        repository.readings["VEHICLE_SPEED"] = success(12.0, t0.minusSeconds(5))     // fresh (< 10 s)
        repository.readings["HVAC_TEMPERATURE_CONTROL"] = success(22.0, t0.minusSeconds(60)) // stale
        repository.problem = "trip history file could not be read"
        val provider = FakeProvider(
            listOf(
                descriptor("VEHICLE_SPEED"),
                descriptor("HVAC_TEMPERATURE_CONTROL"),
                descriptor("HVAC_FAN_CONTROL"), // no reading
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
        val repository = FakeRepository()
        val provider = FakeProvider(listOf(descriptor("VEHICLE_SPEED")))
        val out = queries(repository, provider).getVehicleHealth()
        assertTrue(out.containsKey("tripHistoryProblem"))
        assertEquals(Value.NullValue, out["tripHistoryProblem"])
    }

    // ------------------------------------------------------------------ compare & history

    @Test
    fun `compareTrips reports deltas only where both sides have data`() {
        val repository = FakeRepository()
        val first = trip("first", distanceKm = 2.0, avgSpeedKph = 12.0, idleSeconds = 30, overallScore = 80.0)
        val second = trip("second", distanceKm = 3.0, avgSpeedKph = 15.0, idleSeconds = 20)
        repository.completedTrips += listOf(first, second)

        val out = queries(repository, FakeProvider(emptyList()))
            .compareTrips(first.tripId, second.tripId)
        assertEquals(Value.NumberValue(1.0), out["delta.distanceKm"])
        assertEquals(Value.NumberValue(3.0), out["delta.avgSpeedKph"])
        assertEquals(Value.NumberValue(-10.0), out["delta.idleSeconds"])
        assertFalse(out.containsKey("delta.drivingScore"))
        assertEquals(Value.BooleanValue(false), out["scoreComparisonAvailable"])

        val missing = queries(repository, FakeProvider(emptyList()))
            .compareTrips(first.tripId, UUID.nameUUIDFromBytes("nope".toByteArray()))
        assertEquals(Value.BooleanValue(false), missing["available"])
    }

    @Test
    fun `metric history summarizes the window and refuses an empty one`() {
        val repository = FakeRepository()
        repository.histories["VEHICLE_SPEED"] = listOf(success(10.0, t0.minusSeconds(1)), success(5.0, t0.minusSeconds(2)))
        repository.aggregatesByMetric["VEHICLE_SPEED"] = MetricAggregates(
            metricId = "VEHICLE_SPEED",
            windowStart = t0.minusSeconds(60),
            windowEnd = t0,
            count = 2,
            min = 5.0,
            max = 10.0,
            avg = 7.5,
        )
        val provider = FakeProvider(listOf(descriptor("VEHICLE_SPEED")))

        val out = queries(repository, provider)
            .getMetricHistory("VEHICLE_SPEED", t0.minusSeconds(60), t0)
        assertEquals(Value.StringValue("m/s"), out["unit"])
        assertEquals(Value.NumberValue(2.0), out["count"])
        assertEquals(Value.NumberValue(10.0), out["latest"])
        assertEquals(Value.NumberValue(5.0), out["min"])
        assertEquals(Value.NumberValue(10.0), out["max"])
        assertEquals(Value.NumberValue(7.5), out["avg"])

        val empty = queries(FakeRepository(), provider)
            .getMetricHistory("VEHICLE_SPEED", t0.minusSeconds(60), t0)
        assertEquals(Value.BooleanValue(false), empty["available"])
    }

    @Test
    fun `driving analytics sums the period and states score availability per scored trips`() {
        val repository = FakeRepository()
        repository.completedTrips += listOf(
            trip("a", distanceKm = 2.0, overallScore = 80.0),
            trip("b", distanceKm = 3.0, overallScore = 90.0),
        )
        val provider = FakeProvider(emptyList())

        val out = queries(repository, provider).getDrivingAnalytics(Duration.ofHours(24))
        assertEquals(Value.NumberValue(2.0), out["tripCount"])
        assertEquals(Value.NumberValue(5.0), out["totalDistanceKm"])
        assertEquals(Value.NumberValue(85.0), out["averageDrivingScore"])
        assertEquals(Value.NumberValue(2.0), out["scoredTrips"])
        assertEquals(Value.BooleanValue(true), out["scoreAvailable"])

        val unscored = FakeRepository()
        unscored.completedTrips += trip("u")
        val withoutScores = queries(unscored, provider).getDrivingAnalytics(Duration.ofHours(24))
        assertEquals(Value.BooleanValue(false), withoutScores["scoreAvailable"])
        assertEquals(Value.NumberValue(0.0), withoutScores["scoredTrips"])
    }
}
