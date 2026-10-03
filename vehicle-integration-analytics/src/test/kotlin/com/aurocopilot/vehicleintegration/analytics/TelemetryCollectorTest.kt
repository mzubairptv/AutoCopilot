package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    ) : VehicleDataProvider {
        override val providerId: String = "fake-provider"
        override fun getAvailableMetrics(): List<MetricDescriptor> = descriptors
        override fun readMetric(metricId: String): MetricValue =
            MetricValue.Unavailable("not read in this test", Instant.EPOCH)
        override fun readMetrics(metricIds: Set<String>): Map<String, MetricValue> =
            metricIds.associateWith { readMetric(it) }
        override fun subscribeToMetric(metricId: String): Flow<MetricValue> =
            streams[metricId] ?: emptyFlow()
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
}
