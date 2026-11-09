package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.AnalyticsEngine
import com.aurocopilot.domain.analytics.AnalyticsEngineConfig
import com.aurocopilot.domain.analytics.ConfidenceLevel
import com.aurocopilot.domain.analytics.DerivedMetric
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.ScoreComponentIds
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.UnavailableReasons
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.sqrt

/**
 * Deterministic analytics engine (post-Sprint-27 extension rung). Every number is a pure
 * function of recorded samples; the SLM never computes any of it. Each formula is stated in
 * the KDoc of its function and repeated verbatim in the [DrivingScoreComponent.formula]
 * text a driver (or the agent) can read.
 *
 * Units: SI in, display units out — the vehicle layer delivers m/s and m/s², while trip
 * summaries and derived metrics carry km/h, km and seconds for presentation. The m/s→km/h
 * conversion lives in `mpsToKph` and is named in the tests that pin it.
 *
 * Absent data is never zero: metrics that cannot be computed are returned UNAVAILABLE with
 * a reason, and a driving-score component without input is unavailable rather than scored 0.
 */
class DeterministicAnalyticsEngine(
    private val config: AnalyticsEngineConfig = AnalyticsEngineConfig(),
) : AnalyticsEngine {

    override fun computeDerivedMetrics(
        snapshot: TelemetrySnapshot,
        history: Map<String, List<MetricValue.Success>>,
        currentTrip: TripSummary?,
    ): List<DerivedMetric> {
        val now = snapshot.timestamp
        val result = mutableListOf<DerivedMetric>()
        val speedSamples = speedSamples(history)

        if (currentTrip != null) {
            val windowEnd = currentTrip.endTime ?: now
            val tripSamples = speedSamples.filter {
                it.timestamp >= currentTrip.startTime && it.timestamp <= windowEnd
            }
            val distanceKm = integrateDistanceMeters(tripSamples) / 1000.0
            val durationSeconds = Duration.between(currentTrip.startTime, windowEnd).seconds
            val idleSeconds = stationarySeconds(tripSamples)
            val events = countEvents(tripSamples)
            val consistency = speedConsistency(tripSamples)
            val maxSpeedKph = (tripSamples.maxOfOrNull { it.value } ?: 0.0) * MPS_TO_KPH

            result += numberMetric(
                id = MetricIds.DERIVED_TRIP_DISTANCE,
                label = "Trip distance",
                category = MetricCategory.TRIP,
                unit = "km",
                value = distanceKm,
                confidence = ConfidenceLevel.HIGH,
                computation = "trapezoidal integration of speed samples",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = now,
            )
            result += numberMetric(
                id = MetricIds.DERIVED_TRIP_DURATION,
                label = "Trip duration",
                category = MetricCategory.TRIP,
                unit = "s",
                value = durationSeconds.toDouble(),
                confidence = ConfidenceLevel.HIGH,
                computation = "movement window duration",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = now,
            )
            val avgSpeedMetric = if (durationSeconds > 0) {
                numberMetric(
                    id = MetricIds.DERIVED_TRIP_AVG_SPEED,
                    label = "Average speed",
                    category = MetricCategory.TRIP,
                    unit = "km/h",
                    value = distanceKm / (durationSeconds / 3600.0),
                    confidence = ConfidenceLevel.HIGH,
                    computation = "distance / duration",
                    sources = listOf(MetricIds.VEHICLE_SPEED),
                    timestamp = now,
                )
            } else {
                unavailableMetric(
                    id = MetricIds.DERIVED_TRIP_AVG_SPEED,
                    label = "Average speed",
                    category = MetricCategory.TRIP,
                    unit = "km/h",
                    reason = UnavailableReasons.INSUFFICIENT_SAMPLES,
                    computation = "distance / duration",
                    sources = listOf(MetricIds.VEHICLE_SPEED),
                    timestamp = now,
                )
            }
            result += avgSpeedMetric
            result += numberMetric(
                id = MetricIds.DERIVED_TRIP_MAX_SPEED,
                label = "Maximum speed",
                category = MetricCategory.TRIP,
                unit = "km/h",
                value = maxSpeedKph,
                confidence = ConfidenceLevel.HIGH,
                computation = "max speed sample × 3.6",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = now,
            )
            result += numberMetric(
                id = MetricIds.DERIVED_IDLE_TIME,
                label = "Idle time",
                category = MetricCategory.TRIP,
                unit = "s",
                value = idleSeconds,
                confidence = ConfidenceLevel.HIGH,
                computation = "seconds with speed ≤ ${config.idleSpeedMps} m/s",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = now,
            )
            result += numberMetric(
                id = MetricIds.DERIVED_HARD_ACCELERATIONS,
                label = "Hard accelerations",
                category = MetricCategory.TRIP,
                unit = "events",
                value = events.first.toDouble(),
                confidence = ConfidenceLevel.HIGH,
                computation = "speed deltas ≥ ${config.hardAccelerationThresholdMps2} m/s²",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = now,
            )
            result += numberMetric(
                id = MetricIds.DERIVED_HARD_BRAKINGS,
                label = "Hard brakings",
                category = MetricCategory.TRIP,
                unit = "events",
                value = events.second.toDouble(),
                confidence = ConfidenceLevel.HIGH,
                computation = "speed deltas ≤ ${config.hardBrakingThresholdMps2} m/s²",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = now,
            )
            if (consistency != null) {
                result += numberMetric(
                    id = MetricIds.DERIVED_SPEED_CONSISTENCY,
                    label = "Speed consistency",
                    category = MetricCategory.TRIP,
                    unit = "score",
                    value = consistency,
                    confidence = ConfidenceLevel.MEDIUM,
                    computation = "100 − (speed CV / ${config.speedConsistencyTargetCv}) × 50",
                    sources = listOf(MetricIds.VEHICLE_SPEED),
                    timestamp = now,
                )
            }

            val provisional = currentTrip.copy(
                distanceKm = distanceKm,
                durationSeconds = durationSeconds,
                idleSeconds = idleSeconds.toLong(),
                hardAccelerationEvents = events.first,
                hardBrakingEvents = events.second,
                speedConsistency = consistency,
                maxSpeedKph = maxSpeedKph,
            )
            result += scoreMetric(scoreTrip(provisional, history), now)
        }

        rollingEfficiency(history, now)?.let { result += it }
        return result
    }

    override fun finalizeTrip(
        trip: TripSummary,
        history: Map<String, List<MetricValue.Success>>,
    ): TripSummary {
        val endTime = requireNotNull(trip.endTime) {
            "finalizeTrip requires a completed trip (endTime != null); got an in-progress trip"
        }
        val samples = speedSamples(history).filter {
            it.timestamp >= trip.startTime && it.timestamp <= endTime
        }
        val durationSeconds = Duration.between(trip.startTime, endTime).seconds
        val distanceMeters = integrateDistanceMeters(samples)
        val distanceKm = distanceMeters / 1000.0
        val durationHours = durationSeconds / 3600.0
        val avgSpeedKph = if (durationSeconds > 0) distanceKm / durationHours else null
        val maxSpeedKph = samples.maxOfOrNull { it.value }?.let { it * MPS_TO_KPH }
        val events = countEvents(samples)

        val finalized = trip.copy(
            endTime = endTime,
            distanceKm = distanceKm,
            durationSeconds = durationSeconds,
            avgSpeedKph = avgSpeedKph,
            maxSpeedKph = maxSpeedKph,
            idleSeconds = stationarySeconds(samples).toLong(),
            hardAccelerationEvents = events.first,
            hardBrakingEvents = events.second,
            speedConsistency = speedConsistency(samples),
            speedingSeconds = config.speedLimitMps()?.let { limit -> speedingSeconds(samples, limit) },
            fuelConsumptionLPer100Km = fuelConsumptionLPer100Km(history, trip.startTime, endTime, distanceKm),
            energyConsumptionWhPerKm = energyConsumptionWhPerKm(history, trip.startTime, endTime, distanceKm),
        )
        return finalized.copy(drivingScore = scoreTrip(finalized, history))
    }

    override fun scoreTrip(
        trip: TripSummary,
        history: Map<String, List<MetricValue.Success>>,
    ): DrivingScore {
        val weights = config.scoreWeights.asMap()
        val durationSeconds = trip.durationSeconds ?: 0L
        val scorable = durationSeconds >= config.minScorableTripDuration.seconds

        val components = listOf(
            eventRateComponent(
                id = ScoreComponentIds.SMOOTH_ACCELERATION,
                label = "Smooth acceleration",
                weight = weights.getValue(ScoreComponentIds.SMOOTH_ACCELERATION),
                events = trip.hardAccelerationEvents,
                scorable = scorable,
                durationSeconds = durationSeconds,
                eventName = "hard acceleration",
            ),
            eventRateComponent(
                id = ScoreComponentIds.BRAKING_BEHAVIOR,
                label = "Braking behavior",
                weight = weights.getValue(ScoreComponentIds.BRAKING_BEHAVIOR),
                events = trip.hardBrakingEvents,
                scorable = scorable,
                durationSeconds = durationSeconds,
                eventName = "hard braking",
            ),
            speedConsistencyComponent(
                weight = weights.getValue(ScoreComponentIds.SPEED_CONSISTENCY),
                consistency = trip.speedConsistency,
            ),
            idleTimeComponent(
                weight = weights.getValue(ScoreComponentIds.IDLE_TIME),
                idleSeconds = trip.idleSeconds,
                durationSeconds = durationSeconds,
            ),
            efficiencyComponent(
                weight = weights.getValue(ScoreComponentIds.EFFICIENCY),
                trip = trip,
            ),
        )

        val available = components.filter { it.available }
        val coverage = available.sumOf { it.weight }
        // ACR-D3 (ADR-120): the speeding component exists only when the trip has a speeding measure; it
        // is ADDITIVE (weight outside the partition), so without it the score is exactly as before.
        val speeding = speedingComponent(trip, scorable)
        val overall = if (available.isEmpty()) {
            null
        } else if (speeding?.available == true) {
            (available.sumOf { it.score!! * it.weight } + speeding.score!! * speeding.weight) / (coverage + speeding.weight)
        } else {
            available.sumOf { it.score!! * it.weight } / coverage
        }
        return DrivingScore(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            overall = overall,
            components = components + listOfNotNull(speeding),
            coverage = coverage,
            unavailableReason = if (overall == null) {
                "no scoreable component had data — " +
                    components.joinToString("; ") { "${it.id}: ${it.unavailableReason}" }
            } else null,
        )
    }

    // ------------------------------------------------------------------ trip math

    /**
     * Distance in metres: trapezoidal integration over consecutive samples,
     * Σ (v₁ + v₂) / 2 × Δt. Gaps longer than [AnalyticsEngineConfig.maxSampleGap] are skipped
     * (a sparse or interrupted stream must not be integrated as if the vehicle moved
     * uniformly). Samples must be sorted ascending by timestamp.
     */
    private fun integrateDistanceMeters(samples: List<SpeedSample>): Double {
        var metres = 0.0
        forEachGap(samples) { previous, current, seconds ->
            metres += (previous.value + current.value) / 2.0 * seconds
        }
        return metres
    }

    /** Seconds spent stationary (both endpoints ≤ [AnalyticsEngineConfig.idleSpeedMps]). */
    private fun stationarySeconds(samples: List<SpeedSample>): Double {
        var seconds = 0.0
        forEachGap(samples) { previous, current, dt ->
            if (previous.value <= config.idleSpeedMps && current.value <= config.idleSpeedMps) {
                seconds += dt
            }
        }
        return seconds
    }

    /**
     * Hard acceleration / braking events: for every gap, acceleration = Δv / Δt (m/s²);
     * a sample at or above [AnalyticsEngineConfig.hardAccelerationThresholdMps2] counts as
     * hard acceleration, at or below [AnalyticsEngineConfig.hardBrakingThresholdMps2] as
     * hard braking. Same-kind events closer than [AnalyticsEngineConfig.eventDebounce] count
     * once (one manoeuvre, not a burst of samples).
     */
    private fun countEvents(samples: List<SpeedSample>): Pair<Int, Int> {
        var accelerations = 0
        var brakings = 0
        var lastAccelerationAt: Instant? = null
        var lastBrakingAt: Instant? = null
        forEachGap(samples) { previous, current, dt ->
            if (dt <= 0.0) return@forEachGap
            val acceleration = (current.value - previous.value) / dt
            if (acceleration >= config.hardAccelerationThresholdMps2) {
                val last = lastAccelerationAt
                if (last == null || Duration.between(last, current.timestamp) >= config.eventDebounce) {
                    accelerations++
                    lastAccelerationAt = current.timestamp
                }
            } else if (acceleration <= config.hardBrakingThresholdMps2) {
                val last = lastBrakingAt
                if (last == null || Duration.between(last, current.timestamp) >= config.eventDebounce) {
                    brakings++
                    lastBrakingAt = current.timestamp
                }
            }
        }
        return accelerations to brakings
    }

    /**
     * Speed consistency, 0–100 (higher is steadier): coefficient of variation
     * cv = σ/μ over MOVING samples (> [AnalyticsEngineConfig.idleSpeedMps]); the score is
     * 100 − (cv / [AnalyticsEngineConfig.speedConsistencyTargetCv]) × 50, clamped — cv = 0
     * scores 100, cv = target scores 50, cv ≥ 2 × target scores 0. Null below 3 moving
     * samples (not enough signal to state a number).
     */
    private fun speedConsistency(samples: List<SpeedSample>): Double? {
        val moving = samples.filter { it.value > config.idleSpeedMps }
        if (moving.size < 3) return null
        val mean = moving.map { it.value }.average()
        if (mean <= 0.0 || config.speedConsistencyTargetCv <= 0.0) return null
        val variance = moving.sumOf { (it.value - mean) * (it.value - mean) } / moving.size
        val cv = sqrt(variance) / mean
        return (100.0 - (cv / config.speedConsistencyTargetCv) * config.speedConsistencyLossAtTarget).coerceIn(0.0, 100.0)
    }

    /**
     * Fuel consumption (L/100km): litres used (mean fuel rate in L/h × trip hours) / distance (km)
     * × 100 — the doc previously omitted the duration term the code has always applied.
     */
    private fun fuelConsumptionLPer100Km(
        history: Map<String, List<MetricValue.Success>>,
        start: Instant,
        end: Instant,
        distanceKm: Double,
    ): Double? {
        if (distanceKm < config.minTripDistanceKm) return null
        val rates = numericSamples(history, config.fuelRateMetricId).filter {
            it.first >= start && it.first <= end
        }.map { it.second }
        if (rates.size < config.minEfficiencySamples) return null
        val meanRateLPerHour = rates.average()
        val litresUsed = meanRateLPerHour * (Duration.between(start, end).seconds / 3600.0)
        return litresUsed / distanceKm * 100.0
    }

    /** Energy consumption (Wh/km): mean battery power (kW) / distance (km) × 1000. */
    private fun energyConsumptionWhPerKm(
        history: Map<String, List<MetricValue.Success>>,
        start: Instant,
        end: Instant,
        distanceKm: Double,
    ): Double? {
        if (distanceKm < config.minTripDistanceKm) return null
        val powers = numericSamples(history, config.batteryPowerMetricId).filter {
            it.first >= start && it.first <= end
        }.map { it.second }
        if (powers.size < config.minEfficiencySamples) return null
        val meanPowerKw = powers.average()
        val energyKwh = meanPowerKw * (Duration.between(start, end).seconds / 3600.0)
        return energyKwh * 1000.0 / distanceKm
    }

    /**
     * Rolling instantaneous efficiency from the most recent window, when the vehicle exposes
     * the needed signals. No AAOS property publishes a fuel rate, so on a real car this stays
     * silent; only the simulator publishes one (and its figure is SIMULATED by construction).
     */
    private fun rollingEfficiency(
        history: Map<String, List<MetricValue.Success>>,
        now: Instant,
    ): DerivedMetric? {
        val windowStart = now.minus(ROLLING_WINDOW)
        val fuelRates = numericSamples(history, config.fuelRateMetricId)
            .filter { it.first >= windowStart }
            .map { it.second }
        // Fuel used and distance covered must be measured over the SAME samples. The rate is averaged
        // over every sample in the window (idle included), so the speed must be too: averaging only
        // the moving samples divided idle-diluted litres by a moving-only distance and understated
        // consumption whenever the car idled. A window spent (almost) stopped has no meaningful
        // L/100km and states nothing.
        val speeds = numericSamples(history, MetricIds.VEHICLE_SPEED)
            .filter { it.first >= windowStart }
            .map { it.second }
        if (fuelRates.size >= config.minEfficiencySamples && speeds.isNotEmpty()) {
            val meanSpeedKph = speeds.average() * MPS_TO_KPH
            if (meanSpeedKph > config.idleSpeedMps * MPS_TO_KPH) {
                return numberMetric(
                    id = MetricIds.DERIVED_FUEL_EFFICIENCY,
                    label = "Fuel efficiency",
                    category = MetricCategory.ENERGY,
                    unit = "L/100km",
                    value = fuelRates.average() / meanSpeedKph * 100.0,
                    confidence = ConfidenceLevel.MEDIUM,
                    computation = "rolling fuel rate (L/h) / speed (km/h) × 100",
                    sources = listOf(config.fuelRateMetricId, MetricIds.VEHICLE_SPEED),
                    timestamp = now,
                )
            }
        }
        val powers = numericSamples(history, config.batteryPowerMetricId)
            .filter { it.first >= windowStart }
            .map { it.second }
        if (powers.size >= config.minEfficiencySamples && speeds.isNotEmpty()) {
            val meanSpeedKph = speeds.average() * MPS_TO_KPH
            if (meanSpeedKph > config.idleSpeedMps * MPS_TO_KPH) {
                return numberMetric(
                    id = MetricIds.DERIVED_ENERGY_EFFICIENCY,
                    label = "Energy efficiency",
                    category = MetricCategory.ENERGY,
                    unit = "Wh/km",
                    value = powers.average() * 1000.0 / meanSpeedKph,
                    confidence = ConfidenceLevel.MEDIUM,
                    computation = "rolling battery power (kW) / speed (km/h) × 1000",
                    sources = listOf(config.batteryPowerMetricId, MetricIds.VEHICLE_SPEED),
                    timestamp = now,
                )
            }
        }
        return null
    }

    // ------------------------------------------------------------------ score components

    /**
     * ACR-D3 (ADR-120): seconds above [limitMps], holding each speed sample until the next one; a gap
     * longer than the sample-gap limit counts nothing (never an assumed speed).
     */
    private fun speedingSeconds(samples: List<SpeedSample>, limitMps: Double): Long {
        var ms = 0L
        for ((a, b) in samples.zipWithNext()) {
            val step = Duration.between(a.timestamp, b.timestamp)
            if (step.isNegative || step > config.maxSampleGap) continue
            if (a.value > limitMps) ms += step.toMillis()
        }
        return ms / 1000
    }

    /** ACR-D3: 100 − 400 × the share of moving time above the limit (25 % or more scores 0). */
    private fun speedingComponent(trip: TripSummary, scorable: Boolean): DrivingScoreComponent? {
        val seconds = trip.speedingSeconds ?: return null
        val formula = "100 − 400 × (seconds above your limit ÷ moving seconds), clamped to [0, 100]"
        val moving = (trip.durationSeconds ?: 0L) - (trip.idleSeconds ?: 0L)
        if (!scorable || moving <= 0) {
            return DrivingScoreComponent(
                id = ScoreComponentIds.SPEEDING, label = "Speed limit", weight = config.speedingWeight,
                score = null, available = false, unavailableReason = UnavailableReasons.TRIP_TOO_SHORT,
                formula = formula, detail = null,
            )
        }
        val share = seconds.toDouble() / moving
        return DrivingScoreComponent(
            id = ScoreComponentIds.SPEEDING, label = "Speed limit", weight = config.speedingWeight,
            score = (100.0 - config.speedingLossPerShare * share).coerceIn(0.0, 100.0), available = true, unavailableReason = null,
            formula = formula, detail = "$seconds s above your limit in $moving s moving",
        )
    }

    /**
     * Event-rate component: 100 − 25 × (events/hour), clamped to [0, 100]. 0 events → 100;
     * 4 events/hour → 0. Trips shorter than the scoring floor yield UNAVAILABLE rather than
     * an extreme rate extrapolated from a minute of driving.
     */
    private fun eventRateComponent(
        id: String,
        label: String,
        weight: Double,
        events: Int?,
        scorable: Boolean,
        durationSeconds: Long,
        eventName: String,
    ): DrivingScoreComponent {
        val formula = "100 − 25 × $eventName events/hour, clamped to [0, 100]"
        if (!scorable || events == null || durationSeconds <= 0) {
            return DrivingScoreComponent(
                id = id,
                label = label,
                weight = weight,
                score = null,
                available = false,
                unavailableReason = UnavailableReasons.TRIP_TOO_SHORT,
                formula = formula,
                detail = null,
            )
        }
        val hours = durationSeconds / 3600.0
        val rate = events / hours
        return DrivingScoreComponent(
            id = id,
            label = label,
            weight = weight,
            score = (100.0 - rate * config.eventLossPerHourlyEvent).coerceIn(0.0, 100.0),
            available = true,
            unavailableReason = null,
            formula = formula,
            detail = String.format(
                Locale.ROOT,
                "%d %s event%s (%.1f/h)",
                events,
                eventName,
                if (events == 1) "" else "s",
                rate,
            ),
        )
    }

    /** Consistency component: the already-computed 0–100 consistency score. */
    private fun speedConsistencyComponent(
        weight: Double,
        consistency: Double?,
    ): DrivingScoreComponent = DrivingScoreComponent(
        id = ScoreComponentIds.SPEED_CONSISTENCY,
        label = "Speed consistency",
        weight = weight,
        score = consistency,
        available = consistency != null,
        unavailableReason = if (consistency == null) UnavailableReasons.INSUFFICIENT_SAMPLES else null,
        formula = "100 − (speed CV / target CV) × 50, clamped to [0, 100]",
        detail = consistency?.let { String.format(Locale.ROOT, "consistency %.0f/100", it) },
    )

    /**
     * Idle component: 100 − 200 × idle ratio, clamped — no idling scores 100, idling half
     * the trip scores 0.
     */
    private fun idleTimeComponent(
        weight: Double,
        idleSeconds: Long?,
        durationSeconds: Long,
    ): DrivingScoreComponent {
        val formula = "100 − 200 × (idle seconds / trip seconds), clamped to [0, 100]"
        if (idleSeconds == null || durationSeconds <= 0) {
            return DrivingScoreComponent(
                id = ScoreComponentIds.IDLE_TIME,
                label = "Idle time",
                weight = weight,
                score = null,
                available = false,
                unavailableReason = UnavailableReasons.INSUFFICIENT_SAMPLES,
                formula = formula,
                detail = null,
            )
        }
        val ratio = idleSeconds.toDouble() / durationSeconds
        return DrivingScoreComponent(
            id = ScoreComponentIds.IDLE_TIME,
            label = "Idle time",
            weight = weight,
            score = (100.0 - ratio * config.idleLossPerShare).coerceIn(0.0, 100.0),
            available = true,
            unavailableReason = null,
            formula = formula,
            detail = String.format(
                Locale.ROOT,
                "%d s idling (%.0f%% of trip)",
                idleSeconds,
                ratio * 100.0,
            ),
        )
    }

    /**
     * Efficiency component: 100 × (reference consumption / actual consumption), clamped to
     * [0, 100] — at the reference the component scores 100. It is UNAVAILABLE (never 0)
     * when the vehicle exposes no consumption signal, or when no reference is configured:
     * a reference is a per-vehicle constant and must be supplied, not invented.
     */
    private fun efficiencyComponent(
        weight: Double,
        trip: TripSummary,
    ): DrivingScoreComponent {
        val fuel = trip.fuelConsumptionLPer100Km
        val energy = trip.energyConsumptionWhPerKm
        val referenceFuel = config.referenceFuelConsumptionLPer100Km
        val referenceEnergy = config.referenceEnergyConsumptionWhPerKm
        val formula = "100 × (reference consumption / actual consumption), clamped to [0, 100]"
        return when {
            fuel != null && fuel > 0.0 && referenceFuel != null && referenceFuel > 0.0 ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = (100.0 * referenceFuel / fuel).coerceIn(0.0, 100.0),
                    available = true,
                    unavailableReason = null,
                    formula = formula,
                    detail = String.format(
                        Locale.ROOT,
                        "%.1f L/100km vs reference %.1f L/100km",
                        fuel,
                        referenceFuel,
                    ),
                )
            energy != null && energy > 0.0 && referenceEnergy != null && referenceEnergy > 0.0 ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = (100.0 * referenceEnergy / energy).coerceIn(0.0, 100.0),
                    available = true,
                    unavailableReason = null,
                    formula = formula,
                    detail = String.format(
                        Locale.ROOT,
                        "%.0f Wh/km vs reference %.0f Wh/km",
                        energy,
                        referenceEnergy,
                    ),
                )
            fuel != null || energy != null ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = null,
                    available = false,
                    unavailableReason = UnavailableReasons.NO_EFFICIENCY_REFERENCE,
                    formula = formula,
                    detail = null,
                )
            else ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = null,
                    available = false,
                    unavailableReason = UnavailableReasons.NO_CONSUMPTION_SOURCE,
                    formula = formula,
                    detail = null,
                )
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun scoreMetric(score: DrivingScore, timestamp: Instant): DerivedMetric {
        val overall = score.overall
        return if (overall != null) {
            numberMetric(
                id = MetricIds.DERIVED_DRIVING_SCORE,
                label = "Driving score",
                category = MetricCategory.TRIP,
                unit = "score",
                value = overall,
                confidence = if (score.coverage >= config.highConfidenceCoverage) {
                    ConfidenceLevel.HIGH
                } else {
                    ConfidenceLevel.MEDIUM
                },
                computation = "weighted average of available components " +
                    "(coverage ${(score.coverage * 100).toInt()}%)",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = timestamp,
            )
        } else {
            unavailableMetric(
                id = MetricIds.DERIVED_DRIVING_SCORE,
                label = "Driving score",
                category = MetricCategory.TRIP,
                unit = "score",
                reason = score.unavailableReason ?: UnavailableReasons.NOT_YET_COMPUTED,
                computation = "weighted average of available components",
                sources = listOf(MetricIds.VEHICLE_SPEED),
                timestamp = timestamp,
            )
        }
    }

    private fun numberMetric(
        id: String,
        label: String,
        category: MetricCategory,
        unit: String,
        value: Double,
        confidence: ConfidenceLevel,
        computation: String,
        sources: List<String>,
        timestamp: Instant,
    ): DerivedMetric = DerivedMetric(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        metricId = id,
        label = label,
        category = category,
        unit = unit,
        value = Value.NumberValue(value),
        available = true,
        unavailableReason = null,
        confidence = confidence,
        computation = computation,
        sourceMetrics = sources,
        timestamp = timestamp,
    )

    private fun unavailableMetric(
        id: String,
        label: String,
        category: MetricCategory,
        unit: String,
        reason: String,
        computation: String,
        sources: List<String>,
        timestamp: Instant,
    ): DerivedMetric = DerivedMetric(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        metricId = id,
        label = label,
        category = category,
        unit = unit,
        value = null,
        available = false,
        unavailableReason = reason,
        confidence = ConfidenceLevel.UNAVAILABLE,
        computation = computation,
        sourceMetrics = sources,
        timestamp = timestamp,
    )

    /** History is stored newest-first by the repository; the engine works oldest-first. */
    private fun speedSamples(history: Map<String, List<MetricValue.Success>>): List<SpeedSample> =
        (history[MetricIds.VEHICLE_SPEED] ?: emptyList())
            .mapNotNull { reading ->
                (reading.value as? Value.NumberValue)?.let {
                    SpeedSample(timestamp = reading.timestamp, value = it.v)
                }
            }
            .sortedBy { it.timestamp }

    private fun numericSamples(
        history: Map<String, List<MetricValue.Success>>,
        metricId: String,
    ): List<Pair<Instant, Double>> =
        (history[metricId] ?: emptyList()).mapNotNull { reading ->
            (reading.value as? Value.NumberValue)?.let { reading.timestamp to it.v }
        }

    private inline fun forEachGap(
        samples: List<SpeedSample>,
        action: (previous: SpeedSample, current: SpeedSample, seconds: Double) -> Unit,
    ) {
        for (index in 1 until samples.size) {
            val previous = samples[index - 1]
            val current = samples[index]
            val seconds = Duration.between(previous.timestamp, current.timestamp).toMillis() / 1000.0
            if (seconds <= 0.0 || seconds > config.maxSampleGap.seconds) continue
            action(previous, current, seconds)
        }
    }

    private data class SpeedSample(val timestamp: Instant, val value: Double)

    companion object {
        /** m/s → km/h for display-unit fields on trip summaries and derived metrics. */
        const val MPS_TO_KPH: Double = 3.6

        /** Window for the rolling instantaneous-efficiency metric. */
        private val ROLLING_WINDOW: Duration = Duration.ofMinutes(5)
    }
}
