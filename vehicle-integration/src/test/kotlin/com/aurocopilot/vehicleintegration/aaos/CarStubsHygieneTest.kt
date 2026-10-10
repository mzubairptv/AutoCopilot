package com.aurocopilot.vehicleintegration.aaos

import android.car.Car
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleAdapterException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * carStubs hygiene (Sprint 3; feasibility §13-14; Phase 0.2 Part 26).
 *
 * The `carStubs` source set is BUILD-TIME-ONLY: package-faithful android.car stubs whose
 * bodies ALWAYS THROW. These tests pin the two properties that make that design safe:
 *
 *  1. Nothing can fake a connection: every stub body throws, so any code path that reaches
 *     a stub without an AAOS image fails loudly (never a silent fake success).
 *  2. The stub exception hierarchy is AOSP-faithful — covered in [AaosExceptionMappingTest]
 *     (the hierarchy is load-bearing for the adapter's typed catch arms).
 *
 * Visibility of the stubs is enforced STRUCTURALLY by Gradle (the source set exists only in
 * the :vehicle-integration project, so no other module can even compile against it), by
 * ModuleBoundaryTest's source-tree containment check in :testing, and by the jar-packaging
 * check (the carStubs output is on compileClasspath only, never packaged into the module
 * jar). See those layers for the compile-level story; this file pins the runtime
 * fail-closed behaviour itself.
 */
class CarStubsHygieneTest {

    @Test
    fun `every stub CarPropertyManager method throws - nothing can fake a connection by accident`() {
        val stub = CarPropertyManager()

        assertFailsWith<UnsupportedOperationException> { stub.getPropertyList() }
        assertFailsWith<UnsupportedOperationException> { stub.isPropertyAvailable(0, 0) }
        assertFailsWith<UnsupportedOperationException> { stub.getProperty(Float::class.java, 0, 0) }
        assertFailsWith<UnsupportedOperationException> { stub.setProperty(Float::class.java, 0, 0, 1.0f) }
        assertFailsWith<UnsupportedOperationException> {
            stub.registerCallback(
                object : android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback {
                    override fun onChangeEvent(value: android.car.hardware.CarPropertyValue<*>) = Unit
                    override fun onErrorEvent(propertyId: Int, areaId: Int) = Unit
                },
                0,
                1.0f,
            )
        }
        assertFailsWith<UnsupportedOperationException> {
            stub.unregisterCallback(
                object : android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback {
                    override fun onChangeEvent(value: android.car.hardware.CarPropertyValue<*>) = Unit
                    override fun onErrorEvent(propertyId: Int, areaId: Int) = Unit
                },
            )
        }
    }

    @Test
    fun `the UX restrictions stubs throw - nothing can fake a driving-state connection by accident`() {
        val stub = android.car.drivingstate.CarUxRestrictionsManager()
        assertFailsWith<UnsupportedOperationException> { stub.getCurrentCarUxRestrictions() }
        assertFailsWith<UnsupportedOperationException> { stub.registerListener { } }
        assertFailsWith<UnsupportedOperationException> { stub.unregisterListener { } }
    }

    @Test
    fun `the lifecycle createCar overload throws too - the new stub entry point cannot fake a connection`() {
        // ADR-063 added this overload to the stub; hygiene property 1 is "every stub body
        // throws", so the new entry point must be pinned like the original.
        assertFailsWith<UnsupportedOperationException> {
            Car.createCar(
                Context(),
                null,
                Car.CAR_WAIT_TIMEOUT_DO_NOT_WAIT,
                Car.CarServiceLifecycleListener { _, _ -> },
            )
        }
    }

    @Test
    fun `the Context applicationContext stub throws - plan I-20's new stub entry point cannot fake one`() {
        // Guardian review (Phase 1, A4): the ADR-063 D4 lesson — every new stub entry point is
        // pinned the day it lands. Car.isConnected / Car.disconnect are unreachable on the JVM
        // (no Car instance can exist here), so this is the one new body a test can reach.
        assertFailsWith<UnsupportedOperationException> { Context().applicationContext }
    }

    @Test
    fun `openUxRestrictionsManagerWithLifecycle reports LOST on the JVM - never a silent source`() {
        // ADR-063: off an AAOS image the connection cannot exist, and the fail-closed answer
        // is onLost (a source we never had) — NOT silence. A silent no-op here would leave
        // the stream's seed UNKNOWN by luck rather than by construction.
        var ready = 0
        var lost = 0
        AaosCarConnection(Context()).openUxRestrictionsManagerWithLifecycle(
            onReady = { ready++ },
            onLost = { lost++ },
        )
        assertEquals(0, ready)
        assertEquals(1, lost, "a connection we never got is a source we never had")
    }

    @Test
    fun `openUxRestrictionsManager degrades to null on the JVM - driving state rides UNKNOWN`() {
        // ADR-062 D2: unlike open() (a structured throw), the UX read is deliberately
        // non-throwing — a missing restrictions service degrades the driving state to
        // UNKNOWN without breaking property reads.
        assertNull(AaosCarConnection(Context()).openUxRestrictionsManager())
    }

    @Test
    fun `Car_createCar can never succeed off an AAOS image (JVM or non-automotive)`() {
        val error = assertFailsWith<UnsupportedOperationException> { Car.createCar(Context()) }
        // The message points at the real fix: an AAOS image, not a workaround.
        kotlin.test.assertTrue(error.message!!.contains("AAOS image"))
    }

    @Test
    fun `AaosCarConnection fails closed on the JVM with a structured L8 VEHICLE_ERROR - never a manager, never null`() {
        val error = assertFailsWith<VehicleAdapterException> {
            AaosCarConnection(Context()).open()
        }
        assertIs<com.aurocopilot.domain.VehicleError>(error.error)
        assertNull(error.error.correlationId)
        // The connection error is a wire-boundary object: schemaVersion + layer pinned (spec §0/§6).
        assertEquals(CURRENT_SCHEMA_VERSION, error.error.schemaVersion)
        assertEquals(ErrorLayer.L8, error.error.layer)
        assertEquals(ErrorType.VEHICLE_ERROR, error.error.type)
        kotlin.test.assertTrue(
            error.error.internalDetail.contains("Car.createCar"),
            "internalDetail names the failing handshake step",
        )
    }
}
