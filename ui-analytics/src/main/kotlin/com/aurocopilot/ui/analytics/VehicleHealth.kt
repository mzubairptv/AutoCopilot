package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import java.time.Instant

/**
 * Non-diagnostic vehicle health (post-Sprint-27 extension rung): what the dashboard can
 * honestly say about the vehicle's DATA — which signals are fresh, stale, or absent, and
 * whether trip persistence reported a problem. It makes NO mechanical-fault claim, because
 * this platform exposes no diagnostic-code source; the card states that absence instead of
 * presenting a clean bill of health.
 *
 * Provenance is explicit, per the rung's requirement to distinguish actual telemetry from
 * calculated values from unavailable data. The fourth class the requirement names — AI
 * interpretation — has no producer in this rung, so it is deliberately NOT modeled here
 * (a taxonomy member with no producer is a defect; the agent-facing health summary is where
 * that class will land).
 */
enum class HealthStatus { FRESH, STALE, NO_DATA }

/** Where an entry's information comes from. */
enum class HealthProvenance {
    /** Read from the vehicle layer. */
    TELEMETRY,

    /** Computed deterministically (e.g. the driving score). */
    CALCULATED,

    /** The source that would produce this data is absent or failed. */
    UNAVAILABLE,
}

/** One health line: a metric (or computed value) and its data status. */
data class HealthEntry(
    val key: String,
    val labelFallback: String,
    val status: HealthStatus,
    val provenance: HealthProvenance,
    val reason: String?,
)

/** The dashboard's health snapshot; [hasIssues] drives whether the issue list is shown. */
data class VehicleHealthModel(
    val entries: List<HealthEntry>,
    val freshCount: Int,
    val staleCount: Int,
    val noDataCount: Int,
    val tripHistoryProblem: String?,
    val diagnosticSourceAvailable: Boolean,
    /** The closed kind of [tripHistoryProblem]; the card shows only its localised sentence. */
    val tripHistoryProblemKind: com.aurocopilot.domain.analytics.TripHistoryProblem? = null,
) {
    val hasIssues: Boolean
        get() = staleCount > 0 || noDataCount > 0 || tripHistoryProblem != null
}

/**
 * Build the health snapshot from current readings. Pure and deterministic so the rules are
 * unit-testable: a [MetricValue.Success] is FRESH until it ages past [STALE_AFTER];
 * unavailable/error/missing readings are NO_DATA with their reason; the driving score is a
 * CALCULATED entry.
 */
fun buildVehicleHealth(
    descriptors: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    latestScore: DrivingScore?,
    tripHistoryProblem: String?,
    now: Instant,
    /**
     * Host-render finding (2026-10-11): whether the binding's diagnostics source actually reported
     * codes. Defaults to false (no source — the platform case and the dashboard's); the Diagnostics
     * surface passes what its source said, so a simulated build listing demo codes never also says
     * "no diagnostic-code source".
     */
    diagnosticSourceAvailable: Boolean = false,
    tripHistoryProblemKind: com.aurocopilot.domain.analytics.TripHistoryProblem? = null,
): VehicleHealthModel {
    var fresh = 0
    var stale = 0
    var noData = 0
    val entries = descriptors.map { descriptor ->
        when (val reading = readings[descriptor.id]) {
            is MetricValue.Success -> {
                if (isStale(reading.timestamp, now)) {
                    stale++
                    HealthEntry(
                        key = descriptor.id,
                        labelFallback = descriptor.label,
                        status = HealthStatus.STALE,
                        provenance = HealthProvenance.TELEMETRY,
                        reason = null,
                    )
                } else {
                    fresh++
                    HealthEntry(
                        key = descriptor.id,
                        labelFallback = descriptor.label,
                        status = HealthStatus.FRESH,
                        provenance = HealthProvenance.TELEMETRY,
                        reason = null,
                    )
                }
            }
            is MetricValue.Unavailable -> {
                noData++
                HealthEntry(
                    key = descriptor.id,
                    labelFallback = descriptor.label,
                    status = HealthStatus.NO_DATA,
                    provenance = HealthProvenance.UNAVAILABLE,
                    reason = reading.reason,
                )
            }
            is MetricValue.Error -> {
                noData++
                HealthEntry(
                    key = descriptor.id,
                    labelFallback = descriptor.label,
                    status = HealthStatus.NO_DATA,
                    provenance = HealthProvenance.UNAVAILABLE,
                    reason = "read failed (${reading.error.type.name})",
                )
            }
            null -> {
                noData++
                HealthEntry(
                    key = descriptor.id,
                    labelFallback = descriptor.label,
                    status = HealthStatus.NO_DATA,
                    provenance = HealthProvenance.UNAVAILABLE,
                    reason = null,
                )
            }
        }
    }

    val scoreEntry = HealthEntry(
        key = MetricIds.DERIVED_DRIVING_SCORE,
        labelFallback = "Driving score",
        status = if (latestScore?.overall != null) HealthStatus.FRESH else HealthStatus.NO_DATA,
        provenance = if (latestScore?.overall != null) {
            HealthProvenance.CALCULATED
        } else {
            HealthProvenance.UNAVAILABLE
        },
        reason = latestScore?.unavailableReason,
    )

    return VehicleHealthModel(
        entries = entries + scoreEntry,
        freshCount = fresh,
        staleCount = stale,
        noDataCount = noData,
        tripHistoryProblem = tripHistoryProblem,
        diagnosticSourceAvailable = diagnosticSourceAvailable,
        tripHistoryProblemKind = tripHistoryProblemKind,
    )
}
