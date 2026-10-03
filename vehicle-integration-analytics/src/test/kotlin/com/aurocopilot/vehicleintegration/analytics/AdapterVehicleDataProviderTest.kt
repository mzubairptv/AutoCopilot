package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Provider-rung tests (post-Sprint-27 extension): [AdapterVehicleDataProvider] over the
 * platform's canonical [MockVehicleAdapter] fixture — the same adapter the Production rung
 * binds, so discovery here is real discovery, not a stub's opinion.
 *
 * What is pinned: discovery is the INTERSECTION of the binding table and the adapter's
 * capabilities (the adapter stays the single source of capability truth); every failure
 * path maps into the pinned §6 taxonomy (unknown/absent/unreadable → CAPABILITY_ERROR,
 * contradicting value type → VALIDATION_ERROR, subscription failure → a value on the flow);
 * nothing is coerced and no default value is ever substituted.
 */
class AdapterVehicleDataProviderTest {

    private val now: Instant = Instant.parse("2026-01-01T00:00:00Z")

    private fun providerFor(adapter: VehicleAdapter): AdapterVehicleDataProvider =
        AdapterVehicleDataProvider(adapter = adapter, clock = { now })

    private fun speedCapability(
        readable: Boolean = true,
        supported: Boolean = true,
    ): VehicleCapability = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = MetricIds.VEHICLE_SPEED,
        category = "POWERTRAIN",
        readable = readable,
        writable = false,
        supported = supported,
        protectionLevel = ProtectionLevel.DANGEROUS,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = CapabilityDataType.FLOAT,
        unit = "m/s",
        source = CapabilitySource.SYSTEM,
    )

    private fun speedAdapter(value: Value = Value.NumberValue(12.0)): MockVehicleAdapter =
        MockVehicleAdapter(
            capabilities = listOf(speedCapability()),
            initialValues = mapOf(MetricIds.VEHICLE_SPEED to value),
        )

    /** Delegates everything to [inner] except one id's subscription, which fails hard. */
    private class FailingSubscriptionAdapter(
        private val inner: MockVehicleAdapter,
        private val failingId: String,
    ) : VehicleAdapter by inner {
        override fun subscribeToProperty(id: String): Flow<Value> =
            if (id == failingId) {
                flow { throw IllegalStateException("simulated subscription drop") }
            } else {
                inner.subscribeToProperty(id)
            }
    }

    // ------------------------------------------------------------------ discovery

    @Test
    fun `discovery is the intersection of the binding table and the vehicle capabilities`() {
        val descriptors = providerFor(MockVehicleAdapter()).getAvailableMetrics()
        assertEquals(
            setOf(
                "HVAC_TEMPERATURE_CONTROL",
                "HVAC_POWER_CONTROL",
                "HVAC_FAN_CONTROL",
                "AUDIO_VOLUME_CONTROL",
            ),
            descriptors.map { it.id }.toSet(),
        )
        assertTrue(descriptors.all { it.source == MetricSource.VEHICLE })
        assertTrue(descriptors.all { it.propertyId != null && it.schemaVersion == CURRENT_SCHEMA_VERSION })
    }

    @Test
    fun `a speed capability makes the speed metric appear with its source unit and OBD framing`() {
        val speed = providerFor(speedAdapter()).getAvailableMetrics().single()
        assertEquals(MetricIds.VEHICLE_SPEED, speed.id)
        assertEquals("m/s", speed.unit) // the unit the source delivers; display converts
        assertEquals("010D", speed.conceptualObd2Pid) // documentation-only OBD mapping
        assertEquals(200L, speed.minSampleIntervalMs)
        assertTrue(speed.supportsSubscription)
    }

    @Test
    fun `an unsupported or unreadable capability yields no descriptor at all`() {
        val unsupported = providerFor(
            MockVehicleAdapter(
                capabilities = listOf(speedCapability(supported = false)),
                initialValues = mapOf(MetricIds.VEHICLE_SPEED to Value.NumberValue(1.0)),
            ),
        )
        assertTrue(unsupported.getAvailableMetrics().isEmpty())

        val unreadable = providerFor(
            MockVehicleAdapter(
                capabilities = listOf(speedCapability(readable = false)),
                initialValues = mapOf(MetricIds.VEHICLE_SPEED to Value.NumberValue(1.0)),
            ),
        )
        assertTrue(unreadable.getAvailableMetrics().isEmpty())
    }

    // ------------------------------------------------------------------ reads

    @Test
    fun `a successful read returns the value with the injected timestamp`() {
        val reading = providerFor(speedAdapter()).readMetric(MetricIds.VEHICLE_SPEED)
        assertEquals(MetricValue.Success(Value.NumberValue(12.0), now), reading)
    }

    @Test
    fun `an unknown metric is a CAPABILITY_ERROR, not a default`() {
        val reading = providerFor(speedAdapter()).readMetric("SUSPENSION_MODE")
        assertTrue(reading is MetricValue.Error)
        assertEquals(ErrorType.CAPABILITY_ERROR, reading.error.type)
        assertEquals(ErrorLayer.L8, reading.error.layer)
        assertTrue(reading.error.internalDetail.contains("not in the analytics metric table"))
    }

    @Test
    fun `a bound-but-absent capability is a CAPABILITY_ERROR`() {
        // The binding table knows VEHICLE_SPEED; this vehicle does not expose it.
        val reading = providerFor(MockVehicleAdapter()).readMetric(MetricIds.VEHICLE_SPEED)
        assertTrue(reading is MetricValue.Error)
        assertEquals(ErrorType.CAPABILITY_ERROR, reading.error.type)
        assertTrue(reading.error.internalDetail.contains("not exposed by this vehicle"))
    }

    @Test
    fun `a value whose type contradicts the descriptor is a VALIDATION_ERROR - never coerced`() {
        // Capability declares float; the adapter hands back a boolean. The provider must
        // refuse the value rather than reinterpret it.
        val adapter = speedAdapter(value = Value.BooleanValue(true))
        val reading = providerFor(adapter).readMetric(MetricIds.VEHICLE_SPEED)
        assertTrue(reading is MetricValue.Error)
        assertEquals(ErrorType.VALIDATION_ERROR, reading.error.type)
        assertTrue(reading.error.internalDetail.contains("expected FLOAT"))
    }

    @Test
    fun `unreadable capability reads as CAPABILITY_ERROR`() {
        val adapter = MockVehicleAdapter(
            capabilities = listOf(speedCapability(readable = false)),
            initialValues = mapOf(MetricIds.VEHICLE_SPEED to Value.NumberValue(1.0)),
        )
        val reading = providerFor(adapter).readMetric(MetricIds.VEHICLE_SPEED)
        assertTrue(reading is MetricValue.Error)
        assertEquals(ErrorType.CAPABILITY_ERROR, reading.error.type)
        assertTrue(reading.error.internalDetail.contains("not readable"))
    }

    @Test
    fun `batch reads keep per-metric outcomes per metric`() {
        val readings = providerFor(speedAdapter()).readMetrics(
            setOf(MetricIds.VEHICLE_SPEED, "SUSPENSION_MODE"),
        )
        assertTrue(readings.getValue(MetricIds.VEHICLE_SPEED) is MetricValue.Success)
        assertTrue(readings.getValue("SUSPENSION_MODE") is MetricValue.Error)
    }

    // ------------------------------------------------------------------ subscriptions

    @Test
    fun `subscription emits the current value as a Success reading`() = runBlocking {
        val reading = providerFor(speedAdapter()).subscribeToMetric(MetricIds.VEHICLE_SPEED).first()
        assertEquals(MetricValue.Success(Value.NumberValue(12.0), now), reading)
    }

    @Test
    fun `subscribing to an unknown metric emits an Error value on the flow`() = runBlocking {
        val reading = providerFor(speedAdapter()).subscribeToMetric("SUSPENSION_MODE").first()
        assertTrue(reading is MetricValue.Error)
        assertEquals(ErrorType.CAPABILITY_ERROR, reading.error.type)
    }

    @Test
    fun `a failing subscription is a value on the flow, never a thrown success`() = runBlocking {
        // ADR-019 D1 posture restated at this layer: the failure is emitted as a typed
        // Error reading; the flow then completes — the caller can never mistake a silent
        // drop for a live subscription.
        val adapter = FailingSubscriptionAdapter(speedAdapter(), failingId = MetricIds.VEHICLE_SPEED)
        val reading = providerFor(adapter).subscribeToMetric(MetricIds.VEHICLE_SPEED).first()
        assertTrue(reading is MetricValue.Error)
        assertEquals(ErrorType.VEHICLE_ERROR, reading.error.type)
        assertTrue(reading.error.internalDetail.contains("simulated subscription drop"))
    }
}
