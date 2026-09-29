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
 * @param context the Android entry point's context (an Activity works)
 * @param permissionState on-device runtime permission truth (fail-closed: unknown ->
 *   not grantable; see [com.aurocopilot.domain.computeGrantability])
 */
fun aaosVehicleAdapterFromContext(
    context: Context,
    permissionState: PermissionState,
): VehicleAdapter = AaosVehicleAdapter(
    // The adapter resolves the manager per operation (its contract: the CarService
    // connection surfaces as a per-operation error, never as a cached stale handle).
    managerProvider = { AaosCarConnection(context).open() },
    permissionState = permissionState,
    // ADR-062: driving-state awareness comes from the same per-operation connection — a
    // UX-restrictions read that cannot resolve (JVM, missing service, refused service)
    // answers UxMode.UNKNOWN, never PARKED.
    uxManagerProvider = { AaosCarConnection(context).openUxRestrictionsManager() },
    // ADR-063: the transition stream binds through the lifecycle connection —
    // read-then-register on ready, drop to UNKNOWN on ready=false / a declined connection.
    uxLifecycleSource = UxModeLifecycleSource { onReady, onLost ->
        AaosCarConnection(context).openUxRestrictionsManagerWithLifecycle(onReady, onLost)
    },
)
