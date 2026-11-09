package com.aurocopilot.domain.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant
import java.util.UUID

/**
 * Analytics domain model (post-Sprint-27 extension rung): the types the vehicle-telemetry
 * pipeline exchanges across module boundaries.
 *
 * Design rules this file follows, from the frozen docs and the accepted ACR posture
 * (ADR-070 ACR-E): metrics are ADDITIVE data, sourced from the vehicle layer or computed
 * deterministically — never from the model; every boxed type carries `schemaVersion`
 * (ADR-015); closed enums reject unknown values and never coerce (spec §0); and a metric
 * whose source is absent is reported UNAVAILABLE with a reason, never as a zero.
 *
 * The metrics are framed the way OBD-II frames them (speed, RPM, coolant temperature,
 * load, throttle, fuel level, …) but the SOURCE is the AAOS vehicle layer / emulator: a
 * metric that a given vehicle does not expose simply has no descriptor and no card. No
 * OBD-II transport (Bluetooth/Serial) exists anywhere in this pipeline.
 */
object MetricIds {
    // Vehicle-backed metrics — the id is the VehicleAdapter capability id (spec §4: the
    // internal domain id at the boundary; ADR-070 ACR-B). A binding whose capability is
    // absent from discovery produces no descriptor at all.
    const val VEHICLE_SPEED: String = "VEHICLE_SPEED"
    const val ENGINE_RPM: String = "ENGINE_RPM"
    const val COOLANT_TEMP: String = "COOLANT_TEMP"
    const val ENGINE_LOAD: String = "ENGINE_LOAD"
    const val THROTTLE_POSITION: String = "THROTTLE_POSITION"
    const val FUEL_LEVEL: String = "FUEL_LEVEL"
    const val ODOMETER: String = "ODOMETER"
    const val AMBIENT_TEMP: String = "AMBIENT_TEMP"
    const val HVAC_TEMPERATURE: String = "HVAC_TEMPERATURE_CONTROL"
    const val HVAC_POWER: String = "HVAC_POWER_CONTROL"
    const val HVAC_FAN_SPEED: String = "HVAC_FAN_CONTROL"
    const val AUDIO_VOLUME: String = "AUDIO_VOLUME_CONTROL"
    const val GEAR_SELECTION: String = "GEAR_SELECTION"
    const val IGNITION_STATE: String = "IGNITION_STATE"

    /** The vehicle's OWN low-fuel warning (a boolean the platform raises; never computed here). */
    const val FUEL_LEVEL_LOW: String = "FUEL_LEVEL_LOW"

    /** The vehicle's OWN range estimate, in metres (AOSP RANGE_REMAINING); never computed here. */
    const val RANGE_REMAINING: String = "RANGE_REMAINING"

    /** The vehicle's OWN oil-level classification (AOSP VehicleOilLevel code); a code, not a quantity. */
    const val ENGINE_OIL_LEVEL: String = "ENGINE_OIL_LEVEL"

    /** Instantaneous fuel use (L/h). No standard AAOS property: only a source that publishes it fills it. */
    const val ENGINE_FUEL_RATE: String = "ENGINE_FUEL_RATE"

    // ACR-D2 (ADR-119): mode-01 PIDs decoded only when the car reports them supported, and the
    // adapter's own supply-voltage reading (ATRV) — context-only telemetry, never a tool target.
    const val SHORT_FUEL_TRIM_B1: String = "SHORT_FUEL_TRIM_B1"
    const val LONG_FUEL_TRIM_B1: String = "LONG_FUEL_TRIM_B1"
    const val SHORT_FUEL_TRIM_B2: String = "SHORT_FUEL_TRIM_B2"
    const val LONG_FUEL_TRIM_B2: String = "LONG_FUEL_TRIM_B2"
    const val INTAKE_MANIFOLD_PRESSURE: String = "INTAKE_MANIFOLD_PRESSURE"
    const val TIMING_ADVANCE: String = "TIMING_ADVANCE"
    const val INTAKE_AIR_TEMP: String = "INTAKE_AIR_TEMP"
    const val MAF_AIR_FLOW: String = "MAF_AIR_FLOW"
    const val RUN_TIME_SINCE_START: String = "RUN_TIME_SINCE_START"
    const val DISTANCE_WITH_MIL_ON: String = "DISTANCE_WITH_MIL_ON"
    const val BAROMETRIC_PRESSURE: String = "BAROMETRIC_PRESSURE"
    const val CONTROL_MODULE_VOLTAGE: String = "CONTROL_MODULE_VOLTAGE"
    const val ENGINE_OIL_TEMP: String = "ENGINE_OIL_TEMP"

    /** Measured by the ELM327 at its own OBD pin 16 — the adapter's reading, not the car's. */
    const val ADAPTER_SUPPLY_VOLTAGE: String = "ADAPTER_SUPPLY_VOLTAGE"

    // EV telemetry metrics — per ACR-E (ADR-070); sourced from the vehicle layer
    const val EV_BATTERY_LEVEL: String = "EV_BATTERY_LEVEL"
    const val EV_CHARGE_PORT_CONNECTED: String = "EV_CHARGE_PORT_CONNECTED"
    const val EV_BATTERY_CAPACITY: String = "EV_BATTERY_CAPACITY"
    const val EV_INSTANTANEOUS_CHARGE_RATE: String = "EV_INSTANTANEOUS_CHARGE_RATE"

    // Derived metrics — computed by [AnalyticsEngine], never read from the vehicle.
    const val DERIVED_TRIP_DISTANCE: String = "DERIVED_TRIP_DISTANCE"
    const val DERIVED_TRIP_DURATION: String = "DERIVED_TRIP_DURATION"
    const val DERIVED_TRIP_AVG_SPEED: String = "DERIVED_TRIP_AVG_SPEED"
    const val DERIVED_TRIP_MAX_SPEED: String = "DERIVED_TRIP_MAX_SPEED"
    const val DERIVED_IDLE_TIME: String = "DERIVED_IDLE_TIME"
    const val DERIVED_HARD_ACCELERATIONS: String = "DERIVED_HARD_ACCELERATIONS"
    const val DERIVED_HARD_BRAKINGS: String = "DERIVED_HARD_BRAKINGS"
    const val DERIVED_SPEED_CONSISTENCY: String = "DERIVED_SPEED_CONSISTENCY"
    const val DERIVED_DRIVING_SCORE: String = "DERIVED_DRIVING_SCORE"
    const val DERIVED_FUEL_EFFICIENCY: String = "DERIVED_FUEL_EFFICIENCY"
    const val DERIVED_ENERGY_EFFICIENCY: String = "DERIVED_ENERGY_EFFICIENCY"
}

/** Reasons surfaced when a derived metric cannot be computed. Never a fabricated value. */
object UnavailableReasons {
    const val NO_SPEED_SOURCE = "vehicle exposes no speed signal"
    const val INSUFFICIENT_SAMPLES = "not enough samples yet"
    const val NO_CONSUMPTION_SOURCE = "vehicle exposes no fuel/energy-rate signal"
    const val NO_EFFICIENCY_REFERENCE = "no efficiency reference configured"
    const val TRIP_TOO_SHORT = "trip too short to score"
    const val NOT_YET_COMPUTED = "not computed yet"

    /**
     * The vehicle does not publish this signal at all (absent from the capability list, or
     * the binding was refused). Distinct from "no reading yet": this one will never arrive
     * on this vehicle, so a narrator may say so instead of implying it is still coming.
     */
    const val NO_SUCH_METRIC = "this vehicle exposes no such signal"

    /** Nothing has been recorded yet — distinct from a signal that does not exist. */
    const val NO_TELEMETRY_RECORDED = "no telemetry has been recorded yet"

    /**
     * ADR-092: the vehicle exposes a signal this answer reads, and the policy engine denies reading
     * it. Distinct from absence: the data may exist, this app may not use it for the answer.
     */
    const val SENSOR_NOT_PERMITTED = "a signal this answer reads is not permitted"
}

/** Closed category set for grouping metrics in the UI and in query answers. */
enum class MetricCategory {
    POWERTRAIN,     // speed, RPM, load, throttle, coolant
    ENERGY,         // fuel level, consumption, efficiency
    HVAC,           // cabin climate
    AUDIO,          // media volume
    CHASSIS,        // odometer, distance
    TRIP,           // per-trip aggregates
    ENVIRONMENT,    // ambient conditions
    OTHER,
}

/** Closed data-type set. Maps onto [Value] variants. */
enum class MetricDataType {
    FLOAT,      // Value.NumberValue
    INT,        // Value.NumberValue, integral
    BOOLEAN,    // Value.BooleanValue
    ENUM,       // Value.StringValue (known member)
    STRING,     // Value.StringValue (free text, e.g. VIN)
}

/** Where a metric's values come from. Closed set — extend together with a real producer. */
enum class MetricSource {
    /** Read from the vehicle layer (VehicleAdapter capability). */
    VEHICLE,

    /** Deterministically computed by [AnalyticsEngine]. */
    DERIVED,
}

/** How reliable a derived value is. */
enum class ConfidenceLevel {
    /** Computed directly from sufficient, fresh data. */
    HIGH,

    /** Computed from partial or short-window data. */
    MEDIUM,

    /** Computed from sparse/uncertain data; the UI states the uncertainty. */
    LOW,

    /** Could not be computed; [DerivedMetric.value] is null and a reason is stated. */
    UNAVAILABLE,
}

/**
 * Descriptor for one measurable quantity. [propertyId] names the VehicleAdapter capability a
 * VEHICLE-sourced metric reads through; DERIVED metrics have no property. [unit] is the unit
 * of the RAW value as delivered by the source (e.g. AAOS `PERF_VEHICLE_SPEED` is m/s) —
 * display conversion happens in the presentation layer, never by mutating stored values.
 */
data class MetricDescriptor(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String,
    val label: String,
    val category: MetricCategory,
    val dataType: MetricDataType,
    val unit: String?,
    val propertyId: String?,
    val source: MetricSource,
    val minSampleIntervalMs: Long,
    val supportsSubscription: Boolean,
    /** Documentation-only OBD-II mapping for the conceptual metric (no transport exists). */
    val conceptualObd2Pid: String? = null,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(id.isNotBlank()) { "MetricDescriptor.id must not be blank" }
        require(source != MetricSource.VEHICLE || propertyId != null) {
            "MetricDescriptor '$id': VEHICLE-sourced metrics must name their propertyId"
        }
    }
}

/**
 * One reading of a metric. Three outcomes, all explicit:
 *  - [Success] — a real value with the time it was read;
 *  - [Unavailable] — the source exists in concept but not on this vehicle / not yet
 *    readable; carries a stated reason (never a zero, never a stale value);
 *  - [Error] — the read failed; carries the pinned §6 [VehicleError].
 */
sealed interface MetricValue {
    val timestamp: Instant

    data class Success(
        val value: Value,
        override val timestamp: Instant,
    ) : MetricValue

    data class Unavailable(
        val reason: String,
        override val timestamp: Instant,
    ) : MetricValue

    data class Error(
        val error: VehicleError,
        override val timestamp: Instant,
    ) : MetricValue
}

/**
 * Vehicle-scoped batch of readings at a point in time, as recorded by the repository.
 * Successful reads and failed reads are kept separate by type so neither can masquerade as
 * the other.
 */
data class TelemetrySnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val vehicleScope: String,
    val timestamp: Instant,
    val metrics: Map<String, MetricValue.Success> = emptyMap(),
    val errors: Map<String, MetricValue.Error> = emptyMap(),
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(vehicleScope.isNotBlank()) { "TelemetrySnapshot.vehicleScope must not be blank" }
    }
}

/** Aggregated statistics for a numeric metric over a closed time window. */
data class MetricAggregates(
    val metricId: String,
    val windowStart: Instant,
    val windowEnd: Instant,
    val count: Long,
    val min: Double,
    val max: Double,
    val avg: Double,
) {
    init {
        require(count > 0) { "MetricAggregates.count must be > 0 for a computed aggregate" }
    }
}

/**
 * A deterministic, explainable driving score. [overall] is null exactly when no component
 * could be computed (the reason is stated). [coverage] is the share of the configured
 * weight that actually had data, so a score from 40% of the weights is presented as such.
 */
data class DrivingScore(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val overall: Double?,
    val components: List<DrivingScoreComponent>,
    val coverage: Double,
    val unavailableReason: String?,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(overall == null || overall in 0.0..100.0) {
            "DrivingScore.overall must be in [0, 100], was: $overall"
        }
        require(coverage in 0.0..1.0) { "DrivingScore.coverage must be in [0, 1], was: $coverage" }
        require(overall != null || unavailableReason != null) {
            "DrivingScore: an unavailable score must state its reason"
        }
    }
}

/** One scored dimension of [DrivingScore]; [formula] is the documented formula text. */
data class DrivingScoreComponent(
    val id: String,
    val label: String,
    val weight: Double,
    val score: Double?,
    val available: Boolean,
    val unavailableReason: String?,
    val formula: String,
    val detail: String?,
) {
    init {
        require(weight > 0.0) { "DrivingScoreComponent.weight must be > 0" }
        require(available == (score != null)) {
            "DrivingScoreComponent '$id': available == (score != null) must hold"
        }
        require(score == null || score in 0.0..100.0) {
            "DrivingScoreComponent '$id': score must be in [0, 100], was: $score"
        }
    }
}

/**
 * A trip: the interval between the first sustained movement and the following sustained
 * stop (this platform exposes no ignition signal, so movement is the trip boundary — the
 * definition is stated rather than implied). [endTime] is null while in progress; all
 * measured fields are null until the trip is finalized by [AnalyticsEngine].
 */
data class TripSummary(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val tripId: UUID,
    val vehicleScope: String,
    val startTime: Instant,
    val endTime: Instant?,
    val distanceKm: Double? = null,
    val durationSeconds: Long? = null,
    val avgSpeedKph: Double? = null,
    val maxSpeedKph: Double? = null,
    val idleSeconds: Long? = null,
    val hardAccelerationEvents: Int? = null,
    val hardBrakingEvents: Int? = null,
    val speedConsistency: Double? = null,
    /** ACR-D3 (ADR-120): seconds above the driver's own limit, from the vehicle's speed; null = not measured. */
    val speedingSeconds: Long? = null,
    val fuelConsumptionLPer100Km: Double? = null,
    val energyConsumptionWhPerKm: Double? = null,
    val drivingScore: DrivingScore? = null,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(vehicleScope.isNotBlank()) { "TripSummary.vehicleScope must not be blank" }
    }

    /** An in-progress trip has no end time; a completed one must have one. */
    val isInProgress: Boolean get() = endTime == null
}

/**
 * A derived (computed) metric. When [available] is false, [value] is null and
 * [unavailableReason] states why — the UI renders "unavailable" instead of a misleading 0,
 * and the agent-facing queries refuse to invent a number.
 */
data class DerivedMetric(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val metricId: String,
    val label: String,
    val category: MetricCategory,
    val unit: String?,
    val value: Value?,
    val available: Boolean,
    val unavailableReason: String?,
    val confidence: ConfidenceLevel,
    val computation: String,
    val sourceMetrics: List<String>,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(available == (value != null)) {
            "DerivedMetric '$metricId': available == (value != null) must hold"
        }
        require(available || unavailableReason != null) {
            "DerivedMetric '$metricId': an unavailable metric must state its reason"
        }
    }
}

/** Kilometres per hour in one metre per second. A physical constant, named so it is written once. */
const val KPH_PER_MPS: Double = 3.6
