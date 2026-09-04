package com.aurocopilot.vehicleintegration

import android.car.VehiclePropertyIds
import android.car.hardware.CarPropertyValue
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.vehicleintegration.aaos.AaosAreaIds
import com.aurocopilot.vehicleintegration.aaos.Sprint3VehicleTestEnvironment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * ADR-019 D1 fail-closed validation (both adapters): a subscription error must
 *
 *  1. emit on the dedicated [VehicleAdapter.subscriptionErrors] stream,
 *  2. NEVER fabricate a Value (the value stream carries nothing new), and
 *  3. leave the last-known-good value readable via [VehicleAdapter.getProperty].
 *
 * The mock exercises the scriptable injection harness; the AAOS adapter exercises the real
 * CarPropertyManager callback paths (onErrorEvent, non-AVAILABLE change status, malformed
 * payload) through the Fake VHAL double.
 */

/**
 * Subscribes to [flow] with an onStart handshake. A resumption of [awaitSubscription]
 * guarantees the collector coroutine has run to (and past) the subscription point of the
 * single-threaded runBlocking dispatcher, so later emissions are observed deterministically.
 */
private class FlowProbe<T>(flow: Flow<T>, scope: CoroutineScope) {
    private val subscribed = CompletableDeferred<Unit>()
    private val changed = CompletableDeferred<Unit>()
    private val collected = mutableListOf<T>()
    private val job = scope.launch {
        flow.onStart { subscribed.complete(Unit) }
            .collect { value ->
                synchronized(collected) { collected.add(value) }
                changed.complete(Unit)
            }
    }

    val received: List<T> get() = synchronized(collected) { collected.toList() }

    suspend fun awaitSubscription() = subscribed.await()

    /** Resumes once the first element has been collected (one-shot). */
    suspend fun awaitChange() = changed.await()

    /** Suspends until at least [expected] elements have been collected. */
    suspend fun awaitCount(expected: Int) {
        while (synchronized(collected) { collected.size } < expected) yield()
    }

    fun cancel() = job.cancel()
}

class SubscriptionErrorChannelTest {

    // ---- MockVehicleAdapter (scriptable injection, ADR-019 D1) ----

    @Test
    fun `mock - injected error emits on the stream, no value fabricated, last-known-good readable`() = runBlocking {
        val adapter = MockVehicleAdapter()
        val id = "HVAC_TEMPERATURE_CONTROL"
        val errors = FlowProbe(adapter.subscriptionErrors, this)
        val values = FlowProbe(adapter.subscribeToProperty(id), this)
        errors.awaitSubscription()
        values.awaitSubscription()

        adapter.injectSubscriptionError(id, detail = "scripted subscription delivery failure")
        errors.awaitChange()
        repeat(5) { yield() }

        val error = errors.received.single()
        assertEquals(ErrorType.VEHICLE_ERROR, error.type)
        assertTrue("scripted subscription delivery failure" in error.internalDetail)
        // (2) no Value fabricated: the value stream still carries only the seed value.
        assertEquals(listOf<Value>(Value.NumberValue(22.0)), values.received)
        // (3) last-known-good still readable via getProperty.
        assertEquals(Value.NumberValue(22.0), adapter.getProperty(id))
        errors.cancel()
        values.cancel()
    }

    @Test
    fun `mock - error injection is typed and never touches the value flow or stored value`() = runBlocking {
        val adapter = MockVehicleAdapter()
        val id = "AUDIO_VOLUME_CONTROL"
        val errors = FlowProbe(adapter.subscriptionErrors, this)
        errors.awaitSubscription()

        adapter.injectSubscriptionError(id, detail = "stale callback payload", type = ErrorType.TIMEOUT)
        errors.awaitChange()
        repeat(5) { yield() }

        val error = errors.received.single()
        assertEquals(ErrorType.TIMEOUT, error.type)
        // The value path is untouched: reads still return the last-known-good value.
        assertEquals(Value.NumberValue(20.0), adapter.getProperty(id))
        assertEquals(Value.NumberValue(20.0), adapter.getVehicleState().getValue(id).current)
        errors.cancel()
    }

    @Test
    fun `mock - injection for an unknown property fails closed`() {
        val adapter = MockVehicleAdapter()
        assertFailsWith<VehicleAdapterException> {
            adapter.injectSubscriptionError("NOT_A_PROPERTY", detail = "must be refused")
        }
    }

    /**
     * Adversarial: multiple errors in sequence, all delivered, in order, none fabricated
     * onto the value stream (ADR-019 D1: the value stream carries nothing new).
     */
    @Test
    fun `mock - multiple injected errors arrive in order and the value stream stays untouched`() = runBlocking {
        val adapter = MockVehicleAdapter()
        val id = "HVAC_FAN_CONTROL"
        val errors = FlowProbe(adapter.subscriptionErrors, this)
        val values = FlowProbe(adapter.subscribeToProperty(id), this)
        errors.awaitSubscription()
        values.awaitSubscription()

        adapter.injectSubscriptionError(id, detail = "first failure")
        adapter.injectSubscriptionError(id, detail = "second failure", type = ErrorType.TIMEOUT)
        adapter.injectSubscriptionError(id, detail = "third failure")
        errors.awaitCount(3)
        repeat(5) { yield() }

        assertEquals(3, errors.received.size)
        assertTrue("first failure" in errors.received[0].internalDetail)
        assertTrue("second failure" in errors.received[1].internalDetail)
        assertTrue("third failure" in errors.received[2].internalDetail)
        assertEquals(ErrorType.TIMEOUT, errors.received[1].type)
        // Still exactly the seed value on the value stream — no error leaked as a Value.
        assertEquals(listOf<Value>(Value.NumberValue(0.0)), values.received)
        assertEquals(Value.NumberValue(0.0), adapter.getProperty(id))
        errors.cancel()
        values.cancel()
    }

    /**
     * Adversarial: after errors, a NEW subscription to the value flow starts from the
     * retained last-known-good value and continues to receive real values — an error
     * neither corrupts nor terminates the value path.
     */
    @Test
    fun `mock - after errors a fresh value subscription resumes from last-known-good and keeps flowing`() = runBlocking {
        val adapter = MockVehicleAdapter()
        val id = "HVAC_TEMPERATURE_CONTROL"
        val errors = FlowProbe(adapter.subscriptionErrors, this)
        errors.awaitSubscription()
        adapter.injectSubscriptionError(id, detail = "delivery failed")
        adapter.injectSubscriptionError(id, detail = "delivery failed again", type = ErrorType.TIMEOUT)
        errors.awaitCount(2)

        // Re-subscribe AFTER the errors: the StateFlow-backed value stream replays the
        // last-known-good value first, then continues with real changes.
        val freshValues = FlowProbe(adapter.subscribeToProperty(id), this)
        freshValues.awaitCount(1)
        assertEquals(listOf<Value>(Value.NumberValue(22.0)), freshValues.received)

        adapter.setProperty(id, Value.NumberValue(24.0))
        freshValues.awaitCount(2)
        assertEquals(
            listOf<Value>(Value.NumberValue(22.0), Value.NumberValue(24.0)),
            freshValues.received,
        )
        // The two earlier errors were exactly the two injected — no replay, no duplicates.
        assertEquals(2, errors.received.size)
        errors.cancel()
        freshValues.cancel()
    }

    /**
     * Adversarial: a subscribed-but-not-consuming collector fills the error-stream buffer;
     * when it is exhausted the mock's injection must THROW rather than silently drop the
     * error (Part 21 no-silent-failure invariant, pinned by MockVehicleAdapter's contract).
     */
    @Test
    fun `mock - buffer-exhausted error emission throws instead of dropping silently`() = runBlocking {
        val adapter = MockVehicleAdapter()
        val id = "HVAC_TEMPERATURE_CONTROL"
        val stalled = CompletableDeferred<Unit>()
        val job = launch {
            adapter.subscriptionErrors.onStart { /* subscribed */ }.collect {
                stalled.await() // subscribe, then stop consuming: the buffer fills
            }
        }
        // Ensure the collector has actually subscribed before filling the buffer.
        repeat(10) { yield() }

        val thrown = assertFailsWith<IllegalStateException> {
            repeat(200) { index ->
                adapter.injectSubscriptionError(id, detail = "error $index")
            }
        }
        assertTrue("buffer exhausted" in (thrown.message ?: ""))
        job.cancel()
    }

    // ---- AaosVehicleAdapter (real CarPropertyManager callback paths) ----

    @Test
    fun `aaos - onErrorEvent surfaces on the stream, no value fabricated, last-known-good readable, value path intact`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        val id = "HVAC_TEMPERATURE_CONTROL"
        val errors = FlowProbe(env.adapter.subscriptionErrors, this)
        val values = FlowProbe(env.adapter.subscribeToProperty(id), this)
        errors.awaitSubscription()
        values.awaitSubscription()

        env.manager.deliverOnErrorEvent(
            VehiclePropertyIds.HVAC_TEMPERATURE_SET,
            AaosAreaIds.SEAT_ROW_1_LEFT,
        )
        errors.awaitChange()
        repeat(5) { yield() }

        val error = errors.received.single()
        assertEquals(ErrorType.VEHICLE_ERROR, error.type)
        assertTrue("onErrorEvent" in error.internalDetail)
        assertTrue("HVAC_TEMPERATURE_CONTROL" in error.internalDetail)
        // (2) no Value fabricated.
        assertEquals(listOf<Value>(Value.NumberValue(22.0)), values.received)
        // (3) last-known-good still readable.
        assertEquals(Value.NumberValue(22.0), env.adapter.getProperty(id))

        // Sanity: the value path still works after a subscription error.
        env.hardware.injectPropertyValue(
            VehiclePropertyIds.HVAC_TEMPERATURE_SET,
            AaosAreaIds.SEAT_ROW_1_LEFT,
            24.0f,
        )
        values.awaitCount(2)
        assertEquals(listOf<Value>(Value.NumberValue(22.0), Value.NumberValue(24.0)), values.received)
        errors.cancel()
        values.cancel()
    }

    @Test
    fun `aaos - non-AVAILABLE change status surfaces on the stream and never fabricates a value`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        val id = "HVAC_TEMPERATURE_CONTROL"
        val errors = FlowProbe(env.adapter.subscriptionErrors, this)
        val values = FlowProbe(env.adapter.subscribeToProperty(id), this)
        errors.awaitSubscription()
        values.awaitSubscription()

        env.manager.deliverRawChangeEvent(
            CarPropertyValue(
                propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                status = CarPropertyValue.STATUS_UNAVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = 22.0f,
            ),
        )
        errors.awaitChange()
        repeat(5) { yield() }

        val error = errors.received.single()
        assertEquals(ErrorType.VEHICLE_ERROR, error.type)
        assertTrue("not AVAILABLE" in error.internalDetail)
        assertEquals(listOf<Value>(Value.NumberValue(22.0)), values.received)
        assertEquals(Value.NumberValue(22.0), env.adapter.getProperty(id))
        errors.cancel()
        values.cancel()
    }

    @Test
    fun `aaos - malformed change payload surfaces on the stream and last-known-good is retained`() = runBlocking {
        val env = Sprint3VehicleTestEnvironment()
        val id = "HVAC_TEMPERATURE_CONTROL"
        val errors = FlowProbe(env.adapter.subscriptionErrors, this)
        val values = FlowProbe(env.adapter.subscribeToProperty(id), this)
        errors.awaitSubscription()
        values.awaitSubscription()

        // A String payload arriving on a FLOAT capability with STATUS_AVAILABLE: the
        // declared-type conformance check must reject it onto the error stream.
        env.manager.deliverRawChangeEvent(
            CarPropertyValue(
                propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                status = CarPropertyValue.STATUS_AVAILABLE,
                timestampNanos = env.clock.nanos(),
                backingValue = "not-a-float",
            ),
        )
        errors.awaitChange()
        repeat(5) { yield() }

        val error = errors.received.single()
        assertEquals(ErrorType.VEHICLE_ERROR, error.type)
        assertTrue("does not conform" in error.internalDetail)
        assertEquals(listOf<Value>(Value.NumberValue(22.0)), values.received)
        assertEquals(Value.NumberValue(22.0), env.adapter.getProperty(id))
        errors.cancel()
        values.cancel()
    }
}
