package com.aurocopilot.vehicleintegration.aaos

import android.car.drivingstate.CarUxRestrictions
import android.car.drivingstate.CarUxRestrictionsManager
import com.aurocopilot.domain.UxMode

/**
 * ADR-062 (driving-state rung): the AAOS driving-state binding — maps the platform's
 * distraction-optimization answer into the three-valued [UxMode].
 *
 * The source of truth is [CarUxRestrictionsManager] (via
 * `Car.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE)`), never gear or speed:
 * `CarDrivingStateService` already derives parking-vs-moving on the platform side, and
 * re-deriving it here would create a second, disagreeing source of truth. This binding
 * CONSUMES the platform's answer.
 *
 * Fail-closed by construction — every one of these yields [UxMode.UNKNOWN], never PARKED:
 *  - no manager (no connection, no service, discovery refused);
 *  - a manager that throws on the read;
 *  - a null `currentCarUxRestrictions` (the service has not answered yet).
 * An explicit `isRequiresDistractionOptimization == false` is the ONLY path to PARKED —
 * the fail-closed reading aaos-monitor's binary conversion misses: its
 * `MonitorRepositoryImpl` treats a null manager as "stay in PARKING" (the model's default),
 * which is the defect this port exists to avoid.
 *
 * Rung scope (ADR-062 D3): this is a per-call read through the same lazy manager-resolution
 * pattern every other adapter read uses. The persistent listener binding
 * (`registerListener` + connection lifecycle, read-then-register) is stated as owed — not
 * silently claimed: the per-call read has no startup-window gap (it always asks for the
 * current answer) but it cannot observe a transition between reads without a new read.
 *
 * @param managerProvider resolves the UX restrictions manager per call —
 *   `AaosCarConnection.openUxRestrictionsManager` on the device, a fake-backed double in
 *   JVM tests. May return null (no manager) and may throw; both are handled fail-closed
 *   here, never propagated.
 */
class AaosUxModeBinding(
    private val managerProvider: () -> CarUxRestrictionsManager?,
) {

    /** One read of the platform's current answer. Never throws. */
    fun current(): UxMode {
        val manager = try {
            managerProvider()
        } catch (error: Exception) {
            null
        }
        if (manager == null) return UxMode.UNKNOWN
        val restrictions = try {
            manager.getCurrentCarUxRestrictions()
        } catch (error: Exception) {
            null
        }
        return try {
            toUxMode(restrictions)
        } catch (error: Exception) {
            // A refusing getter is a failed read, not a parked car.
            UxMode.UNKNOWN
        }
    }
}

/**
 * The three-valued conversion (ADR-062): absence is UNKNOWN, never PARKED. `internal` so
 * JVM tests can pin the table directly; it has no consumer outside this module.
 */
internal fun toUxMode(restrictions: CarUxRestrictions?): UxMode = when {
    restrictions == null -> UxMode.UNKNOWN
    restrictions.isRequiresDistractionOptimization() -> UxMode.DRIVING
    else -> UxMode.PARKED
}
