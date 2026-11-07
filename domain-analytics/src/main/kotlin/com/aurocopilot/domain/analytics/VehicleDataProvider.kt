package com.aurocopilot.domain.analytics

import com.aurocopilot.domain.Value
import kotlinx.coroutines.flow.Flow

/**
 * The vehicle-data abstraction (post-Sprint-27 extension rung): the ONLY analytics-facing
 * source of raw vehicle readings. Consumers (repository, engine, UI state, agent queries)
 * depend on this port and never on a concrete vehicle API — the UI in particular must not
 * touch AAOS or `VehicleAdapter` directly.
 *
 * The port is deliberately shaped so the implementation can be swapped without its
 * consumers changing:
 *  - discovery is explicit via [getAvailableMetrics] — a vehicle that lacks a capability
 *    simply omits its descriptor (the app graph binds one provider over whichever
 *    [com.aurocopilot.domain.VehicleAdapter] rung is active);
 *  - reads are point-in-time ([readMetric], [readMetrics]);
 *  - live updates are push-based ([subscribeToMetric]) and report failures ON the flow as
 *    [MetricValue.Error] — a subscription path never throws success and never fabricates a
 *    value (the ADR-019 D1 posture, restated at this layer).
 *
 * Fail-closed contract, mapped to the pinned §6 taxonomy:
 *  - unknown metric id                       -> CAPABILITY_ERROR
 *  - capability absent / not readable        -> CAPABILITY_ERROR / PERMISSION_ERROR
 *  - value type does not match the descriptor-> VALIDATION_ERROR
 *  - vehicle unavailable / read failure      -> VEHICLE_ERROR
 * No silent defaults, no fabricated values.
 */
interface VehicleDataProvider {

    /** Provider identity for diagnostics and capability negotiation. */
    val providerId: String

    /** Every metric this provider can currently serve, discovered from the vehicle. */
    fun getAvailableMetrics(): List<MetricDescriptor>

    /** Point-in-time read of one metric; failures come back as [MetricValue.Error]. */
    fun readMetric(metricId: String): MetricValue

    /** Best-effort batch read; per-metric failures stay per-metric in the returned map. */
    fun readMetrics(metricIds: Set<String>): Map<String, MetricValue>

    /**
     * Live updates for one metric. Emits [MetricValue.Success] on change, [MetricValue.Error]
     * if the subscription fails, and completes when unsubscribed. Errors are values on this
     * flow, never thrown from the subscription call itself.
     */
    fun subscribeToMetric(metricId: String): Flow<MetricValue>
}

/** True when [value] is a value a slot of [dataType] would accept (spec §0, post-coercion). */
fun Value.matches(dataType: MetricDataType): Boolean = when (dataType) {
    MetricDataType.FLOAT, MetricDataType.INT -> this is Value.NumberValue
    MetricDataType.BOOLEAN -> this is Value.BooleanValue
    MetricDataType.ENUM, MetricDataType.STRING -> this is Value.StringValue
}

/**
 * Plan Phase 5: where the bound vehicle's data comes from — declared by whoever BINDS the adapter,
 * because the frozen `VehicleState` wire shape carries no provenance (adding one is an ACR) and a
 * simulated value must never be presented as a measurement.
 *
 * Closed set (spec §0): an origin this enum does not name is rejected, never coerced.
 */
enum class VehicleDataOrigin {
    /** Read from the platform's vehicle property service (on an emulator: its VHAL simulation). */
    PLATFORM,

    /** Produced by AuroCopilot's own deterministic drive simulator — every value is synthetic. */
    SIMULATED,

    /**
     * ACR-O1 (ADR-086, ADR-091): read from the car's OBD-II port through a paired ELM327-class
     * Bluetooth adapter, read-only. It labels a diagnostics READING on a PLATFORM build, and —
     * ACR-H1 (ADR-099, amending ADR-091 D4) — a head unit's whole graph, whose vehicle binding is
     * the OBD-II live adapter. The graph enforces the pairing both ways.
     */
    OBD_ADAPTER,

    /**
     * ACR-H3 (ADR-135): no vehicle at all — an aftermarket Android infotainment unit with no
     * `android.car`, no VHAL, no CAN bus and no OBD-II adapter. The binding is
     * `InfoOnlyVehicleAdapter`, which discovers nothing, reads nothing and controls nothing, so every
     * vehicle surface states that vehicle data is unavailable. It is NOT a simulation: no value is
     * ever produced under this origin, real or synthetic. The graph enforces the pairing both ways.
     */
    INFO_ONLY,
}
