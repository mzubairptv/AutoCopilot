package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.AnalyticsEngineConfig
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.UnavailableReasons
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.VehicleRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The typed, deterministic analytics query surface (post-Sprint-27 extension rung): every
 * answer comes from recorded telemetry or the [com.aurocopilot.domain.analytics.AnalyticsEngine]'s
 * stored results. The SLM may EXPLAIN an answer; it must never produce a number — a query
 * whose data does not exist says `available = false` with a reason instead of guessing.
 *
 * Answers are flat `Map<String, Value>` records using the platform's tagged-union value type
 * (spec §1/ADR-016): one entry per scalar fact. Collections (trip lists, score components)
 * are indexed keys (`trip.0.id`, `component.<id>.score`). Units are carried explicitly in
 * `<key>.unit` entries so a consumer never has to guess.
 *
 * Wiring status (deliberate): these are the functions a wired tool surface would call. The
 * MVP tool catalog is FROZEN at eight entries (spec §3.1) and the decode grammar is built
 * from it, so registering new tools is a frozen-boundary change gated on an accepted ACR —
 * nothing in the production turn pipeline calls this class yet. See the rung's report for
 * the exact ACR the wiring needs.
 */
class AnalyticsQueries(
    private val repository: VehicleRepository,
    private val provider: VehicleDataProvider,
    private val config: AnalyticsEngineConfig = AnalyticsEngineConfig(),
    private val clock: () -> Instant = { Instant.now() },
) {

    /** Latest value (or explicit unavailable/error state) for every discovered metric. */
    fun getVehicleStatus(): Map<String, Value> {
        val out = linkedMapOf<String, Value>()
        out["provider"] = Value.StringValue(provider.providerId)
        out["timestampEpochMs"] = epochMs(clock())
        for (descriptor in provider.getAvailableMetrics()) {
            val reading = repository.getLatestOrError(descriptor.id)
            val prefix = "metric.${descriptor.id}"
            descriptor.unit?.let { out["$prefix.unit"] = Value.StringValue(it) }
            when (reading) {
                is MetricValue.Success -> {
                    out["$prefix.available"] = Value.BooleanValue(true)
                    out["$prefix.value"] = reading.value
                    out["$prefix.timestampEpochMs"] = epochMs(reading.timestamp)
                }
                is MetricValue.Unavailable -> {
                    out["$prefix.available"] = Value.BooleanValue(false)
                    out["$prefix.reason"] = Value.StringValue(reading.reason)
                }
                is MetricValue.Error -> {
                    out["$prefix.available"] = Value.BooleanValue(false)
                    out["$prefix.reason"] = Value.StringValue(
                        "read failed (${reading.error.type.name})",
                    )
                }
                null -> {
                    out["$prefix.available"] = Value.BooleanValue(false)
                    out["$prefix.reason"] = Value.StringValue("no reading recorded yet")
                }
            }
        }
        return out
    }

    /** Current trip when one is open, else the most recent completed trip in the last 7 days. */
    fun getCurrentTrip(): Map<String, Value> {
        val current = repository.getCurrentTrip()
        if (current != null) return tripAnswer(current, isCurrent = true)
        val recent = repository.getTrips(clock().minus(Duration.ofDays(RECENT_TRIP_LOOKBACK_DAYS)), clock()).firstOrNull()
            ?: return unavailable("no trip recorded in the last 7 days")
        return tripAnswer(recent, isCurrent = false)
    }

    /** Completed trips, newest first, up to [limit] (capped at [MAX_TRIP_LIST]). */
    fun getTripHistory(limit: Int = 10): Map<String, Value> {
        val capped = limit.coerceIn(1, MAX_TRIP_LIST)
        val trips = repository.getTrips(Instant.EPOCH, clock()).filter { !it.isInProgress }.take(capped)
        if (trips.isEmpty()) return unavailable("no completed trips recorded")
        val out = linkedMapOf<String, Value>()
        out["count"] = Value.NumberValue(trips.size.toDouble())
        trips.forEachIndexed { index, trip ->
            val prefix = "trip.$index"
            out["$prefix.id"] = Value.StringValue(trip.tripId.toString())
            out["$prefix.startTimeEpochMs"] = epochMs(trip.startTime)
            trip.endTime?.let { out["$prefix.endTimeEpochMs"] = epochMs(it) }
            trip.distanceKm?.let { out["$prefix.distanceKm"] = Value.NumberValue(it) }
            trip.durationSeconds?.let { out["$prefix.durationSeconds"] = Value.NumberValue(it.toDouble()) }
            trip.avgSpeedKph?.let { out["$prefix.avgSpeedKph"] = Value.NumberValue(it) }
            trip.maxSpeedKph?.let { out["$prefix.maxSpeedKph"] = Value.NumberValue(it) }
            trip.idleSeconds?.let { out["$prefix.idleSeconds"] = Value.NumberValue(it.toDouble()) }
            trip.hardAccelerationEvents?.let { out["$prefix.hardAccelerationEvents"] = Value.NumberValue(it.toDouble()) }
            trip.hardBrakingEvents?.let { out["$prefix.hardBrakingEvents"] = Value.NumberValue(it.toDouble()) }
            trip.drivingScore?.overall?.let { out["$prefix.drivingScore"] = Value.NumberValue(it) }
        }
        return out
    }

    /** Aggregated analytics over [period]: totals, means, and the data-coverage caveat. */
    fun getDrivingAnalytics(period: Duration = Duration.ofHours(24)): Map<String, Value> {
        val trips = repository
            .getTrips(clock().minus(period), clock())
            .filter { !it.isInProgress }
        if (trips.isEmpty()) {
            return unavailable("no completed trips in the requested period")
        }
        val out = linkedMapOf<String, Value>()
        out["tripCount"] = Value.NumberValue(trips.size.toDouble())
        out["periodSeconds"] = Value.NumberValue(period.seconds.toDouble())
        out["totalDistanceKm"] = Value.NumberValue(trips.sumOf { it.distanceKm ?: 0.0 })
        out["totalDurationSeconds"] =
            Value.NumberValue(trips.sumOf { (it.durationSeconds ?: 0L).toDouble() })
        out["totalIdleSeconds"] =
            Value.NumberValue(trips.sumOf { (it.idleSeconds ?: 0L).toDouble() })
        out["totalHardAccelerations"] =
            Value.NumberValue(trips.sumOf { (it.hardAccelerationEvents ?: 0).toDouble() })
        out["totalHardBrakings"] =
            Value.NumberValue(trips.sumOf { (it.hardBrakingEvents ?: 0).toDouble() })
        val scores = trips.mapNotNull { it.drivingScore?.overall }
        if (scores.isEmpty()) {
            out["scoreAvailable"] = Value.BooleanValue(false)
            out["scoreReason"] = Value.StringValue(UnavailableReasons.TRIP_TOO_SHORT)
        } else {
            out["scoreAvailable"] = Value.BooleanValue(true)
            out["averageDrivingScore"] = Value.NumberValue(scores.average())
        }
        out["scoredTrips"] = Value.NumberValue(scores.size.toDouble())
        out["tripsWithData"] = Value.NumberValue(
            trips.count { it.distanceKm != null }.toDouble(),
        )
        return out
    }

    /** The most recent trip with a driving score, component by component (explainable). */
    fun getDrivingScore(): Map<String, Value> {
        val trip = repository.getTrips(Instant.EPOCH, clock())
            .firstOrNull { !it.isInProgress && it.drivingScore != null }
            ?: return unavailable("no scored trip recorded yet")
        val score = trip.drivingScore ?: return unavailable("no scored trip recorded yet")
        return scoreAnswer(trip, score)
    }

    /** Consumption/efficiency of the most recent trip that has one; never invented. */
    fun getEfficiency(): Map<String, Value> {
        val trip = repository.getTrips(Instant.EPOCH, clock())
            .firstOrNull {
                !it.isInProgress &&
                    (it.fuelConsumptionLPer100Km != null || it.energyConsumptionWhPerKm != null)
            }
            ?: return unavailable(
                "no trip carries a consumption measurement — ${consumptionAvailabilityReason()}",
            )
        val out = linkedMapOf<String, Value>()
        out["tripId"] = Value.StringValue(trip.tripId.toString())
        trip.fuelConsumptionLPer100Km?.let {
            out["fuelConsumptionLPer100Km"] = Value.NumberValue(it)
        }
        trip.energyConsumptionWhPerKm?.let {
            out["energyConsumptionWhPerKm"] = Value.NumberValue(it)
        }
        return out
    }

    /** Non-diagnostic health: freshness/availability per metric, plus persistence problems. */
    fun getVehicleHealth(): Map<String, Value> {
        val out = linkedMapOf<String, Value>()
        val now = clock()
        var fresh = 0
        var stale = 0
        var noData = 0
        for (descriptor in provider.getAvailableMetrics()) {
            val reading = repository.getLatestOrError(descriptor.id)
            val prefix = "metric.${descriptor.id}"
            when (reading) {
                is MetricValue.Success -> {
                    val status = if (
                        reading.timestamp >= now.minusMillis(descriptor.minSampleIntervalMs * 10)
                    ) {
                        fresh++
                        "FRESH"
                    } else {
                        stale++
                        "STALE"
                    }
                    out["$prefix.status"] = Value.StringValue(status)
                    out["$prefix.provenance"] = Value.StringValue("TELEMETRY")
                }
                is MetricValue.Unavailable -> {
                    noData++
                    out["$prefix.status"] = Value.StringValue("NO_DATA")
                    out["$prefix.provenance"] = Value.StringValue("UNAVAILABLE")
                    out["$prefix.reason"] = Value.StringValue(reading.reason)
                }
                is MetricValue.Error -> {
                    noData++
                    out["$prefix.status"] = Value.StringValue("NO_DATA")
                    out["$prefix.provenance"] = Value.StringValue("UNAVAILABLE")
                    out["$prefix.reason"] = Value.StringValue("read failed (${reading.error.type.name})")
                }
                null -> {
                    noData++
                    out["$prefix.status"] = Value.StringValue("NO_DATA")
                    out["$prefix.provenance"] = Value.StringValue("UNAVAILABLE")
                }
            }
        }
        out["freshCount"] = Value.NumberValue(fresh.toDouble())
        out["staleCount"] = Value.NumberValue(stale.toDouble())
        out["noDataCount"] = Value.NumberValue(noData.toDouble())
        out["tripHistoryProblem"] = repository.getTripHistoryProblem()
            ?.let { Value.StringValue(it) }
            ?: Value.NullValue
        // Stated explicitly: no diagnostic codes source exists on this platform, so no fault
        // claim is made — the absence is data, not a clean bill of health.
        out["diagnosticSourceAvailable"] = Value.BooleanValue(false)
        return out
    }

    /** History summary for one metric: latest, count, min/max/avg over the window. */
    fun getMetricHistory(metricId: String, from: Instant, to: Instant): Map<String, Value> {
        val descriptor = provider.getAvailableMetrics().firstOrNull { it.id == metricId }
        val history = repository.getHistory(metricId, from, to)
        if (history.isEmpty()) {
            return unavailable("no history for '$metricId' in the requested window")
        }
        val out = linkedMapOf<String, Value>()
        out["metricId"] = Value.StringValue(metricId)
        descriptor?.unit?.let { out["unit"] = Value.StringValue(it) }
        out["count"] = Value.NumberValue(history.size.toDouble())
        history.firstOrNull()?.let {
            out["latest"] = it.value
            out["latestTimestampEpochMs"] = epochMs(it.timestamp)
        }
        repository.getAggregates(metricId, from, to)?.let { aggregates ->
            out["min"] = Value.NumberValue(aggregates.min)
            out["max"] = Value.NumberValue(aggregates.max)
            out["avg"] = Value.NumberValue(aggregates.avg)
        }
        return out
    }

    /** Field-wise comparison of two recorded trips; deltas only where both sides have data. */
    fun compareTrips(firstTripId: UUID, secondTripId: UUID): Map<String, Value> {
        val first = repository.getTrip(firstTripId)
            ?: return unavailable("trip $firstTripId is not recorded")
        val second = repository.getTrip(secondTripId)
            ?: return unavailable("trip $secondTripId is not recorded")
        val out = linkedMapOf<String, Value>()
        out["firstTripId"] = Value.StringValue(first.tripId.toString())
        out["secondTripId"] = Value.StringValue(second.tripId.toString())
        first.distanceKm?.let { a -> out["first.distanceKm"] = Value.NumberValue(a) }
        second.distanceKm?.let { b -> out["second.distanceKm"] = Value.NumberValue(b) }
        first.distanceKm?.let { a ->
            second.distanceKm?.let { b ->
                out["delta.distanceKm"] = Value.NumberValue(b - a)
            }
        }
        first.avgSpeedKph?.let { a -> out["first.avgSpeedKph"] = Value.NumberValue(a) }
        second.avgSpeedKph?.let { b -> out["second.avgSpeedKph"] = Value.NumberValue(b) }
        first.avgSpeedKph?.let { a ->
            second.avgSpeedKph?.let { b ->
                out["delta.avgSpeedKph"] = Value.NumberValue(b - a)
            }
        }
        first.idleSeconds?.let { a -> out["first.idleSeconds"] = Value.NumberValue(a.toDouble()) }
        second.idleSeconds?.let { b -> out["second.idleSeconds"] = Value.NumberValue(b.toDouble()) }
        first.idleSeconds?.let { a ->
            second.idleSeconds?.let { b ->
                out["delta.idleSeconds"] = Value.NumberValue((b - a).toDouble())
            }
        }
        val firstScore = first.drivingScore?.overall
        val secondScore = second.drivingScore?.overall
        if (firstScore != null && secondScore != null) {
            out["delta.drivingScore"] = Value.NumberValue(secondScore - firstScore)
        } else {
            out["scoreComparisonAvailable"] = Value.BooleanValue(false)
            out["scoreComparisonReason"] = Value.StringValue(
                "at least one trip has no score — ${UnavailableReasons.TRIP_TOO_SHORT}",
            )
        }
        return out
    }

    // ------------------------------------------------------------------ typed accessors
    //
    // The `Map<String, Value>` methods above are the WIRE-shaped answers (spec §1/ADR-016),
    // which is what a model or a tool would receive. The accessors below are the same data
    // with its TYPES intact, for a deterministic narrator.
    //
    // They deliberately return domain objects ([MetricValue], [TripSummary], [DrivingScore])
    // rather than re-parsing the maps above: parsing a flat map back into a typed value is
    // how a narrator ends up printing "null" as if it were a number. One retrieval path,
    // two shapes, no round trip through a string key.

    /** Every discovered metric with its latest reading, for a live status roll-up. */
    fun metricStatuses(): List<MetricStatus> {
        val now = clock()
        return provider.getAvailableMetrics().map { descriptor ->
            val reading = repository.getLatestOrError(descriptor.id)
            MetricStatus(
                id = descriptor.id,
                unit = descriptor.unit,
                reading = reading,
                ageSeconds = (reading as? MetricValue.Success)?.let {
                    java.time.Duration.between(it.timestamp, now).seconds
                },
            )
        }
    }

    /** The open trip if there is one, else the most recent COMPLETED trip (never in-progress). */
    fun latestTrip(): TripSummary? {
        repository.getCurrentTrip()?.let { return it }
        return repository.getTrips(Instant.EPOCH, clock()).firstOrNull { !it.isInProgress }
    }

    /** Completed trips, newest first. */
    fun completedTrips(limit: Int = 10): List<TripSummary> =
        repository.getTrips(Instant.EPOCH, clock())
            .filter { !it.isInProgress }
            .take(limit.coerceIn(1, MAX_TRIP_LIST))

    /** The most recent trip that carries a score, plus the score itself. */
    fun latestScore(): Pair<TripSummary, DrivingScore>? =
        repository.getTrips(Instant.EPOCH, clock())
            .firstOrNull { !it.isInProgress && it.drivingScore != null }
            ?.let { it to it.drivingScore!! }

    /** Aggregates over a period, typed. Distances/durations are null when nothing ran. */
    fun periodSummary(period: Duration): PeriodSummary {
        val trips = repository.getTrips(clock().minus(period), clock()).filter { !it.isInProgress }
        val distances = trips.mapNotNull { it.distanceKm }
        val durations = trips.mapNotNull { it.durationSeconds }
        return PeriodSummary(
            tripCount = trips.size,
            totalDistanceKm = if (distances.isEmpty()) null else distances.sum(),
            totalDurationSeconds = if (durations.isEmpty()) null else durations.sum(),
            totalIdleSeconds = trips.sumOf { it.idleSeconds ?: 0L },
        )
    }

    /**
     * Data-health counts, typed. Deliberately about DATA availability, never diagnosis. ADR-092:
     * only the signals [include] admits are counted (the narrator passes its sensor gate).
     */
    fun healthSummary(include: (String) -> Boolean = { true }): HealthSummary {
        val now = clock()
        var fresh = 0
        var stale = 0
        var noData = 0
        for (descriptor in provider.getAvailableMetrics().filter { include(it.id) }) {
            when (val reading = repository.getLatestOrError(descriptor.id)) {
                is MetricValue.Success ->
                    if (reading.timestamp >= now.minusMillis(descriptor.minSampleIntervalMs * 10)) {
                        fresh++
                    } else {
                        stale++
                    }
                else -> noData++
            }
        }
        return HealthSummary(
            freshCount = fresh,
            staleCount = stale,
            noDataCount = noData,
            tripHistoryProblem = repository.getTripHistoryProblem(),
        )
    }

    /** Min/max/avg of one metric over a window, typed; nulls when nothing was recorded. */
    fun seriesSummary(metricId: String, from: Instant, to: Instant): SeriesSummary {
        val aggregates = repository.getAggregates(metricId, from, to)
        return SeriesSummary(
            metricId = metricId,
            count = aggregates?.count ?: 0L,
            min = aggregates?.min,
            max = aggregates?.max,
            avg = aggregates?.avg,
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun tripAnswer(trip: TripSummary, isCurrent: Boolean): Map<String, Value> {
        val out = linkedMapOf<String, Value>()
        out["isCurrent"] = Value.BooleanValue(isCurrent)
        out["tripId"] = Value.StringValue(trip.tripId.toString())
        out["startTimeEpochMs"] = epochMs(trip.startTime)
        out["endTimeEpochMs"] = trip.endTime?.let { epochMs(it) } ?: Value.NullValue
        trip.distanceKm?.let { out["distanceKm"] = Value.NumberValue(it) }
        trip.durationSeconds?.let { out["durationSeconds"] = Value.NumberValue(it.toDouble()) }
        trip.avgSpeedKph?.let { out["avgSpeedKph"] = Value.NumberValue(it) }
        trip.maxSpeedKph?.let { out["maxSpeedKph"] = Value.NumberValue(it) }
        trip.idleSeconds?.let { out["idleSeconds"] = Value.NumberValue(it.toDouble()) }
        trip.hardAccelerationEvents?.let { out["hardAccelerationEvents"] = Value.NumberValue(it.toDouble()) }
        trip.hardBrakingEvents?.let { out["hardBrakingEvents"] = Value.NumberValue(it.toDouble()) }
        trip.speedConsistency?.let { out["speedConsistency"] = Value.NumberValue(it) }
        trip.drivingScore?.overall?.let { out["drivingScore"] = Value.NumberValue(it) }
        return out
    }

    private fun scoreAnswer(trip: TripSummary, score: DrivingScore): Map<String, Value> {
        val out = linkedMapOf<String, Value>()
        out["tripId"] = Value.StringValue(trip.tripId.toString())
        score.overall?.let { out["overall"] = Value.NumberValue(it) }
        out["coverage"] = Value.NumberValue(score.coverage)
        score.unavailableReason?.let { out["unavailableReason"] = Value.StringValue(it) }
        for (component in score.components) {
            val prefix = "component.${component.id}"
            out["$prefix.available"] = Value.BooleanValue(component.available)
            component.score?.let { out["$prefix.score"] = Value.NumberValue(it) }
            out["$prefix.weight"] = Value.NumberValue(component.weight)
            out["$prefix.formula"] = Value.StringValue(component.formula)
            component.detail?.let { out["$prefix.detail"] = Value.StringValue(it) }
            component.unavailableReason?.let { out["$prefix.reason"] = Value.StringValue(it) }
        }
        return out
    }

    /** Why no consumption number can exist on this vehicle, stated from discovery. */
    private fun consumptionAvailabilityReason(): String {
        val ids = provider.getAvailableMetrics().map { it.id }.toSet()
        val hasFuel = ids.contains(config.fuelRateMetricId)
        val hasPower = ids.contains(config.batteryPowerMetricId)
        return if (!hasFuel && !hasPower) {
            UnavailableReasons.NO_CONSUMPTION_SOURCE
        } else {
            UnavailableReasons.INSUFFICIENT_SAMPLES
        }
    }

    private fun unavailable(reason: String): Map<String, Value> = linkedMapOf(
        "available" to Value.BooleanValue(false),
        "reason" to Value.StringValue(reason),
    )

    private fun epochMs(instant: Instant): Value =
        Value.NumberValue(instant.toEpochMilli().toDouble())

    companion object {
        /** Upper bound for [getTripHistory] so one query cannot flood a small model. */
        const val MAX_TRIP_LIST: Int = 50
    }
}

/** How far back "my last trip" looks when no trip is in progress. */
private const val RECENT_TRIP_LOOKBACK_DAYS: Long = 7L
