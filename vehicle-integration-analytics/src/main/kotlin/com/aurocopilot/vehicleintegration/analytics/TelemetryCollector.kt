package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.VehicleRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
 *
 * A subscription that FAILS TO START is a value here too, never a crash: establishing one
 * can throw (an image whose property type contradicts the binding, a permission revoked
 * between discovery and subscribe), and an exception escaping this `launch` reaches the
 * platform's uncaught-exception handler and kills the process. Measured on the AAOS
 * emulator (2026-10-03, `ENGINE_RPM` published as an integer where the binding declared a
 * float): the whole app died three seconds after launch because one metric could not be
 * read. A metric the platform cannot read is a card that says so — it must never be the
 * reason the driver loses the screen.
 *
 * The one periodic job this class runs is a CLOCK TICK, not a polling loop: it re-records a
 * deliberately EMPTY snapshot every [tickIntervalMs] so the repository's wall-clock trip
 * rules (the end-of-trip hold) can be evaluated while the vehicle is stationary. It carries
 * no metric reading, so it can never enter history, aggregates or a chart — measured on the
 * AAOS emulator 2026-10-03, where the change-driven property stream delivers nothing at all
 * while a car is parked and a sample-only transition check could never end a trip.
 */
class TelemetryCollector(
    private val provider: VehicleDataProvider,
    private val repository: VehicleRepository,
    private val scope: CoroutineScope,
    private val vehicleScope: String = "default_vehicle",
    private val tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS,
    private val clock: () -> Instant = { Instant.now() },
) {

    private var jobs: List<Job> = emptyList()

    /** Whether the collector currently holds subscriptions. */
    val isRunning: Boolean get() = jobs.isNotEmpty()

    /** Subscribe to all discovered metrics; a second call is a no-op until [stop]. */
    fun start() {
        if (jobs.isNotEmpty()) return
        val subscriptions = provider.getAvailableMetrics().map { descriptor ->
            scope.launch {
                val stream = try {
                    provider.subscribeToMetric(descriptor.id)
                } catch (failure: Exception) {
                    // Disclose on the repository's own error channel and stop contributing;
                    // the other metrics keep their own subscriptions.
                    recordSubscriptionFailure(descriptor.id, failure)
                    return@launch
                }
                stream.collect { reading ->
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
        val heartbeat = scope.launch {
            while (isActive) {
                delay(tickIntervalMs)
                repository.recordSnapshot(
                    TelemetrySnapshot(vehicleScope = vehicleScope, timestamp = clock()),
                )
            }
        }
        jobs = subscriptions + heartbeat
    }

    /** Cancel all subscriptions and the clock tick. Safe to call more than once. */
    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
    }

    /**
     * Records a subscription that could not even be established, preserving the adapter's
     * own typed error when it threw one (so a type/validation failure stays a validation
     * failure rather than being flattened) and mapping anything else onto the pinned
     * VEHICLE_ERROR. Either way the UI sees "unavailable — <reason>" on that one card.
     */
    private fun recordSubscriptionFailure(metricId: String, failure: Exception) {
        val now = clock()
        val error = when (failure) {
            is VehicleAdapterException -> failure.error
            else -> VehicleError(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                errorId = UUID.randomUUID(),
                type = ErrorType.VEHICLE_ERROR,
                internalDetail = "subscribeToMetric('$metricId') failed: " +
                    "${failure::class.simpleName}: ${failure.message}",
                // A template key, not a message: the localized wording is a later layer's job.
                userTemplateKey = "error.vehicle.vehicle_error",
                correlationId = null,
                layer = ErrorLayer.L8,
                timestamp = now,
            )
        }
        repository.recordSnapshot(
            TelemetrySnapshot(
                vehicleScope = vehicleScope,
                timestamp = now,
                errors = mapOf(metricId to MetricValue.Error(error = error, timestamp = now)),
            ),
        )
    }

    private companion object {
        /**
         * Clock-tick period. Short enough that the trip end-hold resolves within a tenth of
         * its configured window, long enough to be invisible on battery; the tick records no
         * data, so its cost is one empty snapshot.
         */
        const val DEFAULT_TICK_INTERVAL_MS: Long = 5_000
    }
}
