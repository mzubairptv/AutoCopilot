package com.aurocopilot.vehicleintegration.aaos

import android.content.Context
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.VehicleAdapter

/**
 * Sprint 16 (ADR-029 D4): convenience factory for Android ENTRY modules (`:aaos-shell`).
 *
 * Why this exists: [AaosCarConnection.open]'s `CarPropertyManager` return type is only
 * resolvable inside `:vehicle-integration` (it is compiled against this module's
 * build-time-only android.car stubs, and no Android entry module has android.car on its
 * JVM classpath). This factory consumes that type INSIDE the module, so a shell entry
 * point can bind the real CarService rung without naming a single android.car type.
 *
 * The return type is deliberately the `:domain` port [VehicleAdapter], NOT the concrete
 * [AaosVehicleAdapter]. Returning the concrete class would leak an android.car type into
 * this function's ABI — `AaosVehicleAdapter`'s primary constructor takes a
 * `() -> CarPropertyManager` — which would force every caller (i.e. `:aaos-shell`) to put
 * `android.car` on its own compile classpath. That is precisely the boundary Phase 0.2
 * Part 27 freezes (":vehicle-integration … the ONLY module allowed to depend on
 * android.car", ADR-010, freeze principle 8). Widening to the port keeps the entry module
 * genuinely android.car-free: no `import android.car`, no compileOnly jar, no stub
 * classpath outside this module. Callers that need the concrete type must be inside
 * `:vehicle-integration` — which is the point.
 *
 * @param context any context; only its application context is retained (plan I-20)
 * @param permissionState on-device runtime permission truth (fail-closed: unknown ->
 *   not grantable; see [com.aurocopilot.domain.computeGrantability])
 */
fun aaosVehicleAdapterFromContext(
    context: Context,
    permissionState: PermissionState,
): VehicleAdapter {
    // Plan I-20: ONE connection for the adapter's whole life, over the APPLICATION context —
    // the previous shape built a new `AaosCarConnection` (and so a new `Car.createCar`) on every
    // read, write, subscription and telemetry sample, disconnected none of them, and held the
    // Activity. The connection still never hands out a stale handle (it re-checks
    // `isConnected` per operation and reconnects), and the adapter's `close()` releases it.
    val connection = AaosCarConnection(context.applicationContext ?: context)
    return AaosVehicleAdapter(
        managerProvider = { connection.open() },
        permissionState = permissionState,
        // ADR-062: driving-state awareness reads through the same connection — a
        // UX-restrictions read that cannot resolve (JVM, missing service, refused service)
        // answers UxMode.UNKNOWN, never PARKED.
        uxManagerProvider = { connection.openUxRestrictionsManager() },
        // ADR-063: the transition stream binds through the lifecycle connection —
        // read-then-register on ready, drop to UNKNOWN on ready=false / a declined connection.
        uxLifecycleSource = UxModeLifecycleSource { onReady, onLost ->
            connection.openUxRestrictionsManagerWithLifecycle(onReady, onLost)
        },
        onClose = { connection.close() },
    )
}
