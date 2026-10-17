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
import com.aurocopilot.domain.analytics.isPastRetention
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Shared analytics test doubles.
 *
 * The query surface, the narrator and the comparison logic are three consumers of the same
 * two ports ([VehicleDataProvider], [VehicleRepository]). Giving each suite its own private
 * copy would mean three subtly different fakes — the exact drift this fixture exists to
 * prevent, since a narrator test that passes against a faker repository proves nothing about
 * the real one.
 *
 * Nothing here fabricates telemetry at runtime: the doubles hold only what a test explicitly
 * puts in them, so an absent figure stays absent all the way to the answer.
 */

/** Fixed "now" so every recorded timestamp in these suites is deterministic. */
val ANALYTICS_T0: Instant = Instant.parse("2026-12-01T00:00:00Z")

fun analyticsSuccess(value: Double, at: Instant): MetricValue.Success =
    MetricValue.Success(Value.NumberValue(value), at)

fun analyticsVehicleError(type: ErrorType, at: Instant = ANALYTICS_T0.minusSeconds(1)): VehicleError =
    VehicleError(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        errorId = UUID.nameUUIDFromBytes("query-error".toByteArray()),
        type = type,
        internalDetail = "test",
        userTemplateKey = "error.vehicle.${type.name.lowercase()}",
        correlationId = null,
        layer = ErrorLayer.L8,
        timestamp = at,
    )

fun analyticsDescriptor(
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

/**
 * A score whose single available component mirrors [overall].
 *
 * Enough to exercise a "why was my score" narration; tests that need several distinct
 * components build their own list.
 */
fun analyticsScore(overall: Double): DrivingScore = analyticsScoreWithComponents(
    overall,
    listOf(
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
)

fun analyticsScoreWithComponents(
    overall: Double?,
    components: List<DrivingScoreComponent>,
    coverage: Double = 1.0,
    unavailableReason: String? = null,
): DrivingScore = DrivingScore(
    schemaVersion = CURRENT_SCHEMA_VERSION,
    overall = overall,
    components = components,
    coverage = coverage,
    unavailableReason = unavailableReason,
)

fun analyticsComponent(
    id: String,
    score: Double?,
    weight: Double = 1.0,
    available: Boolean = score != null,
    unavailableReason: String? = if (score == null) "not enough samples yet" else null,
): DrivingScoreComponent = DrivingScoreComponent(
    id = id,
    label = id,
    weight = weight,
    score = score,
    available = available,
    unavailableReason = unavailableReason,
    formula = "test formula",
    detail = if (score == null) null else "test detail",
)

/**
 * A recorded trip. Every figure defaults to null or to a small value so a test that cares
 * about ONE absent field has to say so explicitly — the default state is "not measured",
 * never "measured as zero".
 */
fun analyticsTrip(
    seed: String,
    start: Instant = ANALYTICS_T0.minusSeconds(3600),
    end: Instant? = start.plusSeconds(600),
    distanceKm: Double? = 2.0,
    durationSeconds: Long? = 600,
    avgSpeedKph: Double? = 12.0,
    maxSpeedKph: Double? = 20.0,
    idleSeconds: Long? = 30,
    hardAccelerationEvents: Int? = 1,
    hardBrakingEvents: Int? = 0,
    fuelConsumptionLPer100Km: Double? = null,
    energyConsumptionWhPerKm: Double? = null,
    overallScore: Double? = null,
): TripSummary = TripSummary(
    schemaVersion = CURRENT_SCHEMA_VERSION,
    tripId = UUID.nameUUIDFromBytes(seed.toByteArray()),
    vehicleScope = "test_vehicle",
    startTime = start,
    endTime = end,
    distanceKm = distanceKm,
    durationSeconds = durationSeconds,
    avgSpeedKph = avgSpeedKph,
    maxSpeedKph = maxSpeedKph,
    idleSeconds = idleSeconds,
    hardAccelerationEvents = hardAccelerationEvents,
    hardBrakingEvents = hardBrakingEvents,
    speedConsistency = 90.0,
    fuelConsumptionLPer100Km = fuelConsumptionLPer100Km,
    energyConsumptionWhPerKm = energyConsumptionWhPerKm,
    drivingScore = overallScore?.let { analyticsScore(it) },
)

class FakeAnalyticsProvider(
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

/**
 * A repository that returns ONLY what a test explicitly stored.
 *
 * `getLatest` and `getHistory` read the same backing lists the narrator's typed accessors
 * go through, so a test asserting "the narrator says X" is asserting against the same data
 * path a production repository serves.
 */
class FakeAnalyticsRepository : VehicleRepository {
    val readings = linkedMapOf<String, MetricValue>()
    val histories = mutableMapOf<String, List<MetricValue.Success>>()
    val errorHistory = mutableMapOf<String, List<MetricValue.Error>>()
    val aggregatesByMetric = mutableMapOf<String, MetricAggregates>()
    val completedTrips = mutableListOf<TripSummary>()
    var current: TripSummary? = null
    var problem: String? = null

    override fun recordSnapshot(snapshot: TelemetrySnapshot) = Unit
    override fun getLatest(metricId: String): MetricValue.Success? = histories[metricId]?.firstOrNull()
    override fun getLatestOrError(metricId: String): MetricValue? = readings[metricId]
    override fun getHistory(
        metricId: String,
        start: Instant,
        end: Instant,
        limit: Int,
    ): List<MetricValue.Success> =
        histories[metricId].orEmpty()
            .filter { it.timestamp >= start && it.timestamp <= end }
            .take(limit)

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
    override fun removeTripsEndedBefore(cutoff: Instant): Int {
        val before = completedTrips.size
        completedTrips.removeAll { it.isPastRetention(cutoff) }
        return before - completedTrips.size
    }
    override fun removeAllTrips(): Int = completedTrips.size.also { completedTrips.clear() }
    override fun getTripHistoryProblem(): String? = problem
    override fun observeLatest(metricId: String): Flow<MetricValue.Success> = emptyFlow()
    override fun observeLatestMetrics(metricIds: Set<String>): Flow<Map<String, MetricValue>> = emptyFlow()
    override fun observeTrips(): Flow<TripSummary> = emptyFlow()
    override fun close() = Unit
}

fun analyticsQueries(
    repository: VehicleRepository,
    provider: VehicleDataProvider,
    clock: () -> Instant = { ANALYTICS_T0 },
): AnalyticsQueries = AnalyticsQueries(
    repository = repository,
    provider = provider,
    config = AnalyticsEngineConfig(),
    clock = clock,
)