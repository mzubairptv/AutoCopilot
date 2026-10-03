package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.VehicleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The pump between a [VehicleDataProvider] and a [VehicleRepository] (post-Sprint-27
 * extension rung): subscribes to every discovered metric and records each reading as a
 * single-metric snapshot. The repository then owns trip detection, derived-metric
 * materialization, and persistence — the collector decides nothing.
 *
 * Lifecycle is explicit: [start] once, [stop] to cancel. Completed flows and failed
 * subscriptions are recorded as errors on the repository (disclosed to the UI), and a
 * subscription that ends simply stops contributing — no polling loop, no retry storm.
 */
class TelemetryCollector(
    private val provider: VehicleDataProvider,
    private val repository: VehicleRepository,
    private val scope: CoroutineScope,
    private val vehicleScope: String = "default_vehicle",
) {

    private var jobs: List<Job> = emptyList()

    /** Whether the collector currently holds subscriptions. */
    val isRunning: Boolean get() = jobs.isNotEmpty()

    /** Subscribe to all discovered metrics; a second call is a no-op until [stop]. */
    fun start() {
        if (jobs.isNotEmpty()) return
        jobs = provider.getAvailableMetrics().map { descriptor ->
            scope.launch {
                provider.subscribeToMetric(descriptor.id).collect { reading ->
                    when (reading) {
                        is MetricValue.Success -> repository.recordSnapshot(
                            TelemetrySnapshot(
                                vehicleScope = vehicleScope,
                                timestamp = reading.timestamp,
                                metrics = mapOf(descriptor.id to reading),
                            ),
                        )
                        is MetricValue.Error -> repository.recordSnapshot(
                            TelemetrySnapshot(
                                vehicleScope = vehicleScope,
                                timestamp = reading.timestamp,
                                errors = mapOf(descriptor.id to reading),
                            ),
                        )
                        // Unavailable readings carry no data point; there is nothing to
                        // record until the source produces one.
                        is MetricValue.Unavailable -> Unit
                    }
                }
            }
        }
    }

    /** Cancel all subscriptions. Safe to call more than once. */
    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
    }
}
