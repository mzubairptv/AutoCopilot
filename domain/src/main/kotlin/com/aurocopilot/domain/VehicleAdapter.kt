package com.aurocopilot.domain

import kotlinx.coroutines.flow.Flow

/**
 * The single point of contact with a vehicle backend (mock / AAOS / OEM) — contract spec §12,
 * pinned verbatim from Phase 0 §6, no changes. This interface is the frozen L7/L8 boundary:
 * implementations live in :vehicle-integration (Phase 0.2 Part 27), which is the ONLY module
 * allowed to import android.car (freeze principle 8: AAOS details stay below the adapter
 * boundary).
 *
 * Execution here is ACK/NACK-level only: a successful `setProperty`/`executeCommand` is
 * REPORTED, not VERIFIED — per Phase 0 Refinement §9 the verify step observes the vehicle
 * afterwards and only [licensesSuccessClaim] may gate success wording.
 */
interface VehicleAdapter {
    /**
     * Deterministic capability discovery (freeze principle 2): union of "exists on this
     * vehicle" and "grantable to us" (Phase 0 §6). Populates the [CapabilityRegistry].
     */
    fun getCapabilities(): List<VehicleCapability>

    /** Current value of property [id]. Read-path failures surface as [VehicleAdapterException]. */
    fun getProperty(id: String): Value

    /**
     * ACK/NACK-level write of [value] to property [id]; returns immediately with a
     * [VehicleCommandResult], NOT "done" (Phase 0 Refinement §9). Write-path failures are
     * REPORTED_FAILURE results carrying a `VehicleError` reference, never thrown success.
     */
    fun setProperty(id: String, value: Value): VehicleCommandResult

    /** Reactive stream of values for property [id] (spec §0 pins Flow<T> as the stream model). */
    fun subscribeToProperty(id: String): Flow<Value>

    /** ACK/NACK-level execution of a fully-formed [VehicleCommand] (authorizationRef required upstream). */
    fun executeCommand(cmd: VehicleCommand): VehicleCommandResult

    /** Freshness-tagged per-property snapshot (spec §5): keyed by propertyId. */
    fun getVehicleState(): VehicleStateSnapshot
}

/**
 * Typed read-path failure channel (Phase 0.2 Part 21): `VehicleError` is kept as its own
 * type rather than overloading `VehicleCommandResult`, so read-path failures (e.g. property
 * unavailable) have the same shape as write-path failures. Carries a structured
 * [VehicleError] — never a bare exception string; [VehicleError.internalDetail] is logged
 * only and never shown to the user.
 */
class VehicleAdapterException(val error: VehicleError) :
    Exception("${error.type} @${error.layer}: ${error.internalDetail}")
