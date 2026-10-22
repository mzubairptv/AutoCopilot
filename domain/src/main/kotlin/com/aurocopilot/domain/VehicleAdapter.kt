package com.aurocopilot.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    /**
     * Dedicated error stream for subscription lifecycle and delivery failures (ADR-019 D1,
     * additive `:domain` port change authorized by that record; accepted 2026-09-04).
     *
     * Contract (ADR-019 D1):
     *  - every adapter implementation — [com.aurocopilot.domain.VehicleAdapter]
     *    implementations such as the mock, the AAOS adapter, and any future adapter — must
     *    surface subscription-lifecycle and delivery errors (e.g. onErrorEvent, a
     *    non-AVAILABLE CarPropertyValue status on a change callback, a malformed callback
     *    payload) on THIS stream;
     *  - a subscription error NEVER fabricates or emits a [Value]: the last-known-good value
     *    is retained and remains queryable via [getProperty];
     *  - consumers that care about truth must subscribe to BOTH streams — the value stream
     *    alone is not a truthfulness guarantee;
     *  - no multi-consumer replay guarantee beyond SharedFlow defaults (no buffer/replay
     *    pinning — that is a runtime concern, not a contract).
     */
    val subscriptionErrors: SharedFlow<VehicleError>

    /** ACK/NACK-level execution of a fully-formed [VehicleCommand] (authorizationRef required upstream). */
    fun executeCommand(cmd: VehicleCommand): VehicleCommandResult

    /** Freshness-tagged per-property snapshot (spec §5): keyed by propertyId. */
    fun getVehicleState(): VehicleStateSnapshot

    /**
     * Driving-state awareness (ADR-062; ACR accepted 2026-09-27): the platform's current
     * distraction-optimization answer, three-valued and fail-closed.
     *
     * ADDITIVE: the default body is [UxMode.UNKNOWN], so implementers and test doubles that
     * predate the rung keep compiling — and keep the fail-closed reading (absence is not a
     * parked car). Adapters with a real source override it: the AAOS rung reads
     * `CarUxRestrictionsManager`, the mock is scriptable.
     *
     * Contract:
     *  - NEVER throws: a missing source, a refusing read, or a not-yet-answered service
     *    yields [UxMode.UNKNOWN], never [UxMode.PARKED];
     *  - NEVER inferred from gear or speed: the platform's own driving-state service owns
     *    that derivation, and a second source of truth would silently disagree with it.
     *    ONE exception (ACR-H1, ADR-099, accepted by the user 2026-10-22): an adapter for a
     *    vehicle that HAS no platform driving-state service (the head unit's OBD-II adapter)
     *    may derive it from a fresh speed reading — 0 held for 5 s is PARKED, anything it
     *    cannot see is UNKNOWN. An adapter with a platform service still reads only that;
     *  - a consumer gating behaviour treats [UxMode.UNKNOWN] like [UxMode.DRIVING]
     *    (the restrictive member).
     */
    fun drivingState(): UxMode = UxMode.UNKNOWN

    /**
     * ADR-063 (ACR accepted 2026-09-27): the driving state as a STREAM — transitions, not
     * just the next read. Additive, with a default body so every implementer that predates
     * the rung keeps compiling (and answers the fail-closed constant UNKNOWN).
     *
     * Contract:
     *  - a real source observes transitions and keeps this stream current; every OBSERVED
     *    failure — a refused registration, a lost connection, a source that never answered —
     *    sets [UxMode.UNKNOWN], never a frozen stale mode: a dead source is restrictive,
     *    not parked and not silent;
     *  - [drivingState] remains the per-assemble read (spec §9 packs that); consumers that
     *    need TRANSITIONS — a shell surface locking itself while moving — observe this;
     *  - no replay guarantee beyond [StateFlow]'s current value (the same stance spec §0
     *    takes on streams; a buffer/replay pin would be a runtime concern, not a contract);
     *  - a consumer gating behaviour treats [UxMode.UNKNOWN] like [UxMode.DRIVING].
     */
    val drivingStateUpdates: StateFlow<UxMode>
        get() = UNKNOWN_DRIVING_STATE
}

/**
 * The default [VehicleAdapter.drivingStateUpdates] answer: ONE shared constant-UNKNOWN
 * flow (a fresh flow per access would make two reads of the same object's property
 * disagree). Fail-closed by construction — an implementer that binds no source can never
 * stream a parked car it did not observe.
 *
 * Handed out as a READ-ONLY view, not the raw backing field, because this instance is
 * process-wide: a caller able to cast it back to `MutableStateFlow` could make every
 * sourceless adapter in the process stream a mode no observation produced. A read-only
 * view cannot be cast back, so "a sourceless adapter streams UNKNOWN, always" is a
 * structural property rather than a convention.
 */
private val UNKNOWN_DRIVING_STATE: StateFlow<UxMode> =
    MutableStateFlow(UxMode.UNKNOWN).asStateFlow()

/**
 * Typed read-path failure channel (Phase 0.2 Part 21): `VehicleError` is kept as its own
 * type rather than overloading `VehicleCommandResult`, so read-path failures (e.g. property
 * unavailable) have the same shape as write-path failures. Carries a structured
 * [VehicleError] — never a bare exception string; [VehicleError.internalDetail] is logged
 * only and never shown to the user.
 */
class VehicleAdapterException(val error: VehicleError) :
    Exception("${error.type} @${error.layer}: ${error.internalDetail}")
