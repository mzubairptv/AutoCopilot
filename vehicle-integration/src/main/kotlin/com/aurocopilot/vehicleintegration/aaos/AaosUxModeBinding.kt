package com.aurocopilot.vehicleintegration.aaos

import android.car.drivingstate.CarUxRestrictions
import android.car.drivingstate.CarUxRestrictionsManager
import com.aurocopilot.domain.UxMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The AAOS driving-state binding — maps the platform's distraction-optimization answer into
 * the three-valued [UxMode], now as BOTH a per-call read (ADR-062 D2) and a
 * transition-observing stream (ADR-063 D2).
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
 *  - a null `currentCarUxRestrictions` (the service has not answered yet);
 *  - a listener that cannot register, or a connection that reports lost (ADR-063: a dead
 *    source is restrictive — the stream never freezes a stale mode).
 * An explicit `isRequiresDistractionOptimization == false` is the ONLY path to PARKED.
 *
 * ADR-062 D3's owed listener binding lands here (ADR-063): [start] attaches through the
 * [UxModeLifecycleSource] **read-then-register** — the current answer is applied FIRST, then
 * the listener registers, so a car already driving when we connect must not show parked
 * until the next transition (the source app's own rule; its `uxm?.let {}` gap is the defect
 * class being avoided). Every `ready=true` re-does that sequence (a CarService restart
 * invalidates the previous registration); `ready=false` sets UNKNOWN.
 *
 * Observability note (stated, not implied): a transition is observed when a listener
 * callback or a per-call [current] arrives — the stream converges on the next observation,
 * and the lifecycle `ready=false` is what converts a silent CarService death into
 * UNKNOWN instead of a frozen value.
 *
 * @param managerProvider resolves the UX restrictions manager per call for [current] —
 *   `AaosCarConnection.openUxRestrictionsManager` on the device, a fake-backed double in
 *   JVM tests. May return null (no manager) and may throw; both are handled fail-closed
 *   here, never propagated.
 * @param lifecycleSource the stream's connection source — `null` means NO lifecycle source
 *   (the default for adapters built without one): [start] then returns a stream that simply
 *   tracks the per-call reads, and pre-rung implementations keep their constant-UNKNOWN
 *   default from the port. On-device the factory wires
 *   [AaosCarConnection.openUxRestrictionsManagerWithLifecycle].
 */
class AaosUxModeBinding(
    private val managerProvider: () -> CarUxRestrictionsManager?,
    private val lifecycleSource: UxModeLifecycleSource? = null,
) {

    /** The stream behind `VehicleAdapter.drivingStateUpdates`; seeded UNKNOWN (restrictive). */
    private val _updates = MutableStateFlow(UxMode.UNKNOWN)

    /**
     * The ONE read-only view handed to callers, built once rather than per access. Two
     * reasons, both structural: a fresh `asStateFlow()` per call would hand two accesses of
     * this object two different instances, and returning the raw [MutableStateFlow] would
     * hand out something a caller can cast back and mutate — external mutation is not a
     * seam, and here that claim is enforceable (a read-only view cannot be cast back).
     */
    private val updatesView = _updates.asStateFlow()

    /** Guards one-time [attach]; re-deliveries from the lifecycle still re-register. */
    private var attached = false

    /**
     * One read of the platform's current answer. Never throws. Also refreshes [updates]:
     * a fresh observation always beats a possibly-stale stream value.
     */
    fun current(): UxMode {
        val mode = readFailClosed()
        _updates.value = mode
        return mode
    }

    /**
     * ADR-063: start the transition source, idempotently — [UxModeLifecycleSource.attach]
     * runs at most once per binding (each later `ready=true` arrives through that same
     * attach's [onReady] and re-does read-then-register). Without a source, this is a no-op:
     * the stream simply tracks [current], which every per-call [drivingState] read feeds.
     * Returns the stream for the port's `drivingStateUpdates` accessor.
     */
    fun start(): StateFlow<UxMode> {
        val source = lifecycleSource ?: return updatesView
        synchronized(this) {
            if (attached) return updatesView
            attached = true
        }
        try {
            source.attach(
                onReady = ::onSourceReady,
                onLost = ::onSourceLost,
            )
        } catch (error: Exception) {
            // An attach that throws is a source that will never answer — restrictive.
            _updates.value = UxMode.UNKNOWN
        }
        return updatesView
    }

    /** A `ready=true` delivery: READ FIRST, then register — may repeat across restarts. */
    private fun onSourceReady(manager: CarUxRestrictionsManager) {
        _updates.value = try {
            toUxMode(manager.getCurrentCarUxRestrictions())
        } catch (error: Exception) {
            UxMode.UNKNOWN
        }
        try {
            manager.registerListener { restrictions ->
                _updates.value = try {
                    toUxMode(restrictions)
                } catch (error: Exception) {
                    UxMode.UNKNOWN
                }
            }
        } catch (error: Exception) {
            // A listener that cannot register is a transition source that cannot answer:
            // UNKNOWN, overriding the read above — absence must not park the car.
            _updates.value = UxMode.UNKNOWN
        }
    }

    /** A `ready=false` / lost connection: the transition source is gone — restrictive. */
    private fun onSourceLost() {
        _updates.value = UxMode.UNKNOWN
    }

    /** The ADR-062 D2 per-call read: every failure path collapses to UNKNOWN. */
    private fun readFailClosed(): UxMode {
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
