package com.aurocopilot.vehicleintegration.aaos

import android.car.drivingstate.CarUxRestrictions
import android.car.drivingstate.CarUxRestrictionsManager
import com.aurocopilot.domain.UxMode
import com.aurocopilot.vehicleintegration.MockPermissionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Domain Tests layer (Phase 0.2 Part 26), ADR-062: the driving-state conversion is
 * three-valued and fail-closed.
 *
 * The guard test here is the one that would have caught the source app's defect:
 * aaos-monitor's `uxm?.let {}` treats a null manager as "stay in the model's default" —
 * their `MonitorData.mode` defaults to `PARKING`, so an absent source silently reads as a
 * parked car. Every failure path in this binding must answer [UxMode.UNKNOWN], which is the
 * RESTRICTIVE member (a consumer gating behaviour treats it like DRIVING); PARKED is
 * reachable only through an explicit `isRequiresDistractionOptimization == false`.
 */
class AaosUxModeBindingTest {

    private class FakeUxRestrictionsManager(
        private val answer: () -> CarUxRestrictions?,
    ) : CarUxRestrictionsManager() {
        override fun getCurrentCarUxRestrictions(): CarUxRestrictions? = answer()
    }

    private fun binding(manager: () -> CarUxRestrictionsManager?) = AaosUxModeBinding(manager)

    @Test
    fun `requiresDistractionOptimization true maps to DRIVING`() {
        assertEquals(
            UxMode.DRIVING,
            binding { FakeUxRestrictionsManager { CarUxRestrictions(true) } }.current(),
        )
    }

    @Test
    fun `an explicit false is the ONLY path to PARKED`() {
        assertEquals(
            UxMode.PARKED,
            binding { FakeUxRestrictionsManager { CarUxRestrictions(false) } }.current(),
        )
    }

    @Test
    fun `no manager at all yields UNKNOWN - absence is not a parked car`() {
        assertEquals(UxMode.UNKNOWN, binding { null }.current())
    }

    @Test
    fun `a manager provider that throws yields UNKNOWN`() {
        assertEquals(
            UxMode.UNKNOWN,
            binding { throw IllegalStateException("no CarService connection") }.current(),
        )
    }

    @Test
    fun `a null current restriction (service has not answered) yields UNKNOWN`() {
        assertEquals(UxMode.UNKNOWN, binding { FakeUxRestrictionsManager { null } }.current())
    }

    @Test
    fun `a read that throws yields UNKNOWN`() {
        val throwing = FakeUxRestrictionsManager { throw IllegalStateException("service died") }
        assertEquals(UxMode.UNKNOWN, binding { throwing }.current())
    }

    @Test
    fun `the UNKNOWN guard - every failure path is restrictive, never PARKED`() {
        val failureModes: List<() -> CarUxRestrictionsManager?> = listOf(
            { null },
            { throw IllegalStateException("no CarService connection") },
            { FakeUxRestrictionsManager { null } },
            { FakeUxRestrictionsManager { throw IllegalStateException("service died") } },
        )
        for (mode in failureModes.map { binding(it).current() }) {
            assertEquals(UxMode.UNKNOWN, mode)
            assertNotEquals(UxMode.PARKED, mode, "a failed read must never read as a parked car")
        }
    }

    @Test
    fun `the adapter defaults to UNKNOWN without a UX manager and reads a supplied one per call`() {
        // The default-body posture at the ADAPTER level (ADR-062 D2): an adapter built
        // without a restrictions source answers UNKNOWN — never PARKED — and the supplied
        // provider is consulted through the same per-operation pattern as property reads.
        val defaulted = AaosVehicleAdapter(
            managerProvider = { throw UnsupportedOperationException("no property reads here") },
            permissionState = MockPermissionState(),
        )
        assertEquals(UxMode.UNKNOWN, defaulted.drivingState())

        val supplied = AaosVehicleAdapter(
            managerProvider = { throw UnsupportedOperationException("no property reads here") },
            permissionState = MockPermissionState(),
            uxManagerProvider = { FakeUxRestrictionsManager { CarUxRestrictions(true) } },
        )
        assertEquals(UxMode.DRIVING, supplied.drivingState())
    }
}
