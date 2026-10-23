package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.VehicleRepositoryConfig
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Collector-rung tests (post-Sprint-27 extension): [TelemetryCollector] is the pump between
 * the provider and the repository. What is pinned: start subscribes to EVERY discovered
 * metric (through the real provider over the mock adapter), an Error reading is recorded on
 * the error channel, and an Unavailable reading contributes nothing — absence has no data
 * point to record.
 */
class TelemetryCollectorTest {

    private val t0: Instant = Instant.parse("2026-01-01T00:00:00Z")
    private val errorId: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000ee")

    private fun descriptor(id: String): MetricDescriptor = MetricDescriptor(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        label = id,
        category = MetricCategory.POWERTRAIN,
        dataType = MetricDataType.FLOAT,
        unit = "x",
        propertyId = id,
        source = MetricSource.VEHICLE,
        minSampleIntervalMs = 1_000,
        supportsSubscription = true,
    )

    private class FakeProvider(
        private val descriptors: List<MetricDescriptor>,
        private val streams: Map<String, Flow<MetricValue>>,
        private val subscribeFailures: Map<String, VehicleAdapterException> = emptyMap(),
    ) : VehicleDataProvider {
        override val providerId: String = "fake-provider"
        override fun getAvailableMetrics(): List<MetricDescriptor> = descriptors
        override fun readMetric(metricId: String): MetricValue =
            MetricValue.Unavailable("not read in this test", Instant.EPOCH)
        override fun readMetrics(metricIds: Set<String>): Map<String, MetricValue> =
            metricIds.associateWith { readMetric(it) }
        override fun subscribeToMetric(metricId: String): Flow<MetricValue> {
            // Establishing a subscription can throw BEFORE a flow exists — the shape the
            // AAOS emulator produced for a property whose published type contradicts the
            // binding (emulator crash log, 2026-10-03).
            subscribeFailures[metricId]?.let { throw it }
            return streams[metricId] ?: emptyFlow()
        }
    }

    /**
     * The crash this pins (AAOS emulator-5554, 2026-10-03, real crash log): establishing a
     * subscription THREW inside the collector's `launch`, the exception escaped to the
     * platform's uncaught-exception handler, and the whole app died three seconds after
     * launch — over one metric the vehicle could not supply. A `SupervisorJob` does not
     * help: an unhandled `launch` failure is still reported as uncaught.
     *
     * It must be a value on the repository's error channel instead, and the OTHER metrics
     * must keep working.
     */
    @Test
    fun `a subscription that fails to start is recorded as an error, not a crash`() = runBlocking {
        val validationFailure = VehicleAdapterException(
            VehicleError(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                errorId = errorId,
                type = ErrorType.VALIDATION_ERROR,
                internalDetail = "Invalid property type. Expected: class java.lang.Float, " +
                    "but was: class java.lang.Integer",
                userTemplateKey = "error.vehicle.validation_error",
                correlationId = null,
                layer = ErrorLayer.L8,
                timestamp = t0,
            ),
        )
        val provider = FakeProvider(
            descriptors = listOf(descriptor("BROKEN_METRIC"), descriptor(MetricIds.VEHICLE_SPEED)),
            streams = mapOf(
                MetricIds.VEHICLE_SPEED to flowOf(
                    MetricValue.Success(Value.NumberValue(12.0), t0),
                ),
            ),
            subscribeFailures = mapOf("BROKEN_METRIC" to validationFailure),
        )
        val repository = InMemoryVehicleRepository(clock = { t0 })
        val collector = TelemetryCollector(
            provider = provider,
            repository = repository,
            scope = CoroutineScope(Dispatchers.Default),
            // The error is stamped with the collector's clock, so the test window must be
            // taken from the same deterministic source.
            clock = { t0 },
        )

        collector.start()
        kotlinx.coroutines.delay(300)
        collector.stop()

        // The adapter's OWN typed error is preserved — a type failure stays a validation
        // failure rather than being flattened into a generic vehicle error.
        val errors = repository.getErrors("BROKEN_METRIC", t0, t0.plusSeconds(60))
        assertEquals(1, errors.size)
        assertEquals(ErrorType.VALIDATION_ERROR, errors.single().error.type)
        assertNull(repository.getLatest("BROKEN_METRIC"), "a failed subscribe records no value")

        // The healthy metric is unaffected: one unreadable signal must not blind the rest.
        assertEquals(12.0, (repository.getLatest(MetricIds.VEHICLE_SPEED)!!.value as Value.NumberValue).v)
    }

    @Test
    fun `start subscribes to every discovered metric and records the readings`() {
        val provider = AdapterVehicleDataProvider(adapter = MockVehicleAdapter(), clock = { t0 })
        val repository = InMemoryVehicleRepository(clock = { t0 })
        val collector = TelemetryCollector(provider, repository, CoroutineScope(Dispatchers.Unconfined))

        assertFalse(collector.isRunning)
        collector.start()
        assertTrue(collector.isRunning)

        // Unconfined scope: the StateFlow-backed mock subscriptions delivered their current
        // values eagerly, so every discovered metric is already recorded.
        val temperature = repository.getLatest("HVAC_TEMPERATURE_CONTROL")
        assertEquals(22.0, (temperature!!.value as Value.NumberValue).v)
        assertEquals(20.0, (repository.getLatest("AUDIO_VOLUME_CONTROL")!!.value as Value.NumberValue).v)

        collector.stop()
        assertFalse(collector.isRunning)
    }

    @Test
    fun `an Error reading is recorded on the error channel`() = runBlocking {
        val error = VehicleError(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            errorId = errorId,
            type = ErrorType.VEHICLE_ERROR,
            internalDetail = "subscription dropped",
            userTemplateKey = "error.vehicle.vehicle_error",
            correlationId = null,
            layer = ErrorLayer.L8,
            timestamp = t0,
        )
        val provider = FakeProvider(
            descriptors = listOf(descriptor("TEST_METRIC")),
            streams = mapOf("TEST_METRIC" to flowOf(MetricValue.Error(error, t0))),
        )
        val repository = InMemoryVehicleRepository(clock = { t0 })
        val collector = TelemetryCollector(provider, repository, CoroutineScope(Dispatchers.Unconfined))

        collector.start()
        collector.stop()

        assertEquals(listOf(MetricValue.Error(error, t0)), repository.getErrors("TEST_METRIC", t0, t0.plusSeconds(1)))
        assertNull(repository.getLatest("TEST_METRIC"))
    }

    @Test
    fun `an Unavailable reading records nothing - absence is not a data point`() = runBlocking {
        val provider = FakeProvider(
            descriptors = listOf(descriptor("TEST_METRIC")),
            streams = mapOf("TEST_METRIC" to flowOf(MetricValue.Unavailable("no signal", t0))),
        )
        val repository = InMemoryVehicleRepository(clock = { t0 })
        val collector = TelemetryCollector(provider, repository, CoroutineScope(Dispatchers.Unconfined))

        collector.start()
        collector.stop()

        assertNull(repository.getLatest("TEST_METRIC"))
        assertNull(repository.getLatestOrError("TEST_METRIC"))
        assertTrue(repository.getErrors("TEST_METRIC", t0, t0.plusSeconds(1)).isEmpty())
    }

    /**
     * The clock tick (AAOS emulator-5554, 2026-10-03): a change-driven property stream
     * delivers NOTHING while the car is parked, so the collector ticks the repository on a
     * timer and the wall-clock trip rules can be evaluated. This drives the whole loop —
     * collector, repository and its trip machine — through the one shape a real stationary
     * vehicle produces: a movement sample, a stop sample, then silence.
     *
     * It also pins the OTHER half of the rule: a tick is never a sample. The speed metric's
     * history must hold exactly the two values the vehicle actually reported.
     */
    @Test(timeout = 30_000)
    fun `a stationary hold ends the trip through clock ticks alone`() = runBlocking {
        val moved = Instant.now()
        val stopped = moved.plusMillis(200)
        val provider = FakeProvider(
            descriptors = listOf(descriptor(MetricIds.VEHICLE_SPEED)),
            streams = mapOf(
                MetricIds.VEHICLE_SPEED to flowOf(
                    MetricValue.Success(Value.NumberValue(5.0), moved),
                    // The car stops and the stream goes silent for good.
                    MetricValue.Success(Value.NumberValue(0.0), stopped),
                ),
            ),
        )
        val repository = InMemoryVehicleRepository(
            config = VehicleRepositoryConfig(
                endHoldDuration = Duration.ofSeconds(1),
                minTripDuration = Duration.ZERO,
            ),
            clock = { Instant.now() },
        )
        val collector = TelemetryCollector(
            provider = provider,
            repository = repository,
            scope = CoroutineScope(Dispatchers.Default),
            tickIntervalMs = 100,
            clock = { Instant.now() },
        )

        collector.start()
        // Wait for the ENDED trip itself (getTrips also lists the open one, endTime null). Waiting
        // for "no current trip" raced the collector: when that check ran before the first sample was
        // ingested there was no trip yet, the loop exited at once, and the test failed under load
        // (seen 2026-10-23 while two modules were testing).
        val completed = withTimeoutOrNull(10_000) {
            var done = repository.getTrips(Instant.EPOCH, Instant.now()).firstOrNull { it.endTime != null }
            while (done == null) {
                delay(50)
                done = repository.getTrips(Instant.EPOCH, Instant.now()).firstOrNull { it.endTime != null }
            }
            done
        }
        collector.stop()

        assertNotNull(completed, "the hold must resolve the trip from clock ticks alone")
        // The end time is the last MOVEMENT moment (the 5.0 sample), not the stop sample and
        // not the moment the hold elapsed — a parked car must not lengthen its own trip.
        assertEquals(moved, completed.endTime)

        // The tick manufactured nothing: history holds only the two reported readings.
        val history = repository.getHistory(MetricIds.VEHICLE_SPEED, Instant.EPOCH, Instant.now())
        assertEquals(
            listOf(0.0, 5.0),
            history.map { (it.value as Value.NumberValue).v },
            "a clock tick must never enter the metric's history",
        )
    }
}
