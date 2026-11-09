package com.aurocopilot.domain.analytics

import java.time.Duration

/**
 * Deterministic analytics engine (post-Sprint-27 extension rung): every derived number the
 * platform reports is computed HERE — pure Kotlin, no side effects, no model calls. The SLM
 * may afterwards EXPLAIN a number; it may never produce one.
 *
 * Implementations are pure functions of their inputs; the repository persists whatever the
 * engine returns, and the UI formats it.
 */
interface AnalyticsEngine {

    /**
     * Derived metrics for the current moment: trip progress, idle time, event counts, speed
     * consistency, consumption/efficiency when the vehicle exposes the needed signals, and
     * the latest driving score. Metrics whose inputs are missing come back UNAVAILABLE with
     * a reason — never as a zero.
     */
    fun computeDerivedMetrics(
        snapshot: TelemetrySnapshot,
        history: Map<String, List<MetricValue.Success>>,
        currentTrip: TripSummary?,
    ): List<DerivedMetric>

    /**
     * Finalize a completed trip from its speed samples: distance (trapezoidal integration),
     * duration, average/maximum speed, idle seconds, hard acceleration/braking events, speed
     * consistency, consumption/efficiency where signals exist — then attach [scoreTrip]'s
     * driving score. [trip] must carry a non-null [TripSummary.endTime].
     */
    fun finalizeTrip(
        trip: TripSummary,
        history: Map<String, List<MetricValue.Success>>,
    ): TripSummary

    /** The explainable driving score for a finalized (or in-progress) trip. */
    fun scoreTrip(
        trip: TripSummary,
        history: Map<String, List<MetricValue.Success>>,
    ): DrivingScore
}

/** Vehicle type — selects which consumption formula applies. Closed set. */
enum class VehicleType {
    ICE,        // internal combustion: L/100km
    BEV,        // battery electric: Wh/km
    UNKNOWN,    // no formula selected; efficiency stays unavailable
}

/**
 * Fixed component weights for [DrivingScore]. The sum must be 1.0 so a score computed from a
 * subset of components can be renormalized by the AVAILABLE weights and still be comparable
 * to a full-coverage score; [DrivingScore.coverage] records how much of the weight had data.
 */
data class ScoreWeights(
    val smoothAcceleration: Double = 0.25,
    val brakingBehavior: Double = 0.25,
    val speedConsistency: Double = 0.20,
    val idleTime: Double = 0.15,
    val efficiency: Double = 0.15,
) {
    init {
        val sum = smoothAcceleration + brakingBehavior + speedConsistency + idleTime + efficiency
        require(kotlin.math.abs(sum - 1.0) < 1e-9) {
            "ScoreWeights must sum to 1.0, was: $sum — a renormalized score is only " +
                "comparable when the weights are a partition"
        }
    }

    /** Weight map keyed by [ScoreComponentIds]. */
    fun asMap(): Map<String, Double> = mapOf(
        ScoreComponentIds.SMOOTH_ACCELERATION to smoothAcceleration,
        ScoreComponentIds.BRAKING_BEHAVIOR to brakingBehavior,
        ScoreComponentIds.SPEED_CONSISTENCY to speedConsistency,
        ScoreComponentIds.IDLE_TIME to idleTime,
        ScoreComponentIds.EFFICIENCY to efficiency,
    )
}

/** Stable component ids used by scores, queries and UI breakdowns. */
object ScoreComponentIds {
    const val SMOOTH_ACCELERATION: String = "smooth_acceleration"
    const val BRAKING_BEHAVIOR: String = "braking_behavior"
    const val SPEED_CONSISTENCY: String = "speed_consistency"
    const val IDLE_TIME: String = "idle_time"
    const val EFFICIENCY: String = "efficiency"

    /** ACR-D3 (ADR-120): time above the driver's own speed limit — present only when one is set. */
    const val SPEEDING: String = "speeding"
}

/**
 * Engine tuning — thresholds and references that make the formulas explicit and testable.
 * Units are SI (m/s, m/s², seconds) because the vehicle layer reports SI; display conversion
 * is the presentation layer's job (m/s→km/h named in its tests).
 */
data class AnalyticsEngineConfig(
    /** Acceleration at or above this (m/s²) counts as a hard acceleration event. */
    val hardAccelerationThresholdMps2: Double = 2.5,
    /** Deceleration at or below this (m/s²) counts as a hard braking event. */
    val hardBrakingThresholdMps2: Double = -2.5,
    /** Minimum spacing between two counted events of the same kind. */
    val eventDebounce: Duration = Duration.ofSeconds(2),
    /** At or below this speed (m/s) the vehicle counts as stationary (idle) within a trip. */
    val idleSpeedMps: Double = 0.3,
    /** Sample gaps longer than this are ignored in distance/idle/event integration. */
    val maxSampleGap: Duration = Duration.ofSeconds(10),
    /** Trips shorter than this (or below [minTripDistanceKm]) get no acceleration/braking score. */
    val minScorableTripDuration: Duration = Duration.ofSeconds(60),
    /** Minimum trip distance used for efficiency computation. */
    val minTripDistanceKm: Double = 0.05,
    /** Speed-consistency target: coefficient of variation at which the component scores 50. */
    val speedConsistencyTargetCv: Double = 0.35,
    /** Minimum consumption samples for an efficiency number. */
    val minEfficiencySamples: Int = 5,
    /** Score component weights. */
    val scoreWeights: ScoreWeights = ScoreWeights(),
    /**
     * ACR-D3 (ADR-120): the driver's own speed limit (m/s), read when a trip is finalized; null = no
     * speeding measure, and the score is then exactly what it was before ACR-D3.
     */
    val speedLimitMps: () -> Double? = { null },
    /**
     * ACR-D3: the speeding component's weight, ADDITIVE to the five-way partition above (which still
     * sums to 1.0 and still defines coverage): a score without a speeding measure is unchanged.
     */
    val speedingWeight: Double = 0.10,
    /** ICE efficiency reference (L/100km) — the value the efficiency component scores 100 at. */
    val referenceFuelConsumptionLPer100Km: Double? = null,
    /** BEV efficiency reference (Wh/km) — the value the efficiency component scores 100 at. */
    val referenceEnergyConsumptionWhPerKm: Double? = null,
    /** Vehicle type for consumption formula selection. */
    val vehicleType: VehicleType = VehicleType.UNKNOWN,
    /** Metric read as the instantaneous fuel rate (L/h) when the vehicle exposes one. */
    val fuelRateMetricId: String = "ENGINE_FUEL_RATE",
    /** Metric read as battery power (kW) when the vehicle exposes one. */
    val batteryPowerMetricId: String = "HV_BATTERY_POWER_KW",
    /** Points the speed-consistency component loses at [speedConsistencyTargetCv]. */
    val speedConsistencyLossAtTarget: Double = 50.0,
    /** Points the speeding component loses per unit of the moving time spent above the driver's limit. */
    val speedingLossPerShare: Double = 400.0,
    /** Points a hard-acceleration or hard-braking component loses per event per hour. */
    val eventLossPerHourlyEvent: Double = 25.0,
    /** Points the idle component loses per unit of the trip spent idling. */
    val idleLossPerShare: Double = 200.0,
    /** The share of the score's weight that must be measured for the score to be stated with high confidence. */
    val highConfidenceCoverage: Double = 0.75,
)
