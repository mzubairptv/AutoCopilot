package com.aurocopilot.vehicleintegration.aaos

import android.car.drivingstate.CarUxRestrictionsManager

/**
 * ADR-063 (ACR accepted 2026-09-27): the connection-lifecycle seam behind the
 * `VehicleAdapter.drivingStateUpdates` stream — the shape ADR-062 D3 named owed,
 * factored so the binding's read-then-register / drop-to-UNKNOWN logic is testable
 * on the JVM with a fake, while the `android.car` specifics stay in
 * [AaosCarConnection.openUxRestrictionsManagerWithLifecycle].
 *
 * Contract:
 *  - [onReady] may fire more than once (a CarService restart re-delivers); each delivery
 *    must re-do read-then-register — the previous registration died with the service;
 *  - [onLost] means "the transition source is gone" and MUST be obeyed as
 *    `UxMode.UNKNOWN` by the consumer — a dead source is restrictive, never a stale mode;
 *  - implementations never block the caller (DO_NOT_WAIT discipline).
 */
fun interface UxModeLifecycleSource {
    fun attach(
        onReady: (CarUxRestrictionsManager) -> Unit,
        onLost: () -> Unit,
    )
}
