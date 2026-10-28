# APPENDIX_CODE: verbatim listings for REVIEW_PACK.md

Extracted 2026-10-28 with `sed -n` from the working tree of branch `sprint27-device-proof-closure`
(HEAD `99f7cff`, plus the uncommitted changes listed in REVIEW_PACK section 1; none of those
touch a file below). Line ranges are exact and the text is unedited. Where a file is over ~300
lines, only the named ranges are shown and the rest is summarised in a note.

## A1. VehicleAdapter port and domain signal types (`:domain`)

### `domain/src/main/kotlin/com/aurocopilot/domain/VehicleAdapter.kt` (lines 1-131)

```kotlin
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
```

### `domain/src/main/kotlin/com/aurocopilot/domain/Value.kt` (lines 1-35)

```kotlin
package com.aurocopilot.domain

/**
 * Tagged-union value type, contract spec §1 (`Value = String | Number | Boolean | null`,
 * "post-coercion, ready for schema validation") and ADR-016:
 * `Intent.arguments` / `ToolCall.boundArguments` / `VehicleCommand.arguments` use
 * `Map<String, Value>` — NOT per-tool generated classes. The Tool Catalog (spec §3,
 * Sprint 2) is the single source of truth for each argument map's shape; the generic map
 * is shape-checked against the catalog, never duplicated as typed classes.
 *
 * `Number` is modeled as [Double] (JSON-number semantics; integral values are exact
 * up to 2^53), which keeps `NumberValue(3.0)` and `NumberValue(3)` one and the same
 * value and makes the spec §8 numeric comparison well-defined.
 */
sealed interface Value {

    /** Post-coercion string value. */
    data class StringValue(val v: String) : Value

    /** Post-coercion numeric value (JSON-number semantics, see class KDoc). */
    data class NumberValue(val v: Double) : Value

    /** Post-coercion boolean value. */
    data class BooleanValue(val v: Boolean) : Value

    /** Explicit null — a present-but-null value, distinct from an absent map entry. */
    data object NullValue : Value
}

/** True iff [value] is a value this [CapabilityDataType]-typed slot would accept. */
fun Value.conformsTo(dataType: CapabilityDataType): Boolean = when (dataType) {
    CapabilityDataType.FLOAT, CapabilityDataType.INT -> this is Value.NumberValue
    CapabilityDataType.BOOLEAN -> this is Value.BooleanValue
    CapabilityDataType.ENUM -> this is Value.StringValue
}
```

### `domain/src/main/kotlin/com/aurocopilot/domain/VehicleState.kt` (lines 1-44)

```kotlin
package com.aurocopilot.domain

import java.time.Instant

/**
 * Vehicle State model, contract spec §5 (pins Phase 0.2 Part 19 exactly) — a per-property
 * record that keeps desired / current / reported / verified as separate views so a
 * discrepancy is representable, never silently overwritten (Phase 0.2 Part 19, Scenario H).
 * UI and the Response Generator prefer [verified] when present; only a [VerificationState]
 * of MATCHED / CLOSE_MATCH licenses success wording (spec §8).
 *
 * @property desired the last commanded target value, if any
 * @property current the adapter-known current value (always present)
 * @property reported the last value the vehicle reported, if any
 * @property verified the value confirmed by the verification engine, if any
 * @property consistent whether the reported and verified views agree
 * @property freshness UTC instant (ms precision) of the last observation
 * @property status closed set "FRESH" | "STALE" | "UNKNOWN"
 */
data class VehicleState(
    val schemaVersion: Int,
    val propertyId: String,
    val desired: Value?,
    val current: Value,
    val reported: Value?,
    val verified: Value?,
    val consistent: Boolean,
    val freshness: Instant,
    val status: StateStatus,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(propertyId.isNotBlank()) { "VehicleState.propertyId must not be blank" }
    }
}

/** spec §5: `status : "FRESH" | "STALE" | "UNKNOWN"` — closed set. */
enum class StateStatus { FRESH, STALE, UNKNOWN }

/**
 * spec §5: `VehicleStateSnapshot = Map<String, VehicleState>` keyed by propertyId —
 * the return type of `VehicleAdapter.getVehicleState()` (spec §12).
 */
typealias VehicleStateSnapshot = Map<String, VehicleState>
```

### `domain/src/main/kotlin/com/aurocopilot/domain/VehicleEvent.kt` (lines 1-24)

```kotlin
package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * A pushed change notification, contract spec §6 (Phase 0.2 Part 20 event architecture).
 *
 * @property correlationId present when the event is a verification signal for a known
 *   command; absent (`null`) for unsolicited events
 */
data class VehicleEvent(
    val schemaVersion: Int,
    val eventId: UUID,
    val propertyId: String,
    val value: Value,
    val correlationId: UUID?,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(propertyId.isNotBlank()) { "VehicleEvent.propertyId must not be blank" }
    }
}
```

### `domain/src/main/kotlin/com/aurocopilot/domain/UxMode.kt` (lines 1-30)

```kotlin
package com.aurocopilot.domain

/**
 * Driving-state awareness (contract spec §12; ADR-062, ACR accepted 2026-09-27) — the
 * platform's answer to "is distraction optimization required right now", read from
 * `CarUxRestrictionsManager` on the AAOS rung and NEVER inferred from gear or speed: the
 * platform's own `CarDrivingStateService` already owns that derivation, and a second
 * source of truth would silently disagree with it.
 *
 * Three-valued and fail-closed:
 *  - [DRIVING] — the platform requires distraction optimization (the car is not parked);
 *  - [PARKED]  — the platform says it does not;
 *  - [UNKNOWN] — the source is absent, has not answered, or failed. UNKNOWN is the
 *    RESTRICTIVE member: a consumer gating behaviour treats it like [DRIVING], never
 *    collapses it to [PARKED]. Absence is not a parked car.
 *
 * Wire strings equal the member names; [fromWire] REJECTS an unrecognized value rather
 * than coercing it (spec §0 closed-set rule).
 */
enum class UxMode {
    DRIVING,
    PARKED,
    UNKNOWN,
    ;

    companion object {
        /** Closed-enum parse (spec §0): an unrecognized value throws, never coerces. */
        fun fromWire(raw: String): UxMode = parseClosedEnum(raw, "UxMode")
    }
}
```

### `domain/src/main/kotlin/com/aurocopilot/domain/VehicleCapability.kt` (lines 1-150)

```kotlin
package com.aurocopilot.domain

/**
 * Capability & Property model, contract spec §4 (pins Phase 0 §6 / Phase 0.2 Part 5 exactly,
 * no field renaming). Static-ish descriptor: "does this vehicle have X, and are we allowed
 * to use it?" — changes rarely (once per vehicle connection/config, not per turn).
 *
 * @property schemaVersion wire-contract version (ADR-015)
 * @property id internal domain id, e.g. "hvac.temperature" — independent of AAOS/vendor ids
 *   (Phase 0.2 Part 6). Kept as [String] exactly as pinned.
 * @property category open-ended category label, e.g. "HVAC" | "AUDIO" | "LIGHTING" | ...
 * @property supported whether the capability exists on this vehicle at all
 * @property grantableToThisApp computed at runtime via [computeGrantability]; fail-closed
 *   on unknown permission state (Phase 0.5 §4)
 * @property safetyLevel closed two-value set "NON_CRITICAL" | "SAFETY_RESTRICTED" — mirrors
 *   SafetyClassification at the capability level. Pinned as `String` in spec §4; the closed
 *   set is enforced at construction via [SafetyLevel.isValid] and parsed via [SafetyLevel.fromWire].
 * @property contextOnly ACR-070 ACR-A posture (accepted 2026-10-01): `true` marks a capability
 *   surfaced by ADAPTER-SIDE DISCOVERY that is outside the frozen 8-tool catalog and is therefore
 *   readable as CONTEXT only — the capability registry's tool path never addresses it, and no
 *   tool catalog entry may ever be created for it without a human-accepted ACR ("a ninth tool
 *   name is a guardian blocker"). The flag is ADDITIVE (defaults to `false`) so every capability
 *   that predates discovery — including the adapter catalog's own telemetry bindings, which are
 *   configured surface rather than discovered pass-through — keeps its exact pre-rung meaning.
 */
data class VehicleCapability(
    val schemaVersion: Int,
    val id: String,
    val category: String,
    val readable: Boolean,
    val writable: Boolean,
    val supported: Boolean,
    val protectionLevel: ProtectionLevel,
    val safetyLevel: String,
    val grantableToThisApp: Boolean,
    val dataType: CapabilityDataType,
    val unit: String?,
    val source: CapabilitySource,
    val contextOnly: Boolean = false,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(id.isNotBlank()) { "VehicleCapability.id must not be blank" }
        require(category.isNotBlank()) { "VehicleCapability.category must not be blank" }
        require(SafetyLevel.isValid(safetyLevel)) {
            "Unknown safetyLevel '$safetyLevel' — closed set per contract spec §4 " +
                "(allowed: ${SafetyLevel.ALLOWED}), refusing to construct"
        }
    }
}

/** spec §4: `enum ProtectionLevel { NORMAL, DANGEROUS, SIGNATURE_PRIVILEGED }` — closed set. */
enum class ProtectionLevel { NORMAL, DANGEROUS, SIGNATURE_PRIVILEGED }

/**
 * spec §4: `dataType : "float" | "int" | "boolean" | "enum"` — closed set of wire literals.
 * [wire] preserves the exact lowercase spelling pinned by the spec.
 */
enum class CapabilityDataType(val wire: String) {
    FLOAT("float"),
    INT("int"),
    BOOLEAN("boolean"),
    ENUM("enum");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): CapabilityDataType =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown CapabilityDataType '$raw' — closed set per contract spec §4"
                )
    }
}

/** spec §4: `source : "system" | "vendor"` — closed set of wire literals. */
enum class CapabilitySource(val wire: String) {
    SYSTEM("system"),
    VENDOR("vendor");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): CapabilitySource =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown CapabilitySource '$raw' — closed set per contract spec §4"
                )
    }
}

/**
 * The two-value closed set behind `VehicleCapability.safetyLevel` (spec §4). The field itself
 * is pinned as `String`; these helpers keep the set closed at construction and parse time.
 */
object SafetyLevel {
    const val NON_CRITICAL: String = "NON_CRITICAL"
    const val SAFETY_RESTRICTED: String = "SAFETY_RESTRICTED"

    val ALLOWED: Set<String> = setOf(NON_CRITICAL, SAFETY_RESTRICTED)

    fun isValid(raw: String): Boolean = raw in ALLOWED

    /** Closed-set parse per spec §0: unknown values are rejected, never coerced. */
    fun fromWire(raw: String): String =
        if (isValid(raw)) raw
        else throw IllegalArgumentException(
            "Unknown safetyLevel '$raw' — closed set per contract spec §4"
        )
}

/**
 * Runtime permission state as needed by [computeGrantability] (spec §4).
 *
 * The spec pins the function signature and its fail-closed rule but not this type's members,
 * so the minimal shape that the rule requires is used: two tri-state queries where
 * `true` = granted / `false` = denied / `null` = UNKNOWN. Unknown must always resolve to
 * "not grantable" downstream — never to a default grant (Phase 0.5 §4).
 */
interface PermissionState {
    /**
     * Whether the install holds the permission governing [capabilityId] — a DANGEROUS runtime grant
     * or (ADR-095) a NORMAL install-time one, which is held iff the manifest declares it.
     * `null` = unknown.
     */
    fun granted(capabilityId: String): Boolean?

    /**
     * SIGNATURE_PRIVILEGED path: true iff the build is OEM-allowlisted / system-signed for
     * [capabilityId]; `null` = unknown.
     */
    fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean?
}

/**
 * Pure `grantableToThisApp` computation, contract spec §4 (Part 5, fail-closed, Phase 0.5 §4).
 *
 * ```
 * NORMAL               -> true iff granted(capability.id) == true; unknown -> false
 *                         (ADR-095 ACR: an install-time permission is held iff the install
 *                          declares it — "always true" reported undeclared ones as grantable)
 * DANGEROUS            -> true iff granted(capability.id) == true; unknown -> false
 * SIGNATURE_PRIVILEGED -> true iff system-signed / OEM-allowlisted for capability.id; unknown -> false
 * ```
 */
fun computeGrantability(capability: VehicleCapability, runtimePermissionState: PermissionState): Boolean =
    when (capability.protectionLevel) {
        ProtectionLevel.NORMAL -> runtimePermissionState.granted(capability.id) == true
        ProtectionLevel.DANGEROUS -> runtimePermissionState.granted(capability.id) == true
        ProtectionLevel.SIGNATURE_PRIVILEGED ->
            runtimePermissionState.systemSignedOrOemAllowlisted(capability.id) == true
    }
```

### `domain/src/main/kotlin/com/aurocopilot/domain/Wire.kt` (lines 1-41)

```kotlin
package com.aurocopilot.domain

/**
 * Wire-contract conventions shared by every wire-boundary object in :domain.
 *
 * Contract spec §0 + ADR-015:
 *  - Every object crossing a wire boundary (L3→L5, L5→L6, L6→L7, L7→L8) carries a
 *    [SCHEMA_VERSION_FIELD]-named `schemaVersion: Int` field, starting at [CURRENT].
 *  - `UUID` (java.util.UUID, RFC 4122) is used for every `*Id` field.
 *  - `Instant` (java.time.Instant, UTC, millisecond precision) is used for every timestamp.
 *  - `enum X { ... }` is a CLOSED set — receivers must reject unknown values, never coerce.
 */
const val SCHEMA_VERSION_FIELD: String = "schemaVersion"

/** Current wire-contract schema version (ADR-015). Bump on any breaking field change. */
const val CURRENT_SCHEMA_VERSION: Int = 1

/**
 * Fail-closed guard used in the `init` block of every wire-boundary data class (ADR-015):
 * only the pinned [CURRENT_SCHEMA_VERSION] is accepted. A value from a FUTURE schema version
 * (e.g. `2` after a breaking bump) describes a shape this receiver cannot interpret, so it is
 * REJECTED at parse/construction time — never silently accepted and left to fail deep in a
 * pipeline (spec §0 fail-closed discipline).
 */
fun requireSchemaVersion(schemaVersion: Int) {
    require(schemaVersion == CURRENT_SCHEMA_VERSION) {
        "schemaVersion must be the pinned CURRENT_SCHEMA_VERSION ($CURRENT_SCHEMA_VERSION) " +
            "(ADR-015 fail-closed), was: $schemaVersion"
    }
}

/**
 * Closed-enum parse per contract spec §0: an unrecognized value is REJECTED (thrown),
 * never coerced onto a default or an `OTHER`/`UNKNOWN` bucket. Mapping an unrecognized
 * value onto an existing enum constant would manufacture a state the sender never asserted.
 */
inline fun <reified E : Enum<E>> parseClosedEnum(raw: String, enumName: String): E =
    enumValues<E>().firstOrNull { it.name == raw }
        ?: throw IllegalArgumentException(
            "Unknown $enumName value '$raw' — closed enum per contract spec §0, refusing to coerce"
        )
```

## A2. Analytics signal / measurement model (`:domain-analytics`)

### `domain-analytics/src/main/kotlin/com/aurocopilot/domain/analytics/AnalyticsModels.kt` (lines 1-340)

340 lines, included whole because it is the measurement model.

```kotlin
package com.aurocopilot.domain.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant
import java.util.UUID

/**
 * Analytics domain model (post-Sprint-27 extension rung): the types the vehicle-telemetry
 * pipeline exchanges across module boundaries.
 *
 * Design rules this file follows, from the frozen docs and the accepted ACR posture
 * (ADR-070 ACR-E): metrics are ADDITIVE data, sourced from the vehicle layer or computed
 * deterministically — never from the model; every boxed type carries `schemaVersion`
 * (ADR-015); closed enums reject unknown values and never coerce (spec §0); and a metric
 * whose source is absent is reported UNAVAILABLE with a reason, never as a zero.
 *
 * The metrics are framed the way OBD-II frames them (speed, RPM, coolant temperature,
 * load, throttle, fuel level, …) but the SOURCE is the AAOS vehicle layer / emulator: a
 * metric that a given vehicle does not expose simply has no descriptor and no card. No
 * OBD-II transport (Bluetooth/Serial) exists anywhere in this pipeline.
 */
object MetricIds {
    // Vehicle-backed metrics — the id is the VehicleAdapter capability id (spec §4: the
    // internal domain id at the boundary; ADR-070 ACR-B). A binding whose capability is
    // absent from discovery produces no descriptor at all.
    const val VEHICLE_SPEED: String = "VEHICLE_SPEED"
    const val ENGINE_RPM: String = "ENGINE_RPM"
    const val COOLANT_TEMP: String = "COOLANT_TEMP"
    const val ENGINE_LOAD: String = "ENGINE_LOAD"
    const val THROTTLE_POSITION: String = "THROTTLE_POSITION"
    const val FUEL_LEVEL: String = "FUEL_LEVEL"
    const val ODOMETER: String = "ODOMETER"
    const val AMBIENT_TEMP: String = "AMBIENT_TEMP"
    const val HVAC_TEMPERATURE: String = "HVAC_TEMPERATURE_CONTROL"
    const val HVAC_POWER: String = "HVAC_POWER_CONTROL"
    const val HVAC_FAN_SPEED: String = "HVAC_FAN_CONTROL"
    const val AUDIO_VOLUME: String = "AUDIO_VOLUME_CONTROL"
    const val GEAR_SELECTION: String = "GEAR_SELECTION"
    const val IGNITION_STATE: String = "IGNITION_STATE"

    /** The vehicle's OWN low-fuel warning (a boolean the platform raises; never computed here). */
    const val FUEL_LEVEL_LOW: String = "FUEL_LEVEL_LOW"

    /** The vehicle's OWN range estimate, in metres (AOSP RANGE_REMAINING); never computed here. */
    const val RANGE_REMAINING: String = "RANGE_REMAINING"

    /** The vehicle's OWN oil-level classification (AOSP VehicleOilLevel code); a code, not a quantity. */
    const val ENGINE_OIL_LEVEL: String = "ENGINE_OIL_LEVEL"

    /** Instantaneous fuel use (L/h). No standard AAOS property: only a source that publishes it fills it. */
    const val ENGINE_FUEL_RATE: String = "ENGINE_FUEL_RATE"
    // EV telemetry metrics — per ACR-E (ADR-070); sourced from the vehicle layer
    const val EV_BATTERY_LEVEL: String = "EV_BATTERY_LEVEL"
    const val EV_CHARGE_PORT_CONNECTED: String = "EV_CHARGE_PORT_CONNECTED"
    const val EV_BATTERY_CAPACITY: String = "EV_BATTERY_CAPACITY"
    const val EV_INSTANTANEOUS_CHARGE_RATE: String = "EV_INSTANTANEOUS_CHARGE_RATE"
    // Derived metrics — computed by [AnalyticsEngine], never read from the vehicle.
    const val DERIVED_TRIP_DISTANCE: String = "DERIVED_TRIP_DISTANCE"
    const val DERIVED_TRIP_DURATION: String = "DERIVED_TRIP_DURATION"
    const val DERIVED_TRIP_AVG_SPEED: String = "DERIVED_TRIP_AVG_SPEED"
    const val DERIVED_TRIP_MAX_SPEED: String = "DERIVED_TRIP_MAX_SPEED"
    const val DERIVED_IDLE_TIME: String = "DERIVED_IDLE_TIME"
    const val DERIVED_HARD_ACCELERATIONS: String = "DERIVED_HARD_ACCELERATIONS"
    const val DERIVED_HARD_BRAKINGS: String = "DERIVED_HARD_BRAKINGS"
    const val DERIVED_SPEED_CONSISTENCY: String = "DERIVED_SPEED_CONSISTENCY"
    const val DERIVED_DRIVING_SCORE: String = "DERIVED_DRIVING_SCORE"
    const val DERIVED_FUEL_EFFICIENCY: String = "DERIVED_FUEL_EFFICIENCY"
    const val DERIVED_ENERGY_EFFICIENCY: String = "DERIVED_ENERGY_EFFICIENCY"
}

/** Reasons surfaced when a derived metric cannot be computed. Never a fabricated value. */
object UnavailableReasons {
    const val NO_SPEED_SOURCE = "vehicle exposes no speed signal"
    const val INSUFFICIENT_SAMPLES = "not enough samples yet"
    const val NO_CONSUMPTION_SOURCE = "vehicle exposes no fuel/energy-rate signal"
    const val NO_EFFICIENCY_REFERENCE = "no efficiency reference configured"
    const val TRIP_TOO_SHORT = "trip too short to score"
    const val NOT_YET_COMPUTED = "not computed yet"

    /**
     * The vehicle does not publish this signal at all (absent from the capability list, or
     * the binding was refused). Distinct from "no reading yet": this one will never arrive
     * on this vehicle, so a narrator may say so instead of implying it is still coming.
     */
    const val NO_SUCH_METRIC = "this vehicle exposes no such signal"

    /** Nothing has been recorded yet — distinct from a signal that does not exist. */
    const val NO_TELEMETRY_RECORDED = "no telemetry has been recorded yet"

    /**
     * ADR-092: the vehicle exposes a signal this answer reads, and the policy engine denies reading
     * it. Distinct from absence: the data may exist, this app may not use it for the answer.
     */
    const val SENSOR_NOT_PERMITTED = "a signal this answer reads is not permitted"
}

/** Closed category set for grouping metrics in the UI and in query answers. */
enum class MetricCategory {
    POWERTRAIN,     // speed, RPM, load, throttle, coolant
    ENERGY,         // fuel level, consumption, efficiency
    HVAC,           // cabin climate
    AUDIO,          // media volume
    CHASSIS,        // odometer, distance
    TRIP,           // per-trip aggregates
    ENVIRONMENT,    // ambient conditions
    OTHER,
}

/** Closed data-type set. Maps onto [Value] variants. */
enum class MetricDataType {
    FLOAT,      // Value.NumberValue
    INT,        // Value.NumberValue, integral
    BOOLEAN,    // Value.BooleanValue
    ENUM,       // Value.StringValue (known member)
    STRING,     // Value.StringValue (free text, e.g. VIN)
}

/** Where a metric's values come from. Closed set — extend together with a real producer. */
enum class MetricSource {
    /** Read from the vehicle layer (VehicleAdapter capability). */
    VEHICLE,

    /** Deterministically computed by [AnalyticsEngine]. */
    DERIVED,
}

/** How reliable a derived value is. */
enum class ConfidenceLevel {
    /** Computed directly from sufficient, fresh data. */
    HIGH,

    /** Computed from partial or short-window data. */
    MEDIUM,

    /** Computed from sparse/uncertain data; the UI states the uncertainty. */
    LOW,

    /** Could not be computed; [DerivedMetric.value] is null and a reason is stated. */
    UNAVAILABLE,
}

/**
 * Descriptor for one measurable quantity. [propertyId] names the VehicleAdapter capability a
 * VEHICLE-sourced metric reads through; DERIVED metrics have no property. [unit] is the unit
 * of the RAW value as delivered by the source (e.g. AAOS `PERF_VEHICLE_SPEED` is m/s) —
 * display conversion happens in the presentation layer, never by mutating stored values.
 */
data class MetricDescriptor(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String,
    val label: String,
    val category: MetricCategory,
    val dataType: MetricDataType,
    val unit: String?,
    val propertyId: String?,
    val source: MetricSource,
    val minSampleIntervalMs: Long,
    val supportsSubscription: Boolean,
    /** Documentation-only OBD-II mapping for the conceptual metric (no transport exists). */
    val conceptualObd2Pid: String? = null,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(id.isNotBlank()) { "MetricDescriptor.id must not be blank" }
        require(source != MetricSource.VEHICLE || propertyId != null) {
            "MetricDescriptor '$id': VEHICLE-sourced metrics must name their propertyId"
        }
    }
}

/**
 * One reading of a metric. Three outcomes, all explicit:
 *  - [Success] — a real value with the time it was read;
 *  - [Unavailable] — the source exists in concept but not on this vehicle / not yet
 *    readable; carries a stated reason (never a zero, never a stale value);
 *  - [Error] — the read failed; carries the pinned §6 [VehicleError].
 */
sealed interface MetricValue {
    val timestamp: Instant

    data class Success(
        val value: Value,
        override val timestamp: Instant,
    ) : MetricValue

    data class Unavailable(
        val reason: String,
        override val timestamp: Instant,
    ) : MetricValue

    data class Error(
        val error: VehicleError,
        override val timestamp: Instant,
    ) : MetricValue
}

/**
 * Vehicle-scoped batch of readings at a point in time, as recorded by the repository.
 * Successful reads and failed reads are kept separate by type so neither can masquerade as
 * the other.
 */
data class TelemetrySnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val vehicleScope: String,
    val timestamp: Instant,
    val metrics: Map<String, MetricValue.Success> = emptyMap(),
    val errors: Map<String, MetricValue.Error> = emptyMap(),
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(vehicleScope.isNotBlank()) { "TelemetrySnapshot.vehicleScope must not be blank" }
    }
}

/** Aggregated statistics for a numeric metric over a closed time window. */
data class MetricAggregates(
    val metricId: String,
    val windowStart: Instant,
    val windowEnd: Instant,
    val count: Long,
    val min: Double,
    val max: Double,
    val avg: Double,
) {
    init {
        require(count > 0) { "MetricAggregates.count must be > 0 for a computed aggregate" }
    }
}

/**
 * A deterministic, explainable driving score. [overall] is null exactly when no component
 * could be computed (the reason is stated). [coverage] is the share of the configured
 * weight that actually had data, so a score from 40% of the weights is presented as such.
 */
data class DrivingScore(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val overall: Double?,
    val components: List<DrivingScoreComponent>,
    val coverage: Double,
    val unavailableReason: String?,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(overall == null || overall in 0.0..100.0) {
            "DrivingScore.overall must be in [0, 100], was: $overall"
        }
        require(coverage in 0.0..1.0) { "DrivingScore.coverage must be in [0, 1], was: $coverage" }
        require(overall != null || unavailableReason != null) {
            "DrivingScore: an unavailable score must state its reason"
        }
    }
}

/** One scored dimension of [DrivingScore]; [formula] is the documented formula text. */
data class DrivingScoreComponent(
    val id: String,
    val label: String,
    val weight: Double,
    val score: Double?,
    val available: Boolean,
    val unavailableReason: String?,
    val formula: String,
    val detail: String?,
) {
    init {
        require(weight > 0.0) { "DrivingScoreComponent.weight must be > 0" }
        require(available == (score != null)) {
            "DrivingScoreComponent '$id': available == (score != null) must hold"
        }
        require(score == null || score in 0.0..100.0) {
            "DrivingScoreComponent '$id': score must be in [0, 100], was: $score"
        }
    }
}

/**
 * A trip: the interval between the first sustained movement and the following sustained
 * stop (this platform exposes no ignition signal, so movement is the trip boundary — the
 * definition is stated rather than implied). [endTime] is null while in progress; all
 * measured fields are null until the trip is finalized by [AnalyticsEngine].
 */
data class TripSummary(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val tripId: UUID,
    val vehicleScope: String,
    val startTime: Instant,
    val endTime: Instant?,
    val distanceKm: Double? = null,
    val durationSeconds: Long? = null,
    val avgSpeedKph: Double? = null,
    val maxSpeedKph: Double? = null,
    val idleSeconds: Long? = null,
    val hardAccelerationEvents: Int? = null,
    val hardBrakingEvents: Int? = null,
    val speedConsistency: Double? = null,
    val fuelConsumptionLPer100Km: Double? = null,
    val energyConsumptionWhPerKm: Double? = null,
    val drivingScore: DrivingScore? = null,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(vehicleScope.isNotBlank()) { "TripSummary.vehicleScope must not be blank" }
    }

    /** An in-progress trip has no end time; a completed one must have one. */
    val isInProgress: Boolean get() = endTime == null
}

/**
 * A derived (computed) metric. When [available] is false, [value] is null and
 * [unavailableReason] states why — the UI renders "unavailable" instead of a misleading 0,
 * and the agent-facing queries refuse to invent a number.
 */
data class DerivedMetric(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val metricId: String,
    val label: String,
    val category: MetricCategory,
    val unit: String?,
    val value: Value?,
    val available: Boolean,
    val unavailableReason: String?,
    val confidence: ConfidenceLevel,
    val computation: String,
    val sourceMetrics: List<String>,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(available == (value != null)) {
            "DerivedMetric '$metricId': available == (value != null) must hold"
        }
        require(available || unavailableReason != null) {
            "DerivedMetric '$metricId': an unavailable metric must state its reason"
        }
    }
}
```

### `domain-analytics/src/main/kotlin/com/aurocopilot/domain/analytics/VehicleDataProvider.kt` (lines 1-79)

```kotlin
package com.aurocopilot.domain.analytics

import com.aurocopilot.domain.Value
import kotlinx.coroutines.flow.Flow

/**
 * The vehicle-data abstraction (post-Sprint-27 extension rung): the ONLY analytics-facing
 * source of raw vehicle readings. Consumers (repository, engine, UI state, agent queries)
 * depend on this port and never on a concrete vehicle API — the UI in particular must not
 * touch AAOS or `VehicleAdapter` directly.
 *
 * The port is deliberately shaped so the implementation can be swapped without its
 * consumers changing:
 *  - discovery is explicit via [getAvailableMetrics] — a vehicle that lacks a capability
 *    simply omits its descriptor (the app graph binds one provider over whichever
 *    [com.aurocopilot.domain.VehicleAdapter] rung is active);
 *  - reads are point-in-time ([readMetric], [readMetrics]);
 *  - live updates are push-based ([subscribeToMetric]) and report failures ON the flow as
 *    [MetricValue.Error] — a subscription path never throws success and never fabricates a
 *    value (the ADR-019 D1 posture, restated at this layer).
 *
 * Fail-closed contract, mapped to the pinned §6 taxonomy:
 *  - unknown metric id                       -> CAPABILITY_ERROR
 *  - capability absent / not readable        -> CAPABILITY_ERROR / PERMISSION_ERROR
 *  - value type does not match the descriptor-> VALIDATION_ERROR
 *  - vehicle unavailable / read failure      -> VEHICLE_ERROR
 * No silent defaults, no fabricated values.
 */
interface VehicleDataProvider {

    /** Provider identity for diagnostics and capability negotiation. */
    val providerId: String

    /** Every metric this provider can currently serve, discovered from the vehicle. */
    fun getAvailableMetrics(): List<MetricDescriptor>

    /** Point-in-time read of one metric; failures come back as [MetricValue.Error]. */
    fun readMetric(metricId: String): MetricValue

    /** Best-effort batch read; per-metric failures stay per-metric in the returned map. */
    fun readMetrics(metricIds: Set<String>): Map<String, MetricValue>

    /**
     * Live updates for one metric. Emits [MetricValue.Success] on change, [MetricValue.Error]
     * if the subscription fails, and completes when unsubscribed. Errors are values on this
     * flow, never thrown from the subscription call itself.
     */
    fun subscribeToMetric(metricId: String): Flow<MetricValue>
}

/** True when [value] is a value a slot of [dataType] would accept (spec §0, post-coercion). */
fun Value.matches(dataType: MetricDataType): Boolean = when (dataType) {
    MetricDataType.FLOAT, MetricDataType.INT -> this is Value.NumberValue
    MetricDataType.BOOLEAN -> this is Value.BooleanValue
    MetricDataType.ENUM, MetricDataType.STRING -> this is Value.StringValue
}

/**
 * Plan Phase 5: where the bound vehicle's data comes from — declared by whoever BINDS the adapter,
 * because the frozen `VehicleState` wire shape carries no provenance (adding one is an ACR) and a
 * simulated value must never be presented as a measurement.
 *
 * Closed set (spec §0): an origin this enum does not name is rejected, never coerced.
 */
enum class VehicleDataOrigin {
    /** Read from the platform's vehicle property service (on an emulator: its VHAL simulation). */
    PLATFORM,

    /** Produced by AuroCopilot's own deterministic drive simulator — every value is synthetic. */
    SIMULATED,

    /**
     * ACR-O1 (ADR-086, ADR-091): read from the car's OBD-II port through a paired ELM327-class
     * Bluetooth adapter, read-only. It labels a diagnostics READING on a PLATFORM build, and —
     * ACR-H1 (ADR-099, amending ADR-091 D4) — a head unit's whole graph, whose vehicle binding is
     * the OBD-II live adapter. The graph enforces the pairing both ways.
     */
    OBD_ADAPTER,
}
```

### `domain-analytics/src/main/kotlin/com/aurocopilot/domain/analytics/Obd.kt` (lines 1-56)

```kotlin
package com.aurocopilot.domain.analytics

/**
 * ACR-O1 (ADR-086, ADR-091): the byte-stream seam to an ELM327-class OBD-II adapter. One call is one
 * command line out and the adapter's reply back (everything before its `>` prompt). The Bluetooth
 * RFCOMM implementation lives in `:aaos-shell` (it needs the Android SDK); the read-only source and
 * its command policy live in `:vehicle-integration-analytics` and never see Bluetooth.
 */
interface ObdTransport : AutoCloseable {
    /** Sends [command] (no line ending) and returns the reply text. Throws on I/O failure or timeout. */
    fun send(command: String): String
}

/** Opens a transport to the adapter the driver chose, or null when they have chosen none. */
fun interface ObdTransportFactory {
    fun open(): ObdTransport?
}

/** A Bluetooth adapter already paired with the car's head unit, as the driver sees it. */
data class PairedAdapter(val address: String, val name: String)

/**
 * ACR-O1's hard line: the ONLY commands this app may send. A fixed set of `AT` configuration
 * commands and the read-only OBD modes 01–03 (current data, freeze frame, stored codes). Mode 04
 * (clear codes) and every higher mode — anything that could change the car — is refused before a
 * byte is written. A write needs its own ACR naming it and why it is not safety-critical.
 */
object ObdCommandPolicy {
    /** Reset, echo off, linefeeds off, spaces off, headers off, automatic protocol. */
    val SETUP: List<String> = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")

    /** Read stored diagnostic trouble codes (mode 03). */
    const val READ_STORED_CODES: String = "03"

    private val READ_ONLY_OBD = Regex("0[123][0-9A-F]*")

    fun isAllowed(command: String): Boolean = command in SETUP || READ_ONLY_OBD.matches(command)

    fun requireAllowed(command: String): String {
        if (!isAllowed(command)) throw ObdCommandRefusedException()
        return command
    }
}

/** A command outside [ObdCommandPolicy] was attempted — a structural defect, never an adapter problem. */
class ObdCommandRefusedException : IllegalArgumentException("OBD command refused: only AT setup and read-only modes 01-03 may be sent")

/**
 * A transport that cannot send anything outside [ObdCommandPolicy] — the source wraps every adapter
 * in it, and the shell's Bluetooth transport ALSO checks the policy itself (defence in depth: a
 * future caller cannot bypass it by holding the raw transport).
 */
class PolicedObdTransport(private val inner: ObdTransport) : ObdTransport {
    override fun send(command: String): String = inner.send(ObdCommandPolicy.requireAllowed(command))
    override fun close() = inner.close()
}
```

## A3. OBD-II: PID table, decoder, ELM327 init, live adapter, DTC reader, Bluetooth transport

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/obd/ObdLiveVehicleAdapter.kt` (lines 42-234)

556-line file. Shown: the link seam, ObdPid, link states, class KDoc and constructor, connect / poll / disconnect.

```kotlin
/**
 * One open line to an ELM327-style OBD-II adapter. The shell hands in the analytics module's
 * `PolicedObdTransport` (ACR-O1's command policy), so this module gains no new edge, and the
 * adapter keeps its own allowlist on top ([ObdLiveVehicleAdapter.ALLOWED]).
 */
interface ObdLink : AutoCloseable {
    /** Sends [command] (no line ending) and returns the reply text. Throws on I/O failure or timeout. */
    fun send(command: String): String
}

/** Opens a line to the adapter the driver chose, or null when they have chosen none. */
fun interface ObdLinkOpener {
    fun open(): ObdLink?
}

/** One SAE J1979 mode-01 parameter this adapter decodes, and the capability it becomes. */
data class ObdPid(
    val pid: Int,
    val capabilityId: String,
    val category: String,
    val unit: String,
    val dataBytes: Int,
    val decode: (IntArray) -> Double,
)

/** Where the live link stands. Closed set; the shell states each in words. */
enum class ObdLinkState { NO_ADAPTER_CHOSEN, CONNECTED, PERMISSION_NEEDED, UNREACHABLE, UNREADABLE }

/**
 * Head-unit rung (ADR-098): a READ-ONLY [VehicleAdapter] over an OBD-II adapter's live data, for
 * Android head units that have no `android.car` (the user's "Android head units" choice). No
 * `android.car` import, no Android import: pure JVM, host-testable.
 *
 * - **Discovery is the car's own answer.** [connect] asks mode 01 PIDs 00/20/40 which PIDs the car
 *   supports; only those in [PIDS] become capabilities. Nothing is assumed present.
 * - **Reads never wait on Bluetooth.** The I/O ([connect], [poll], [disconnect] — blocking, off the
 *   main thread) holds its own lock; reads take only the state lock, which no I/O is held under.
 *   [getProperty] serves the last polled sample only while it is younger than [maxSampleAge]; an
 *   older one is refused (VEHICLE_ERROR), never shown as current. Value streams do not replay, so a
 *   late subscriber never receives an old sample as a new one.
 * - **Failures are reported.** A PID that stops answering (NO DATA, a malformed or short reply)
 *   puts one VEHICLE_ERROR on [subscriptionErrors] when it starts failing (ADR-019 D1), not one per
 *   poll; a lost link closes the line and reports too.
 * - **Grants are computed (spec §4).** [linkProtection] is the protection level of the permission
 *   that opens the link (BLUETOOTH_CONNECT is DANGEROUS on API 31+); `grantableToThisApp` comes from
 *   [permissions] through `computeGrantability`, never hard-coded.
 * - **Writes are refused.** Every capability is read-only; `setProperty`/`executeCommand` answer
 *   REPORTED_FAILURE / CAPABILITY_ERROR. Climate tools therefore find no capability on a head unit.
 * - **Driving state from speed — this adapter only (ACR-H1, ADR-099, the user's decision).** A head
 *   unit has no platform driving-state service, and ADR-062's "never from speed" left it locked for
 *   good. Here, and only here: a FRESH speed reading of exactly 0 held for [parkedAfter] → PARKED;
 *   any fresh non-zero reading → DRIVING; a missing, stale or unsupported speed, a lost link, or no
 *   link → UNKNOWN (restrictive). Inside the hold window the state stays DRIVING if it was, else
 *   UNKNOWN — never PARKED early. The AAOS adapter still reads the platform service only.
 */
class ObdLiveVehicleAdapter(
    private val opener: ObdLinkOpener,
    private val permissions: PermissionState,
    private val linkProtection: ProtectionLevel = ProtectionLevel.DANGEROUS,
    private val clock: () -> Instant = { Instant.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val maxSampleAge: Duration = DEFAULT_MAX_SAMPLE_AGE,
    private val parkedAfter: Duration = DEFAULT_PARKED_AFTER,
    private val maxReadingGap: Duration = DEFAULT_MAX_READING_GAP,
    private val watchdogTick: Duration = Duration.ofSeconds(1),
    watchdogScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : VehicleAdapter, AutoCloseable {

    private val _drivingStateUpdates = MutableStateFlow(UxMode.UNKNOWN)

    /** When the current unbroken run of fresh zero-speed readings began (stateLock). */
    private var stationarySince: Instant? = null

    /** When the last fresh speed reading arrived (stateLock); null when the run is broken. */
    private var lastSpeedAt: Instant? = null

    /** Serialises the Bluetooth I/O. Never taken by a read. */
    private val ioLock = Any()

    /** Guards [supported], [samples] and [failing]. Never held across I/O. */
    private val stateLock = Any()

    private var link: ObdLink? = null // guarded by ioLock
    private var supported: List<ObdPid> = emptyList()
    private val samples = HashMap<String, Pair<Value, Instant>>()
    private val failing = HashSet<String>()
    private val flows: Map<String, MutableSharedFlow<Value>> =
        PIDS.associate { it.capabilityId to MutableSharedFlow(replay = 0, extraBufferCapacity = 64) }
    private val errors = MutableSharedFlow<VehicleError>(extraBufferCapacity = 64)

    @Volatile var linkState: ObdLinkState = ObdLinkState.NO_ADAPTER_CHOSEN
        private set

    /**
     * Opens the link, configures the adapter and discovers the car's supported PIDs (blocking I/O).
     * Discovery that finds nothing leaves the adapter with no capabilities — honest absence.
     */
    fun connect(): ObdLinkState = synchronized(ioLock) {
        closeLink()
        // Guardian B1: from here the link is gone, so whatever follows — success or any failure exit —
        // starts from UNKNOWN; a failed reconnect can never leave the stream at PARKED.
        updateDrivingState(null, clock())
        if (closed) return linkState(ObdLinkState.NO_ADAPTER_CHOSEN)
        val opened = try {
            opener.open() ?: return linkState(ObdLinkState.NO_ADAPTER_CHOSEN)
        } catch (e: SecurityException) {
            return linkState(ObdLinkState.PERMISSION_NEEDED)
        } catch (e: Exception) {
            return linkState(ObdLinkState.UNREACHABLE)
        }
        try {
            for (command in SETUP) {
                if (send(opened, command).contains('?')) {
                    opened.close()
                    return linkState(ObdLinkState.UNREADABLE)
                }
            }
            val found = discoverSupported(opened)
            link = opened
            synchronized(stateLock) {
                supported = PIDS.filter { it.pid in found }
                failing.clear()
            }
            updateDrivingState(null, clock())
            linkState(ObdLinkState.CONNECTED)
        } catch (e: IllegalArgumentException) {
            // A command-POLICY refusal (ObdCommandRefusedException) is a defect in the command
            // list, never an unreachable adapter: loud, as ADR-091 settled for the codes source.
            opened.close()
            throw e
        } catch (e: ObdCommandNotAllowedException) {
            opened.close()
            throw e
        } catch (e: SecurityException) {
            opened.close()
            linkState(ObdLinkState.PERMISSION_NEEDED)
        } catch (e: Exception) {
            opened.close()
            linkState(ObdLinkState.UNREACHABLE)
        }
    }

    /**
     * Reads every supported PID once (blocking I/O) and publishes the samples. A PID that does not
     * answer keeps no new sample (its old one ages out) and is reported once when it starts failing;
     * a lost link closes the line, reports a VEHICLE_ERROR, and the next [connect] starts over.
     */
    fun poll() {
        val published = mutableListOf<Pair<String, Value>>()
        val reported = mutableListOf<VehicleError>()
        synchronized(ioLock) {
            if (closed) return
            val open = link ?: return
            val pids = synchronized(stateLock) { supported }
            try {
                for (pid in pids) {
                    val value = PidDecoder.decode(pid, send(open, "01%02X".format(pid.pid)))
                    val at = clock()
                    synchronized(stateLock) {
                        if (value != null) {
                            samples[pid.capabilityId] = value to at
                            failing.remove(pid.capabilityId)
                        } else if (failing.add(pid.capabilityId)) {
                            reported += newError(ErrorType.VEHICLE_ERROR, "OBD-II PID '${pid.capabilityId}' gave no readable reply")
                        }
                    }
                    if (value != null) published += pid.capabilityId to value
                }
                val speed = published.firstOrNull { it.first == SPEED_ID }?.second as? Value.NumberValue
                updateDrivingState(speed?.v, clock())
            } catch (e: IllegalArgumentException) {
                updateDrivingState(null, clock())
                throw e
            } catch (e: ObdCommandNotAllowedException) {
                updateDrivingState(null, clock())
                throw e
            } catch (e: Exception) {
                closeLink()
                linkState = if (e is SecurityException) ObdLinkState.PERMISSION_NEEDED else ObdLinkState.UNREACHABLE
                updateDrivingState(null, clock())
                reported += newError(ErrorType.VEHICLE_ERROR, "OBD-II link lost: ${e.javaClass.simpleName}")
            }
        }
        for ((id, value) in published) flows[id]?.tryEmit(value)
        for (error in reported) errors.tryEmit(error)
    }

    /** Closes the link (the driver removed the adapter; blocking). Capabilities stay as discovered; reads age out. */
    fun disconnect() = synchronized(ioLock) {
        closeLink()
        linkState = ObdLinkState.NO_ADAPTER_CHOSEN
        updateDrivingState(null, clock())
    }
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/obd/ObdLiveVehicleAdapter.kt` (lines 405-423)

```kotlin
    }

    private fun send(open: ObdLink, command: String): String {
        if (command !in SETUP && !MODE_01.matches(command)) throw ObdCommandNotAllowedException(command)
        return open.send(command)
    }

    /** PIDs 00, 20 and 40 each answer a 32-bit mask of the next 32; bit 0 says whether to ask on. */
    private fun discoverSupported(open: ObdLink): Set<Int> {
        val found = HashSet<Int>()
        for (base in listOf(0x00, 0x20, 0x40)) {
            val mask = PidDecoder.supportMask(base, send(open, "01%02X".format(base))) ?: break
            for (bit in 0 until 32) {
                if (mask and (1L shl (31 - bit)) != 0L) found += base + bit + 1
            }
            if (base + 0x20 !in found) break
        }
        return found
    }
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/obd/ObdLiveVehicleAdapter.kt` (lines 469-556)

```kotlin
    companion object {
        /** ACR-O1's AT setup: reset, echo off, linefeeds off, spaces off, headers off, automatic protocol. */
        val SETUP: List<String> = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")

        /** The only data command this adapter sends: a mode-01 (current data) request for one PID. */
        val MODE_01 = Regex("01[0-9A-F]{2}")

        /** What a borrowed link may send besides [SETUP]: ACR-O1's read-only modes 01-03. */
        private val BORROWED = Regex("0[123][0-9A-F]*")

        /** ACR-H1: how long a fresh zero-speed run must last before the car counts as parked (the user's 5 s). */
        val DEFAULT_PARKED_AFTER: Duration = Duration.ofSeconds(5)

        /**
         * Guardian B2/B3: speed readings further apart than this are a gap — the hold restarts, and with
         * no reading for this long the stream goes UNKNOWN. Polls run every second; 4 s leaves room for a
         * slow adapter's full PID round (HARDWARE DEPENDENT — measured in the device session).
         */
        val DEFAULT_MAX_READING_GAP: Duration = Duration.ofSeconds(4)

        private const val SPEED_ID = "VEHICLE_SPEED"

        /** A sample older than this is refused rather than shown as the car's current value. */
        val DEFAULT_MAX_SAMPLE_AGE: Duration = Duration.ofSeconds(10)

        private fun percent(b: IntArray) = b[0] * 100.0 / 255.0

        /**
         * The decoded PIDs (SAE J1979 mode 01 formulas). Capability ids are the analytics metric ids,
         * so `MetricBindings.DEFAULT` binds them; units are the bindings' own.
         */
        val PIDS: List<ObdPid> = listOf(
            ObdPid(0x04, "ENGINE_LOAD", "POWERTRAIN", "%", 1, ::percent),
            ObdPid(0x05, "COOLANT_TEMP", "POWERTRAIN", "°C", 1) { b -> b[0] - 40.0 },
            ObdPid(0x0C, "ENGINE_RPM", "POWERTRAIN", "rpm", 2) { b -> (b[0] * 256 + b[1]) / 4.0 },
            // km/h on the wire; the platform's (and the binding's) unit is m/s.
            ObdPid(0x0D, "VEHICLE_SPEED", "DRIVING", "m/s", 1) { b -> b[0] / 3.6 },
            ObdPid(0x11, "THROTTLE_POSITION", "POWERTRAIN", "%", 1, ::percent),
            ObdPid(0x2F, "FUEL_LEVEL", "POWERTRAIN", "%", 1, ::percent),
            ObdPid(0x46, "AMBIENT_TEMP", "ENVIRONMENT", "°C", 1) { b -> b[0] - 40.0 },
            ObdPid(0x5E, "ENGINE_FUEL_RATE", "POWERTRAIN", "L/h", 2) { b -> (b[0] * 256 + b[1]) / 20.0 },
        )
    }
}

/** A command outside the adapter's own allowlist: a defect in this class, so it is loud. */
class ObdCommandNotAllowedException(command: String) :
    IllegalStateException("OBD command '$command' is outside the live-data allowlist")

/**
 * Mode-01 reply decoding, fail-closed: a reply that is not exactly `41 <pid> <n data bytes>` in hex
 * is no reading (null) — never a partial or guessed value.
 */
object PidDecoder {
    private const val HEX = "0123456789ABCDEF"

    /** The data bytes of the first well-formed `41 <pid>` line in [reply], or null. */
    fun dataBytes(pid: Int, count: Int, reply: String): IntArray? {
        val prefix = "41%02X".format(pid)
        val line = reply.uppercase()
            .replace("SEARCHING...", "")
            .split('\r', '\n', '>')
            .map { it.trim().replace(" ", "") }
            .firstOrNull { it.startsWith(prefix) }
            ?: return null
        val data = line.drop(prefix.length)
        if (data.length != count * 2 || data.any { it !in HEX }) return null
        return IntArray(count) { data.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    fun decode(pid: ObdPid, reply: String): Value? =
        dataBytes(pid.pid, pid.dataBytes, reply)?.let { Value.NumberValue(pid.decode(it)) }

    /** The 32-bit supported-PID mask a PID-00/20/40 reply carries; ECUs answering separately are OR-ed. */
    fun supportMask(base: Int, reply: String): Long? {
        val prefix = "41%02X".format(base)
        val masks = reply.uppercase()
            .replace("SEARCHING...", "")
            .split('\r', '\n', '>')
            .map { it.trim().replace(" ", "") }
            .filter { it.startsWith(prefix) }
            .mapNotNull { line ->
                val data = line.drop(prefix.length)
                if (data.length != 8 || data.any { it !in HEX }) null else data.toLong(16)
            }
        return if (masks.isEmpty()) null else masks.reduce { a, b -> a or b }
    }
}
```

Omitted from `ObdLiveVehicleAdapter.kt`: lines 235-404 (borrowedLink with its own 01-03 allowlist;
drivingState / drivingStateUpdates; the 1 s watchdog that drives the stream to UNKNOWN after
`maxReadingGap`; the speed-to-UxMode state machine; getCapabilities, getProperty,
subscribeToProperty, setProperty, executeCommand, getVehicleState; all described in REVIEW_PACK
section 5) and lines 424-468 (capabilityOf, refused, newError).

### `vehicle-integration-analytics/src/main/kotlin/com/aurocopilot/vehicleintegration/analytics/Obd2DiagnosticsSource.kt` (lines 1-156)

```kotlin
package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsSource
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.ObdCommandPolicy
import com.aurocopilot.domain.analytics.PolicedObdTransport
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.ObdTransportFactory
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant

/** The outcome of decoding a mode-03 reply. */
sealed interface Mode03Result {
    data class Codes(val codes: List<TroubleCode>) : Mode03Result
    data class Unreadable(val reason: DiagnosticsUnavailableReason) : Mode03Result
}

/**
 * Decodes an ELM327 mode-03 reply. Fail-closed: anything it cannot read in full is UNREADABLE —
 * never a partial list presented as the car's codes, and never "no codes" for a car that did not
 * answer (`NO DATA` is "no response", because some ECUs say it when they have codes they will not
 * send and others when they are not listening — the app cannot tell, so it does not claim clean).
 */
object Mode03Decoder {
    private val ERRORS = listOf("?", "UNABLE TO CONNECT", "ERROR", "STOPPED", "BUFFER FULL", "BUS BUSY", "FB ERROR", "DATA ERROR")

    fun decode(reply: String): Mode03Result {
        val raw = reply.uppercase()
            .replace("SEARCHING...", "")
            .split('\r', '\n')
            .map { it.trim().replace(" ", "") }
            .filter { it.isNotEmpty() }
        val lines = isoTpMessage(raw)?.let { listOf(it) }
            // A single-frame CAN line may still carry a "0:" frame index — the index, not data.
            ?: raw.map { it.substringAfter(':') }
        if (lines.isEmpty()) return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_NO_RESPONSE)
        if (lines.any { it == "NODATA" }) return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_NO_RESPONSE)
        if (lines.any { line -> ERRORS.any { line.contains(it.replace(" ", "")) } }) {
            return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
        }
        val codes = mutableListOf<TroubleCode>()
        for (line in lines) {
            if (!line.startsWith("43") || line.length % 2 != 0 || line.any { it !in HEX }) {
                return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
            }
            val bytes = line.drop(2).chunked(2)
            val pairs = if (bytes.size % 2 == 1) {
                // CAN (ISO 15765): a count byte, then exactly that many code pairs.
                val count = bytes.first().toInt(16)
                val rest = bytes.drop(1)
                if (rest.size != count * 2) return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
                rest.chunked(2)
            } else {
                // Pre-CAN protocols: three pairs per frame, padded with 0000.
                bytes.chunked(2).filterNot { it == listOf("00", "00") }
            }
            for (pair in pairs) codes += decodePair(pair[0].toInt(16), pair[1].toInt(16))
        }
        return Mode03Result.Codes(codes.distinct())
    }

    /**
     * ISO 15765-2 (ISO-TP) multi-frame reply, as the ELM327 prints it with headers off: a 3-hex-digit
     * BYTE COUNT line, then frames "0:", "1:", … whose data runs on without the `43` prefix. A car with
     * three or more stored codes answers this way. Reassembled in frame order and cut to the count;
     * null when [lines] are not that shape (a missing or out-of-order frame, or too few bytes, makes
     * the caller's strict checks fail — never a partial list).
     */
    private fun isoTpMessage(lines: List<String>): String? {
        if (lines.size < 2 || !BYTE_COUNT.matches(lines.first())) return null
        val frames = lines.drop(1)
        if (frames.any { !FRAME.matches(it) }) return null
        val indices = frames.map { it.substringBefore(':').toInt(16) }
        if (indices != indices.indices.map { it % 16 }) return null
        val count = lines.first().toInt(16)
        val data = frames.joinToString("") { it.substringAfter(':') }
        if (data.length < count * 2) return null
        return data.take(count * 2)
    }

    private val BYTE_COUNT = Regex("[0-9A-F]{3}")
    private val FRAME = Regex("[0-9A-F]:[0-9A-F]+")

    /** Two bytes → `[PCBU][0-3][0-F]{3}` (SAE J2012 bit layout). */
    fun decodePair(a: Int, b: Int): TroubleCode {
        val system = "PCBU"[(a shr 6) and 0x3]
        val digit = (a shr 4) and 0x3
        val third = (a and 0x0F).toString(16).uppercase()
        return TroubleCode("$system$digit$third${"%02X".format(b)}")
    }

    private const val HEX = "0123456789ABCDEF"
}

/**
 * ACR-O1: stored trouble codes from an OBD-II adapter, READ-ONLY. [readDiagnostics] never touches
 * the adapter — the analytics UI state reads it synchronously — it serves the last reading;
 * [refresh] does the Bluetooth I/O and must be called off the main thread. With no adapter
 * configured it answers exactly what [fallback] (the platform source) answers, so a build without
 * an adapter behaves as it always did.
 */
class Obd2DiagnosticsSource(
    private val adapters: ObdTransportFactory,
    private val fallback: DiagnosticsSource,
    private val clock: () -> Instant = { Instant.now() },
) : DiagnosticsSource {

    @Volatile private var last: DiagnosticsReading? = null

    override fun readDiagnostics(): DiagnosticsReading = last ?: fallback.readDiagnostics()

    /** Reads the stored codes now (blocking I/O). Returns and keeps the new reading. */
    fun refresh(): DiagnosticsReading {
        val reading = readNow()
        last = reading
        return reading
    }

    /** Forget the last reading (the driver removed the adapter); the fallback answers again. */
    fun forget() {
        last = null
    }

    private fun readNow(): DiagnosticsReading {
        val transport = try {
            adapters.open() ?: return fallback.readDiagnostics()
        } catch (e: SecurityException) {
            return DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_PERMISSION_NEEDED)
        } catch (e: Exception) {
            return DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE)
        }
        return try {
            PolicedObdTransport(transport).use { obd ->
                for (command in ObdCommandPolicy.SETUP) {
                    if (obd.send(command).contains('?')) {
                        return DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
                    }
                }
                when (val decoded = Mode03Decoder.decode(obd.send(ObdCommandPolicy.READ_STORED_CODES))) {
                    is Mode03Result.Codes -> DiagnosticsReading.Codes(decoded.codes, VehicleDataOrigin.OBD_ADAPTER, clock())
                    is Mode03Result.Unreadable -> DiagnosticsReading.NotAvailable(decoded.reason)
                }
            }
        } catch (e: SecurityException) {
            DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_PERMISSION_NEEDED)
        } catch (e: com.aurocopilot.domain.analytics.ObdCommandRefusedException) {
            // A POLICY refusal is a structural defect in this source's own command list, not an
            // unreachable adapter — it must be loud, never relabelled as a connection problem.
            throw e
        } catch (e: Exception) {
            DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE)
        }
    }
}
```

### `aaos-shell/src/main/kotlin/com/aurocopilot/aaos/ObdBluetooth.kt` (lines 13-75)

```kotlin
/**
 * ACR-O1 (ADR-091): the shell's Bluetooth half of the OBD-II seam — an RFCOMM (Serial Port Profile)
 * socket to an ELM327-class adapter the driver PAIRED in the car's own settings. No scanning (so no
 * BLUETOOTH_SCAN), no network; every command is checked against `ObdCommandPolicy` (read-only modes
 * 01–03 and AT setup only) here AND by `PolicedObdTransport` in the source.
 */
internal class BluetoothObdTransport private constructor(private val socket: BluetoothSocket) : ObdTransport {

    private val input = socket.inputStream
    private val output = socket.outputStream

    /** Writes the command and reads until the adapter's `>` prompt, or fails after [REPLY_TIMEOUT_MS]. */
    override fun send(command: String): String {
        // Defence in depth (guardian, ADR-091): the raw transport refuses anything outside the
        // read-only policy too, so no caller can reach the adapter with mode 04+.
        com.aurocopilot.domain.analytics.ObdCommandPolicy.requireAllowed(command)
        output.write((command + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
        val reply = StringBuilder()
        val deadline = System.nanoTime() + REPLY_TIMEOUT_MS * 1_000_000
        while (true) {
            if (input.available() > 0) {
                val byte = input.read()
                if (byte < 0) throw IOException("the adapter closed the connection")
                if (byte == '>'.code) return reply.toString()
                reply.append(byte.toChar())
            } else {
                if (System.nanoTime() > deadline) throw IOException("the adapter did not answer in time")
                Thread.sleep(POLL_MS)
            }
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        /** The Serial Port Profile service class every ELM327 Bluetooth adapter answers on. */
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        /** A protocol search on first contact can take several seconds; no reply after this is a failure. */
        private const val REPLY_TIMEOUT_MS = 10_000L
        private const val POLL_MS = 20L

        /** Connects to the paired adapter at [address] (blocking). Throws SecurityException without BLUETOOTH_CONNECT. */
        fun open(context: Context, address: String): BluetoothObdTransport {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw IOException("this head unit offers no Bluetooth adapter")
            // Checked explicitly so a revoked permission is the stated OBD_PERMISSION_NEEDED reason
            // (the source maps SecurityException to it), never an opaque platform failure.
            if (!hasBluetoothConnect(context)) throw SecurityException("BLUETOOTH_CONNECT is not granted")
            val socket = adapter.getRemoteDevice(address).createRfcommSocketToServiceRecord(SPP)
            try {
                socket.connect()
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw e
            }
            return BluetoothObdTransport(socket)
        }
    }
}
```

### `aaos-shell/src/main/kotlin/com/aurocopilot/aaos/ObdHeadUnit.kt` (lines 1-91)

```kotlin
package com.aurocopilot.aaos

import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.PolicedObdTransport
import com.aurocopilot.vehicleintegration.obd.ObdLink
import com.aurocopilot.vehicleintegration.obd.ObdLinkState
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
import kotlinx.coroutines.delay

/**
 * ADR-100 (ACR-H1): the head unit's permission answer. The OBD-II live adapter's capabilities are
 * gated by the one permission that opens the link, BLUETOOTH_CONNECT (DANGEROUS, API 31+), so
 * `granted` answers exactly that for the OBD ids and "unknown" (null, never granted) for anything
 * else. No platform signature path exists on a head unit.
 */
internal class HeadUnitPermissionState(private val bluetoothConnectHeld: () -> Boolean) : PermissionState {
    private val obdIds: Set<String> = ObdLiveVehicleAdapter.PIDS.map { it.capabilityId }.toSet()

    override fun granted(capabilityId: String): Boolean? =
        if (capabilityId in obdIds) bluetoothConnectHeld() else null

    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
}

/** The RFCOMM transport behind ACR-O1's command policy, as the live adapter's link. */
internal class PolicedObdLink(transport: ObdTransport) : ObdLink {
    private val policed = PolicedObdTransport(transport)

    override fun send(command: String): String = policed.send(command)

    override fun close() = policed.close()
}

/** What the head unit's OBD loop does next. Closed set. */
internal enum class ObdLiveStep { CONNECT, POLL, WAIT }

/**
 * The loop's decision, pure so the JVM tests pin it. Nothing is attempted without a chosen adapter
 * and the permission. A link that discovered nothing (the ignition was off at connect) is
 * rediscovered rather than polled forever with no capabilities.
 */
internal fun obdLiveStep(
    linkState: ObdLinkState,
    discovered: Boolean,
    adapterChosen: Boolean,
    permissionHeld: Boolean,
): ObdLiveStep = when {
    !adapterChosen || !permissionHeld -> ObdLiveStep.WAIT
    linkState == ObdLinkState.CONNECTED && discovered -> ObdLiveStep.POLL
    else -> ObdLiveStep.CONNECT
}

/** One poll per second: the telemetry collector's continuous cadence. */
internal const val OBD_POLL_INTERVAL_MS: Long = 1_000L

/** Between connection attempts, and while waiting for a choice or the permission. */
internal const val OBD_RECONNECT_INTERVAL_MS: Long = 5_000L

/**
 * ADR-100: the head unit's live-data loop, run on the IO dispatcher for the bound graph's life.
 * Every poll is blocking Bluetooth I/O; the adapter's own locks keep reads off it. On cancellation the
 * link is closed, which sets the driving state UNKNOWN (ACR-H1).
 */
internal suspend fun runObdLive(
    obd: ObdLiveVehicleAdapter,
    adapterChosen: () -> Boolean,
    permissionHeld: () -> Boolean,
) {
    try {
        while (true) {
            val step = obdLiveStep(obd.linkState, obd.getCapabilities().isNotEmpty(), adapterChosen(), permissionHeld())
            when (step) {
                ObdLiveStep.POLL -> {
                    obd.poll()
                    delay(OBD_POLL_INTERVAL_MS)
                }
                ObdLiveStep.CONNECT -> {
                    val connected = obd.connect() == ObdLinkState.CONNECTED && obd.getCapabilities().isNotEmpty()
                    if (!connected) delay(OBD_RECONNECT_INTERVAL_MS)
                }
                ObdLiveStep.WAIT -> {
                    if (obd.linkState == ObdLinkState.CONNECTED) obd.disconnect()
                    delay(OBD_RECONNECT_INTERVAL_MS)
                }
            }
        }
    } finally {
        obd.disconnect()
    }
}
```

## A4. AAOS adapter: property catalog, permissions, subscription, driving state

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosPermissions.kt` (lines 1-34)

```kotlin
package com.aurocopilot.vehicleintegration.aaos

import com.aurocopilot.domain.ProtectionLevel

/**
 * ADR-095: the car permissions the catalog's bindings are read under, with the protection level
 * AOSP's car-service manifest declares for each (`packages/services/Car/service/AndroidManifest.xml`,
 * identical on android13-release, android14-release, android15-release and main, checked
 * 2026-10-22). The property → permission pairing is the platform's own PropertyPermissionMapping
 * (the API-35 android.car). Every binding's `protectionLevel` must equal its permission's tier —
 * the catalog refuses to construct otherwise — so the two can never drift apart again.
 */
object AaosPermissions {
    const val CAR_INFO: String = "android.car.permission.CAR_INFO"
    const val CAR_SPEED: String = "android.car.permission.CAR_SPEED"
    const val CAR_ENERGY: String = "android.car.permission.CAR_ENERGY"
    const val CAR_ENERGY_PORTS: String = "android.car.permission.CAR_ENERGY_PORTS"
    const val CAR_POWERTRAIN: String = "android.car.permission.CAR_POWERTRAIN"
    const val CAR_ENGINE_DETAILED: String = "android.car.permission.CAR_ENGINE_DETAILED"
    const val CAR_EXTERIOR_ENVIRONMENT: String = "android.car.permission.CAR_EXTERIOR_ENVIRONMENT"
    const val CONTROL_CAR_CLIMATE: String = "android.car.permission.CONTROL_CAR_CLIMATE"

    /** Each permission's AOSP protection level. */
    val TIER: Map<String, ProtectionLevel> = mapOf(
        CAR_INFO to ProtectionLevel.NORMAL,
        CAR_SPEED to ProtectionLevel.DANGEROUS,
        CAR_ENERGY to ProtectionLevel.DANGEROUS,
        CAR_ENERGY_PORTS to ProtectionLevel.NORMAL,
        CAR_POWERTRAIN to ProtectionLevel.NORMAL,
        CAR_ENGINE_DETAILED to ProtectionLevel.SIGNATURE_PRIVILEGED,
        CAR_EXTERIOR_ENVIRONMENT to ProtectionLevel.NORMAL,
        CONTROL_CAR_CLIMATE to ProtectionLevel.SIGNATURE_PRIVILEGED,
    )
}
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosCapabilityCatalog.kt` (lines 92-130)

524-line file. Shown first: the Binding class.

```kotlin
     * One domain capability ↔ AAOS property binding. [readable]/[writable] mirror the
     * bound property's real access mode (e.g. PERF_VEHICLE_SPEED is read-only).
     *
     * [contextOnly] is ADDITIVE and defaults to `false` (ADR-039 D5's parameter rule):
     * entries inside [bindings] stay tool-registry surface exactly as every pre-rung
     * consumer knows them; entries inside [vendorContextBindings] must carry
     * `contextOnly = true` — a discovered-but-non-catalog property is context, and the
     * invariant is enforced in the catalog `init` so a vendor entry cannot silently lose
     * the flag.
     */
    data class Binding(
        val capabilityId: String,
        val category: String,
        val propertyId: Int,
        val areaId: Int,
        val readable: Boolean,
        val writable: Boolean,
        val protectionLevel: ProtectionLevel,
        val safetyLevel: String,
        val dataType: CapabilityDataType,
        val unit: String?,
        val source: CapabilitySource,
        val contextOnly: Boolean = false,
        /**
         * ADR-095: the platform permission CarService checks to read this property (for an HVAC
         * control, the same permission also governs the write) — from the platform's own
         * PropertyPermissionMapping. The shell derives grants from THIS string; before ADR-095 it
         * was asked about capability ids its permission table never contained and answered
         * "granted" for every capability.
         */
        val readPermission: String,
    ) {
        init {
            require(AaosPermissions.TIER[readPermission] == protectionLevel) {
                "binding $capabilityId: protectionLevel $protectionLevel contradicts the platform tier of " +
                    "$readPermission (${AaosPermissions.TIER[readPermission]})"
            }
        }
    }
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosCapabilityCatalog.kt` (lines 143-360)

Then the DEFAULT catalog's tool-facing and telemetry bindings. Omitted: lines 1-91 and 131-142 (area-id constants, constructor validation, lookup helpers) and 361-524 (the six contextOnly vendor-context bindings HVAC_TEMPERATURE_CURRENT, ENV_OUTSIDE_TEMPERATURE, EV_BATTERY_LEVEL, EV_CHARGE_PORT_CONNECTED, EV_BATTERY_INSTANTANEOUS_CHARGE_RATE, INFO_EV_BATTERY_CAPACITY, tabulated in REVIEW_PACK section 5, and the recorded-not-bound list PARKING_BRAKE_ON, TIRE_PRESSURE, ODOMETER, INFO_MAKE/MODEL/MODEL_YEAR/FUEL_TYPE).

```kotlin
    companion object {

        /**
         * Default binding set for the MVP capability surface that is expressible through
         * CarPropertyManager (HVAC temperature/power/fan + vehicle speed read). Tests
         * inject their own catalogs; the emulator-side truth of which properties the image
         * actually exposes is discovered at runtime via CarPropertyManager.getPropertyList
         * (fail-closed: a catalog entry the vehicle does not report is discovered as
         * supported=false, never assumed).
         */
        val DEFAULT: AaosCapabilityCatalog = AaosCapabilityCatalog(
            listOf(
                Binding(
                    capabilityId = "HVAC_TEMPERATURE_CONTROL",
                    readPermission = AaosPermissions.CONTROL_CAR_CLIMATE,
                    category = "HVAC",
                    propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                    areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                    readable = true,
                    writable = true,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "HVAC_POWER_CONTROL",
                    readPermission = AaosPermissions.CONTROL_CAR_CLIMATE,
                    category = "HVAC",
                    propertyId = VehiclePropertyIds.HVAC_POWER_ON,
                    areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                    readable = true,
                    writable = true,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.BOOLEAN,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "HVAC_FAN_CONTROL",
                    readPermission = AaosPermissions.CONTROL_CAR_CLIMATE,
                    category = "HVAC",
                    propertyId = VehiclePropertyIds.HVAC_FAN_SPEED,
                    areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                    readable = true,
                    writable = true,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "VEHICLE_SPEED",
                    readPermission = AaosPermissions.CAR_SPEED,
                    category = "DRIVING",
                    propertyId = VehiclePropertyIds.PERF_VEHICLE_SPEED,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.FLOAT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                // ---- powertrain reads (Sprint-30 analytics device pass, 2026-10-03) ----
                //
                // Added because the analytics dashboard discovered exactly ONE vehicle-backed
                // metric on the AAOS image — speed — while the same image publishes engine RPM,
                // fuel level, gear selection and ignition state. Discovery is the catalog's
                // whole point (freeze principle 2): a signal the platform knows how to read but
                // has no binding for is indistinguishable from a signal the vehicle lacks.
                // These are READ-ONLY powertrain properties, each at its platform permission tier
                // (ADR-094: ids, types and tiers corrected against the platform's android.car —
                // see VehiclePropertyIds); a binding whose
                // permission the install does not hold is still discovered as supported=false
                // (CarService filters its property list per caller), so adding a binding can
                // never manufacture a reading this vehicle will not give.
                //
                // These are telemetry bindings, NOT tool catalog entries (ADR-008 untouched):
                // the MVP catalog stays frozen at eight tools.
                Binding(
                    capabilityId = "ENGINE_RPM",
                    readPermission = AaosPermissions.CAR_ENGINE_DETAILED,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.ENGINE_RPM,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    // CAR_ENGINE_DETAILED (signature|privileged): a normal install is denied and
                    // the metric is stated as not available to this app.
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // FLOAT (0x11600305). The old "measured INT32" was the gear property: the id
                    // bound here was GEAR_SELECTION's (ADR-094).
                    dataType = CapabilityDataType.FLOAT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "FUEL_LEVEL",
                    readPermission = AaosPermissions.CAR_ENERGY,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.FUEL_LEVEL,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // FLOAT millilitres (0x11600307). The analytics provider turns it into a
                    // percentage only with the vehicle's own INFO_FUEL_CAPACITY (ADR-094).
                    dataType = CapabilityDataType.FLOAT,
                    unit = "mL",
                    source = CapabilitySource.SYSTEM,
                ),
                // ADR-094: the vehicle's own tank size, read-only and static, so a fuel level in mL can
                // be stated as a percentage of the vehicle's own capacity. CAR_INFO (normal).
                Binding(
                    capabilityId = "INFO_FUEL_CAPACITY",
                    readPermission = AaosPermissions.CAR_INFO,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.INFO_FUEL_CAPACITY,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "mL",
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "GEAR_SELECTION",
                    readPermission = AaosPermissions.CAR_POWERTRAIN,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.GEAR_SELECTION,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    // CAR_POWERTRAIN is NORMAL in AOSP's car-service manifest (android13..15, main) —
                    // ADR-094 had it signature|privileged from the mis-read 2026-10-03 note (ADR-095).
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // The VHAL carries the gear as an INTEGER enum code; labelling it belongs
                    // to the presentation layer, which is the only place a code may become a
                    // name (and which must show an unrecognised code as unrecognised).
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "IGNITION_STATE",
                    readPermission = AaosPermissions.CAR_POWERTRAIN,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.IGNITION_STATE,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    // CAR_POWERTRAIN is NORMAL in AOSP's car-service manifest (android13..15, main) —
                    // ADR-094 had it signature|privileged from the mis-read 2026-10-03 note (ADR-095).
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                // Fuel/range/oil rung: the vehicle's own range figure and oil-level classification,
                // read-only telemetry (not tools). The app computes neither.
                Binding(
                    capabilityId = "RANGE_REMAINING",
                    readPermission = AaosPermissions.CAR_ENERGY,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.RANGE_REMAINING,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "m",
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "ENGINE_OIL_LEVEL",
                    readPermission = AaosPermissions.CAR_ENGINE_DETAILED,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.ENGINE_OIL_LEVEL,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                // OBD-UI warnings: the platform's own low-fuel indicator. A WARNING the vehicle
                // raises, read as telemetry — the app applies no threshold of its own to a real
                // car's fuel level. Read-only; not a tool.
                Binding(
                    capabilityId = "FUEL_LEVEL_LOW",
                    readPermission = AaosPermissions.CAR_ENERGY,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.FUEL_LEVEL_LOW,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.BOOLEAN,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
            ),
            // ---- vendor context bindings (ADR-070 ACR-B platform-literal table) ----
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosVehicleAdapter.kt` (lines 260-358)

953-line file. Shown: subscribeToProperty (the property subscription code) and the update-rate constant.

```kotlin
    override fun subscribeToProperty(id: String): Flow<Value> = synchronized(lock) {
        val binding = requireBinding(id, context = "subscribeToProperty")
        subscriptions[binding.capabilityId]?.let { return it.flow }

        requireExposed(binding, context = "subscribeToProperty")?.let {
            throw VehicleAdapterException(it)
        }
        val manager = managerProvider()
        // Seed from a real observation — never from a fabricated default.
        val seed = readValueThroughManager(binding, context = "subscribeToProperty")
        // Device-pass finding (AAOS emulator-5554, 2026-10-03): this flow was a
        // MutableStateFlow, and StateFlow DROPS a write whose value equals the current one.
        // Vehicle properties are change-driven and a CONTINUOUS property at rest re-emits the
        // same number every second, so every one of those real observations was discarded
        // before the analytics collector saw it. The measured consequence was a dashboard
        // whose freshness label froze ("Updated 55 s ago") and a trip that could never end,
        // because the stationary samples its end-detection needs were never delivered.
        // A replay-1 MutableSharedFlow keeps the last-known-good value available to a new
        // collector (the StateFlow guarantee this replaces) WITHOUT conflating equals, so
        // one delivered observation is one emitted sample. Overflow drops the OLDEST
        // buffered sample, the same backpressure posture the previous flow had.
        val flow = MutableSharedFlow<Value>(
            replay = 1,
            extraBufferCapacity = EVENT_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        flow.tryEmit(seed)
        val callback = object : CarPropertyEventCallback {
            override fun onChangeEvent(value: CarPropertyValue<*>) {
                if (value.status != CarPropertyValue.STATUS_AVAILABLE) {
                    // ADR-019 D1: an unavailable/error status rides the dedicated error
                    // stream; the last-known-good value is retained (never fabricated) and
                    // remains queryable via getProperty.
                    emitSubscriptionError(
                        vehicleError(
                            type = ErrorType.VEHICLE_ERROR,
                            detail = "onChangeEvent: property ${binding.propertyId}/" +
                                "${binding.areaId} ('${binding.capabilityId}') reported " +
                                "status ${value.status} (not AVAILABLE) — last-known-good " +
                                "retained",
                            correlationId = null,
                        ),
                    )
                    return
                }
                val domainValue = try {
                    toDomainValue(value.getValue(), binding, context = "onChangeEvent")
                } catch (error: VehicleAdapterException) {
                    // ADR-019 D1: a malformed observation must not poison the last-known
                    // value — the structured failure surfaces on the error stream.
                    emitSubscriptionError(error.error)
                    return
                }
                flow.tryEmit(domainValue)
                _events.tryEmit(
                    VehicleEvent(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        eventId = idGenerator(),
                        propertyId = binding.capabilityId,
                        value = domainValue,
                        correlationId = null,
                        timestamp = clock(),
                    ),
                )
            }

            override fun onErrorEvent(propertyId: Int, areaId: Int) {
                // ADR-019 D1: CarService-reported subscription errors surface on the
                // dedicated error stream; the last-known-good value is retained.
                val capabilityId = capabilityCatalog.bindingForProperty(propertyId)?.capabilityId
                emitSubscriptionError(
                    vehicleError(
                        type = ErrorType.VEHICLE_ERROR,
                        detail = "onErrorEvent: CarService reported an error for property " +
                            "$propertyId/$areaId ('${capabilityId ?: "unmapped propertyId"}') " +
                            "— last-known-good retained",
                        correlationId = null,
                    ),
                )
            }
        }
        val registered = try {
            manager.registerCallback(callback, binding.propertyId, UPDATE_RATE_HZ)
        } catch (error: Exception) {
            throw mapToReadException(error, binding, context = "registerCallback")
        }
        if (!registered) {
            throw VehicleAdapterException(
                vehicleError(
                    type = ErrorType.VEHICLE_ERROR,
                    detail = "registerCallback: CarPropertyManager refused subscription to " +
                        "${binding.propertyId}/${binding.areaId}",
                    correlationId = null,
                ),
            )
        }
        subscriptions[binding.capabilityId] = Subscription(flow, callback)
        return flow
    }
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosVehicleAdapter.kt` (lines 940-953)

```kotlin
        }

    companion object {
        private const val EVENT_BUFFER_CAPACITY = 64

        /**
         * Subscription update rate (Hz). Real semantics: for ON_CHANGE properties the rate
         * is advisory; a fixed conservative rate keeps the call surface identical between
         * the emulator image and the JVM test double. Revisit with real-rate requirements
         * from the Part 25 latency work (OPEN — REQUIRES BENCHMARK).
         */
        private const val UPDATE_RATE_HZ = 1.0f
    }
}
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosUxModeBinding.kt` (lines 155-163)

```kotlin
/**
 * The three-valued conversion (ADR-062): absence is UNKNOWN, never PARKED. `internal` so
 * JVM tests can pin the table directly; it has no consumer outside this module.
 */
internal fun toUxMode(restrictions: CarUxRestrictions?): UxMode = when {
    restrictions == null -> UxMode.UNKNOWN
    restrictions.isRequiresDistractionOptimization() -> UxMode.DRIVING
    else -> UxMode.PARKED
}
```

## A5. Tool catalog and Intent type

### `tooling/src/main/kotlin/com/aurocopilot/tooling/MvpToolCatalog.kt` (lines 1-247)

```kotlin
package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.ParameterSpec
import com.aurocopilot.domain.ParameterType
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.ToolSchema
import com.aurocopilot.domain.ToolVerificationStrategy
import com.aurocopilot.domain.VerificationSemantics
import com.aurocopilot.domain.VehicleZone

/**
 * The MVP Tool Catalog — the eight FROZEN tool instances of contract spec §3.1
 * (Phase 0.3 §8.1), transcribed field-for-field. This is a closed catalog:
 *
 *  - NO lighting entry (`get_lighting_state` / `set_interior_light`) — stays outside the
 *    smallest MVP and must not be added to the live catalog without an explicit scope
 *    decision (spec §3.1).
 *  - NO entry, and none may ever be added, for steering / braking / accelerator / ADAS /
 *    airbag / autonomous-driving / emergency-system / immobilizer control (§8.1 exclusion
 *    list, ADR-008). No tool in this catalog (or any catalog) may carry
 *    [SafetyClassification.SAFETY_CRITICAL].
 *
 * The `min`/`max` argument-range bounds (16–30, 0–7, 0–100) are the spec §3.1 placeholder
 * sanity bounds ("NEW — NAMED HERE", adjustable constants pre-benchmark) — they are NOT the
 * Phase 0.3 §15.3 physical tolerance values, which stay OPEN — EXPERIMENT REQUIRED.
 *
 * For the READ_ONLY entries the spec's `verify: NONE` carries no toleranceClass; the pinned
 * VerificationSemantics shape requires one, so the semantically-unused EXACT_MATCH is
 * carried (spec §3 convention; see [VerificationSemantics]).
 */
object MvpToolCatalog {

    private val ZONE_VALUES: List<String> = VehicleZone.entries.map { it.wire }

    val GET_VEHICLE_CAPABILITIES: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_vehicle_capabilities",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "*",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val GET_VEHICLE_STATE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_vehicle_state",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "*",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val GET_HVAC_STATE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_hvac_state",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "HVAC",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val GET_AUDIO_STATE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_audio_state",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "AUDIO",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val SET_HVAC_TEMPERATURE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_hvac_temperature",
        schema = ToolSchema(
            parameters = mapOf(
                "temperature" to ParameterSpec(
                    type = ParameterType.NUMBER,
                    required = true,
                    enumValues = null,
                    min = 16.0,
                    max = 30.0,
                ),
                "zone" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = false,
                    enumValues = ZONE_VALUES,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "HVAC_TEMPERATURE_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.EVENT_DRIVEN, ToleranceClass.NUMERIC_TOLERANCE),
    )

    val SET_HVAC_POWER: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_hvac_power",
        schema = ToolSchema(
            parameters = mapOf(
                "power" to ParameterSpec(
                    type = ParameterType.BOOLEAN,
                    required = true,
                    enumValues = null,
                    min = null,
                    max = null,
                ),
                "zone" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = false,
                    enumValues = ZONE_VALUES,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "HVAC_POWER_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.EVENT_DRIVEN, ToleranceClass.EXACT_MATCH),
    )

    val SET_FAN_SPEED: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_fan_speed",
        schema = ToolSchema(
            parameters = mapOf(
                "speed" to ParameterSpec(
                    type = ParameterType.NUMBER,
                    required = true,
                    enumValues = null,
                    min = 0.0,
                    max = 7.0,
                ),
                "zone" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = false,
                    enumValues = ZONE_VALUES,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "HVAC_FAN_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.EVENT_DRIVEN, ToleranceClass.EXACT_MATCH),
    )

    val SET_AUDIO_VOLUME: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_audio_volume",
        schema = ToolSchema(
            parameters = mapOf(
                "level" to ParameterSpec(
                    type = ParameterType.NUMBER,
                    required = true,
                    enumValues = null,
                    min = 0.0,
                    max = 100.0,
                ),
            ),
        ),
        capability = "AUDIO_VOLUME_CONTROL",
        safetyClassification = SafetyClassification.INFOTAINMENT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.BOUNDED_POLLING, ToleranceClass.EXACT_MATCH),
    )

    /**
     * ACR-N1 (the accepted ninth tool): the twelve CLOSED analytics query kinds the one
     * read-only tool's `kind` argument may carry. The twelve wire ids are NAME-IDENTICAL
     * with `:agent-analytics`'s `AnalyticsQueryKind` members — the correspondence is pinned
     * by a test THERE (the differential-pin pattern the §7 denyReason mapping uses), because
     * no `:tooling`→`:agent-analytics` edge may exist (it would be a cycle). The list is
     * closed data, like [ZONE_VALUES]: a new member must land here AND there in one record.
     */
    val QUERY_VEHICLE_ANALYTICS_KINDS: List<String> = listOf(
        "VEHICLE_STATUS",
        "CURRENT_SPEED",
        "CURRENT_RPM",
        "LAST_TRIP",
        "AVERAGE_SPEED",
        "EFFICIENCY",
        "DRIVING_SCORE",
        "SCORE_EXPLANATION",
        "TRIP_COMPARISON",
        "DISTANCE_OVER_PERIOD",
        "TREND",
        "VEHICLE_HEALTH",
    )

    /**
     * ACR-N1: the accept-recorded NINTH tool — one READ-ONLY entry whose single required
     * `kind` argument carries one of the twelve already-closed analytics query kinds. It
     * is a GET-property-class read (an analytics roll-up over existing signals/history),
     * never a control surface: no kind sets, turns, unlocks or clears anything (ADR-008),
     * and the wire `denyReason` family it can land in is the generic refusal the L4 badge
     * already renders (ADR-067). Executed through the SAME policy → authorize → observe
     * chain as every other GET — the executor's analytics arm runs only AFTER the policy
     * gate, never beside it.
     */
    val QUERY_VEHICLE_ANALYTICS: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "query_vehicle_analytics",
        schema = ToolSchema(
            parameters = mapOf(
                "kind" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = true,
                    // A new member is a compile-visible data change here AND in
                    // :agent-analytics in the same record — never one side only.
                    enumValues = QUERY_VEHICLE_ANALYTICS_KINDS,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "*",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    /** The catalog, exactly as pinned by spec §3.1 as accepted (9 tools after ACR-N1). */
    val ALL: List<Tool> = listOf(
        GET_VEHICLE_CAPABILITIES,
        GET_VEHICLE_STATE,
        GET_HVAC_STATE,
        GET_AUDIO_STATE,
        SET_HVAC_TEMPERATURE,
        SET_HVAC_POWER,
        SET_FAN_SPEED,
        SET_AUDIO_VOLUME,
        QUERY_VEHICLE_ANALYTICS,
    )
}
```

### `domain/src/main/kotlin/com/aurocopilot/domain/Intent.kt` (lines 1-194)

```kotlin
package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * Pre-coercion slot value, contract spec §1:
 * `EntityValue = String | Number | Boolean` — "whatever ASR/normalization produced", before
 * coercion toward the requested tool's schema. Deliberately narrower than [Value]: there is
 * no null entity (a null `Value` is a post-coercion outcome, not a raw slot).
 */
sealed interface EntityValue {
    data class StringValue(val v: String) : EntityValue
    data class NumberValue(val v: Double) : EntityValue
    data class BooleanValue(val v: Boolean) : EntityValue
}

/** Coercion from a raw slot value toward the post-coercion [Value] space (spec §1). */
fun EntityValue.toValue(): Value = when (this) {
    is EntityValue.StringValue -> Value.StringValue(v)
    is EntityValue.NumberValue -> Value.NumberValue(v)
    is EntityValue.BooleanValue -> Value.BooleanValue(v)
}

/**
 * spec §1 (`Language`, also used by §11's Transcription/SpeechOutput): Part 15's language
 * enum — closed set.
 */
enum class Language {
    EN,
    UR_SCRIPT,
    ROMAN_UR,
    MIXED;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): Language = parseClosedEnum(raw, "Language")
    }
}

/** spec §1: `enum AmbiguityState { UNRESOLVED, RESOLVED, NEEDS_CLARIFICATION }` — closed set. */
enum class AmbiguityState {
    UNRESOLVED,
    RESOLVED,
    NEEDS_CLARIFICATION;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): AmbiguityState = parseClosedEnum(raw, "AmbiguityState")
    }
}

/** spec §1: `enum ResponseMode { CONFIRM_RESULT, SILENT, ASK_CLARIFICATION }` — closed set. */
enum class ResponseMode {
    CONFIRM_RESULT,
    SILENT,
    ASK_CLARIFICATION;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): ResponseMode = parseClosedEnum(raw, "ResponseMode")
    }
}

/**
 * spec §1: `enum IntentState { UNPARSED, PARSED, AMBIGUOUS, RESOLVED, VALID, INVALID,
 * REJECTED }` — "Phase 0.3 §7.2, pinned in order". The listed order is the lifecycle order;
 * the exact transition graph is not drawn anywhere in the spec, so [Intent.transitionTo]
 * enforces forward-only movement through that pinned order (an interpretation — flagged in
 * the Sprint 2 notes): parsing precedes ambiguity/resolution, and VALID / INVALID / REJECTED
 * are terminal. Boundary rule (spec §1): an Intent in any state other than VALID may not be
 * handed to L5 Tool/Action.
 */
enum class IntentState {
    UNPARSED,
    PARSED,
    AMBIGUOUS,
    RESOLVED,
    VALID,
    INVALID,
    REJECTED;

    val isTerminal: Boolean
        get() = this in TERMINAL_STATES

    companion object {
        val TERMINAL_STATES: Set<IntentState> = setOf(VALID, INVALID, REJECTED)

        /** Forward-only transitions through the pinned order (see class KDoc). */
        val LEGAL_TRANSITIONS: Map<IntentState, Set<IntentState>> = mapOf(
            UNPARSED to setOf(PARSED),
            PARSED to setOf(AMBIGUOUS, RESOLVED, VALID, INVALID, REJECTED),
            AMBIGUOUS to setOf(RESOLVED),
            RESOLVED to setOf(VALID, INVALID, REJECTED),
            VALID to emptySet(),
            INVALID to emptySet(),
            REJECTED to emptySet(),
        )

        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): IntentState = parseClosedEnum(raw, "IntentState")
    }
}

/**
 * Intent, contract spec §1 (pins Phase 0.3 §7's conceptual JSON sketch; field names are that
 * sketch's field names, typed — nothing renamed).
 *
 * @property schemaVersion wire-contract version (ADR-015)
 * @property intentId RFC 4122 id
 * @property turnId FK to ConversationTurn (Part 12)
 * @property userRequestId FK to UserRequest (Phase 0.2 Part 3)
 * @property intent e.g. "set_hvac_temperature" — must match a Tool's declared intent name
 * @property target capability-category hint, e.g. "HVAC" — used by the coarse sketch, not
 *   authoritative
 * @property entities raw slot extraction, pre-binding (ADR-016 tagged-union shape)
 * @property arguments slot values coerced toward the requested tool's schema — STILL
 *   UNTRUSTED; the L5 schema validation step is what turns these into a [ToolCall]
 * @property contextRequirements capability/context keys the SLM says it used — advisory;
 *   L6 does not trust this list for authorization
 * @property requestedTool null if no tool matched — see IntentState.REJECTED
 * @property confidence model self-reported, [0.0, 1.0] — advisory only, never a policy input
 * @property rawUtterance for audit/debug
 * @property state advanced only through [transitionTo]
 */
data class Intent(
    val schemaVersion: Int,
    val intentId: UUID,
    val turnId: UUID,
    val userRequestId: UUID,
    val intent: String,
    val target: String,
    val entities: Map<String, EntityValue>,
    val arguments: Map<String, Value>,
    val contextRequirements: List<String>,
    val requestedTool: String?,
    val confidence: Float,
    val ambiguityState: AmbiguityState,
    val responseMode: ResponseMode,
    val rawUtterance: String,
    val language: Language,
    val state: IntentState,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(intent.isNotBlank()) { "Intent.intent must not be blank" }
        require(rawUtterance.isNotBlank()) { "Intent.rawUtterance must not be blank" }
        require(confidence in 0.0f..1.0f) {
            "Intent.confidence must be in [0.0, 1.0] (contract spec §1), was: $confidence"
        }
    }

    /**
     * Forward-only state transition through the pinned IntentState order (see [IntentState]).
     * Any transition outside the graph is REJECTED (thrown) — never coerced onto a default
     * state (spec §0 closed-set discipline applied to the lifecycle).
     */
    fun transitionTo(newState: IntentState): Intent {
        val legalTargets = IntentState.LEGAL_TRANSITIONS[state]
            ?: throw IllegalStateException(
                "No outgoing transitions from terminal intent state $state (spec §1 pinned order)"
            )
        check(newState in legalTargets) {
            "Illegal intent transition $state -> $newState (spec §1 pinned order); " +
                "legal targets: $legalTargets"
        }
        return copy(state = newState)
    }
}

/**
 * Zone scoping for the catalog's optional `zone` parameter (contract spec §3.1:
 * `zone: enum(VehicleZone, optional)`).
 *
 * Member values pinned by ADR-018 D1: the closed set { DRIVER, FRONT_PASSENGER, ALL },
 * closed-enum parsed (unknown values rejected, never coerced — spec §0). Adding a zone
 * (e.g. rear zones once AAOS areaIds are mapped in Sprint 3) is a contract-spec revision
 * with its own ACR, never a silent enum extension.
 */
enum class VehicleZone(val wire: String) {
    DRIVER("DRIVER"),
    FRONT_PASSENGER("FRONT_PASSENGER"),
    ALL("ALL");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): VehicleZone =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown VehicleZone '$raw' — closed set, refusing to coerce"
                )
    }
}
```

## A6. Driving score

### `domain-analytics/src/main/kotlin/com/aurocopilot/domain/analytics/AnalyticsEngine.kt` (lines 1-127)

```kotlin
package com.aurocopilot.domain.analytics

import java.time.Duration

/**
 * Deterministic analytics engine (post-Sprint-27 extension rung): every derived number the
 * platform reports is computed HERE — pure Kotlin, no side effects, no model calls. The SLM
 * may afterwards EXPLAIN a number; it may never produce one.
 *
 * Implementations are pure functions of their inputs; the repository persists whatever the
 * engine returns, and the UI formats it.
 */
interface AnalyticsEngine {

    /**
     * Derived metrics for the current moment: trip progress, idle time, event counts, speed
     * consistency, consumption/efficiency when the vehicle exposes the needed signals, and
     * the latest driving score. Metrics whose inputs are missing come back UNAVAILABLE with
     * a reason — never as a zero.
     */
    fun computeDerivedMetrics(
        snapshot: TelemetrySnapshot,
        history: Map<String, List<MetricValue.Success>>,
        currentTrip: TripSummary?,
    ): List<DerivedMetric>

    /**
     * Finalize a completed trip from its speed samples: distance (trapezoidal integration),
     * duration, average/maximum speed, idle seconds, hard acceleration/braking events, speed
     * consistency, consumption/efficiency where signals exist — then attach [scoreTrip]'s
     * driving score. [trip] must carry a non-null [TripSummary.endTime].
     */
    fun finalizeTrip(
        trip: TripSummary,
        history: Map<String, List<MetricValue.Success>>,
    ): TripSummary

    /** The explainable driving score for a finalized (or in-progress) trip. */
    fun scoreTrip(
        trip: TripSummary,
        history: Map<String, List<MetricValue.Success>>,
    ): DrivingScore
}

/** Vehicle type — selects which consumption formula applies. Closed set. */
enum class VehicleType {
    ICE,        // internal combustion: L/100km
    BEV,        // battery electric: Wh/km
    UNKNOWN,    // no formula selected; efficiency stays unavailable
}

/**
 * Fixed component weights for [DrivingScore]. The sum must be 1.0 so a score computed from a
 * subset of components can be renormalized by the AVAILABLE weights and still be comparable
 * to a full-coverage score; [DrivingScore.coverage] records how much of the weight had data.
 */
data class ScoreWeights(
    val smoothAcceleration: Double = 0.25,
    val brakingBehavior: Double = 0.25,
    val speedConsistency: Double = 0.20,
    val idleTime: Double = 0.15,
    val efficiency: Double = 0.15,
) {
    init {
        val sum = smoothAcceleration + brakingBehavior + speedConsistency + idleTime + efficiency
        require(kotlin.math.abs(sum - 1.0) < 1e-9) {
            "ScoreWeights must sum to 1.0, was: $sum — a renormalized score is only " +
                "comparable when the weights are a partition"
        }
    }

    /** Weight map keyed by [ScoreComponentIds]. */
    fun asMap(): Map<String, Double> = mapOf(
        ScoreComponentIds.SMOOTH_ACCELERATION to smoothAcceleration,
        ScoreComponentIds.BRAKING_BEHAVIOR to brakingBehavior,
        ScoreComponentIds.SPEED_CONSISTENCY to speedConsistency,
        ScoreComponentIds.IDLE_TIME to idleTime,
        ScoreComponentIds.EFFICIENCY to efficiency,
    )
}

/** Stable component ids used by scores, queries and UI breakdowns. */
object ScoreComponentIds {
    const val SMOOTH_ACCELERATION: String = "smooth_acceleration"
    const val BRAKING_BEHAVIOR: String = "braking_behavior"
    const val SPEED_CONSISTENCY: String = "speed_consistency"
    const val IDLE_TIME: String = "idle_time"
    const val EFFICIENCY: String = "efficiency"
}

/**
 * Engine tuning — thresholds and references that make the formulas explicit and testable.
 * Units are SI (m/s, m/s², seconds) because the vehicle layer reports SI; display conversion
 * is the presentation layer's job (m/s→km/h named in its tests).
 */
data class AnalyticsEngineConfig(
    /** Acceleration at or above this (m/s²) counts as a hard acceleration event. */
    val hardAccelerationThresholdMps2: Double = 2.5,
    /** Deceleration at or below this (m/s²) counts as a hard braking event. */
    val hardBrakingThresholdMps2: Double = -2.5,
    /** Minimum spacing between two counted events of the same kind. */
    val eventDebounce: Duration = Duration.ofSeconds(2),
    /** At or below this speed (m/s) the vehicle counts as stationary (idle) within a trip. */
    val idleSpeedMps: Double = 0.3,
    /** Sample gaps longer than this are ignored in distance/idle/event integration. */
    val maxSampleGap: Duration = Duration.ofSeconds(10),
    /** Trips shorter than this (or below [minTripDistanceKm]) get no acceleration/braking score. */
    val minScorableTripDuration: Duration = Duration.ofSeconds(60),
    /** Minimum trip distance used for efficiency computation. */
    val minTripDistanceKm: Double = 0.05,
    /** Speed-consistency target: coefficient of variation at which the component scores 50. */
    val speedConsistencyTargetCv: Double = 0.35,
    /** Minimum consumption samples for an efficiency number. */
    val minEfficiencySamples: Int = 5,
    /** Score component weights. */
    val scoreWeights: ScoreWeights = ScoreWeights(),
    /** ICE efficiency reference (L/100km) — the value the efficiency component scores 100 at. */
    val referenceFuelConsumptionLPer100Km: Double? = null,
    /** BEV efficiency reference (Wh/km) — the value the efficiency component scores 100 at. */
    val referenceEnergyConsumptionWhPerKm: Double? = null,
    /** Vehicle type for consumption formula selection. */
    val vehicleType: VehicleType = VehicleType.UNKNOWN,
    /** Metric read as the instantaneous fuel rate (L/h) when the vehicle exposes one. */
    val fuelRateMetricId: String = "ENGINE_FUEL_RATE",
    /** Metric read as battery power (kW) when the vehicle exposes one. */
    val batteryPowerMetricId: String = "HV_BATTERY_POWER_KW",
)
```

### `vehicle-integration-analytics/src/main/kotlin/com/aurocopilot/vehicleintegration/analytics/DeterministicAnalyticsEngine.kt` (lines 216-352)

751-line file. Shown: scoreTrip, the trip math (distance, idle, hard events, speed consistency) and the score components. Omitted: 1-215 (computeDerivedMetrics, finalizeTrip), 353-448 (fuel/energy consumption and rolling efficiency; formulas quoted in REVIEW_PACK section 6), 627-751 (helpers).

```kotlin
    override fun scoreTrip(
        trip: TripSummary,
        history: Map<String, List<MetricValue.Success>>,
    ): DrivingScore {
        val weights = config.scoreWeights.asMap()
        val durationSeconds = trip.durationSeconds ?: 0L
        val scorable = durationSeconds >= config.minScorableTripDuration.seconds

        val components = listOf(
            eventRateComponent(
                id = ScoreComponentIds.SMOOTH_ACCELERATION,
                label = "Smooth acceleration",
                weight = weights.getValue(ScoreComponentIds.SMOOTH_ACCELERATION),
                events = trip.hardAccelerationEvents,
                scorable = scorable,
                durationSeconds = durationSeconds,
                eventName = "hard acceleration",
            ),
            eventRateComponent(
                id = ScoreComponentIds.BRAKING_BEHAVIOR,
                label = "Braking behavior",
                weight = weights.getValue(ScoreComponentIds.BRAKING_BEHAVIOR),
                events = trip.hardBrakingEvents,
                scorable = scorable,
                durationSeconds = durationSeconds,
                eventName = "hard braking",
            ),
            speedConsistencyComponent(
                weight = weights.getValue(ScoreComponentIds.SPEED_CONSISTENCY),
                consistency = trip.speedConsistency,
            ),
            idleTimeComponent(
                weight = weights.getValue(ScoreComponentIds.IDLE_TIME),
                idleSeconds = trip.idleSeconds,
                durationSeconds = durationSeconds,
            ),
            efficiencyComponent(
                weight = weights.getValue(ScoreComponentIds.EFFICIENCY),
                trip = trip,
            ),
        )

        val available = components.filter { it.available }
        val coverage = available.sumOf { it.weight }
        val overall = if (available.isEmpty()) {
            null
        } else {
            available.sumOf { it.score!! * it.weight } / coverage
        }
        return DrivingScore(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            overall = overall,
            components = components,
            coverage = coverage,
            unavailableReason = if (overall == null) {
                "no scoreable component had data — " +
                    components.joinToString("; ") { "${it.id}: ${it.unavailableReason}" }
            } else null,
        )
    }

    // ------------------------------------------------------------------ trip math

    /**
     * Distance in metres: trapezoidal integration over consecutive samples,
     * Σ (v₁ + v₂) / 2 × Δt. Gaps longer than [AnalyticsEngineConfig.maxSampleGap] are skipped
     * (a sparse or interrupted stream must not be integrated as if the vehicle moved
     * uniformly). Samples must be sorted ascending by timestamp.
     */
    private fun integrateDistanceMeters(samples: List<SpeedSample>): Double {
        var metres = 0.0
        forEachGap(samples) { previous, current, seconds ->
            metres += (previous.value + current.value) / 2.0 * seconds
        }
        return metres
    }

    /** Seconds spent stationary (both endpoints ≤ [AnalyticsEngineConfig.idleSpeedMps]). */
    private fun stationarySeconds(samples: List<SpeedSample>): Double {
        var seconds = 0.0
        forEachGap(samples) { previous, current, dt ->
            if (previous.value <= config.idleSpeedMps && current.value <= config.idleSpeedMps) {
                seconds += dt
            }
        }
        return seconds
    }

    /**
     * Hard acceleration / braking events: for every gap, acceleration = Δv / Δt (m/s²);
     * a sample at or above [AnalyticsEngineConfig.hardAccelerationThresholdMps2] counts as
     * hard acceleration, at or below [AnalyticsEngineConfig.hardBrakingThresholdMps2] as
     * hard braking. Same-kind events closer than [AnalyticsEngineConfig.eventDebounce] count
     * once (one manoeuvre, not a burst of samples).
     */
    private fun countEvents(samples: List<SpeedSample>): Pair<Int, Int> {
        var accelerations = 0
        var brakings = 0
        var lastAccelerationAt: Instant? = null
        var lastBrakingAt: Instant? = null
        forEachGap(samples) { previous, current, dt ->
            if (dt <= 0.0) return@forEachGap
            val acceleration = (current.value - previous.value) / dt
            if (acceleration >= config.hardAccelerationThresholdMps2) {
                val last = lastAccelerationAt
                if (last == null || Duration.between(last, current.timestamp) >= config.eventDebounce) {
                    accelerations++
                    lastAccelerationAt = current.timestamp
                }
            } else if (acceleration <= config.hardBrakingThresholdMps2) {
                val last = lastBrakingAt
                if (last == null || Duration.between(last, current.timestamp) >= config.eventDebounce) {
                    brakings++
                    lastBrakingAt = current.timestamp
                }
            }
        }
        return accelerations to brakings
    }

    /**
     * Speed consistency, 0–100 (higher is steadier): coefficient of variation
     * cv = σ/μ over MOVING samples (> [AnalyticsEngineConfig.idleSpeedMps]); the score is
     * 100 − (cv / [AnalyticsEngineConfig.speedConsistencyTargetCv]) × 50, clamped — cv = 0
     * scores 100, cv = target scores 50, cv ≥ 2 × target scores 0. Null below 3 moving
     * samples (not enough signal to state a number).
     */
    private fun speedConsistency(samples: List<SpeedSample>): Double? {
        val moving = samples.filter { it.value > config.idleSpeedMps }
        if (moving.size < 3) return null
        val mean = moving.map { it.value }.average()
        if (mean <= 0.0 || config.speedConsistencyTargetCv <= 0.0) return null
        val variance = moving.sumOf { (it.value - mean) * (it.value - mean) } / moving.size
        val cv = sqrt(variance) / mean
        return (100.0 - (cv / config.speedConsistencyTargetCv) * 50.0).coerceIn(0.0, 100.0)
    }

```

### `vehicle-integration-analytics/src/main/kotlin/com/aurocopilot/vehicleintegration/analytics/DeterministicAnalyticsEngine.kt` (lines 449-626)

```kotlin
    // ------------------------------------------------------------------ score components

    /**
     * Event-rate component: 100 − 25 × (events/hour), clamped to [0, 100]. 0 events → 100;
     * 4 events/hour → 0. Trips shorter than the scoring floor yield UNAVAILABLE rather than
     * an extreme rate extrapolated from a minute of driving.
     */
    private fun eventRateComponent(
        id: String,
        label: String,
        weight: Double,
        events: Int?,
        scorable: Boolean,
        durationSeconds: Long,
        eventName: String,
    ): DrivingScoreComponent {
        val formula = "100 − 25 × $eventName events/hour, clamped to [0, 100]"
        if (!scorable || events == null || durationSeconds <= 0) {
            return DrivingScoreComponent(
                id = id,
                label = label,
                weight = weight,
                score = null,
                available = false,
                unavailableReason = UnavailableReasons.TRIP_TOO_SHORT,
                formula = formula,
                detail = null,
            )
        }
        val hours = durationSeconds / 3600.0
        val rate = events / hours
        return DrivingScoreComponent(
            id = id,
            label = label,
            weight = weight,
            score = (100.0 - rate * 25.0).coerceIn(0.0, 100.0),
            available = true,
            unavailableReason = null,
            formula = formula,
            detail = String.format(
                Locale.ROOT,
                "%d %s event%s (%.1f/h)",
                events,
                eventName,
                if (events == 1) "" else "s",
                rate,
            ),
        )
    }

    /** Consistency component: the already-computed 0–100 consistency score. */
    private fun speedConsistencyComponent(
        weight: Double,
        consistency: Double?,
    ): DrivingScoreComponent = DrivingScoreComponent(
        id = ScoreComponentIds.SPEED_CONSISTENCY,
        label = "Speed consistency",
        weight = weight,
        score = consistency,
        available = consistency != null,
        unavailableReason = if (consistency == null) UnavailableReasons.INSUFFICIENT_SAMPLES else null,
        formula = "100 − (speed CV / target CV) × 50, clamped to [0, 100]",
        detail = consistency?.let { String.format(Locale.ROOT, "consistency %.0f/100", it) },
    )

    /**
     * Idle component: 100 − 200 × idle ratio, clamped — no idling scores 100, idling half
     * the trip scores 0.
     */
    private fun idleTimeComponent(
        weight: Double,
        idleSeconds: Long?,
        durationSeconds: Long,
    ): DrivingScoreComponent {
        val formula = "100 − 200 × (idle seconds / trip seconds), clamped to [0, 100]"
        if (idleSeconds == null || durationSeconds <= 0) {
            return DrivingScoreComponent(
                id = ScoreComponentIds.IDLE_TIME,
                label = "Idle time",
                weight = weight,
                score = null,
                available = false,
                unavailableReason = UnavailableReasons.INSUFFICIENT_SAMPLES,
                formula = formula,
                detail = null,
            )
        }
        val ratio = idleSeconds.toDouble() / durationSeconds
        return DrivingScoreComponent(
            id = ScoreComponentIds.IDLE_TIME,
            label = "Idle time",
            weight = weight,
            score = (100.0 - ratio * 200.0).coerceIn(0.0, 100.0),
            available = true,
            unavailableReason = null,
            formula = formula,
            detail = String.format(
                Locale.ROOT,
                "%d s idling (%.0f%% of trip)",
                idleSeconds,
                ratio * 100.0,
            ),
        )
    }

    /**
     * Efficiency component: 100 × (reference consumption / actual consumption), clamped to
     * [0, 100] — at the reference the component scores 100. It is UNAVAILABLE (never 0)
     * when the vehicle exposes no consumption signal, or when no reference is configured:
     * a reference is a per-vehicle constant and must be supplied, not invented.
     */
    private fun efficiencyComponent(
        weight: Double,
        trip: TripSummary,
    ): DrivingScoreComponent {
        val fuel = trip.fuelConsumptionLPer100Km
        val energy = trip.energyConsumptionWhPerKm
        val referenceFuel = config.referenceFuelConsumptionLPer100Km
        val referenceEnergy = config.referenceEnergyConsumptionWhPerKm
        val formula = "100 × (reference consumption / actual consumption), clamped to [0, 100]"
        return when {
            fuel != null && fuel > 0.0 && referenceFuel != null && referenceFuel > 0.0 ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = (100.0 * referenceFuel / fuel).coerceIn(0.0, 100.0),
                    available = true,
                    unavailableReason = null,
                    formula = formula,
                    detail = String.format(
                        Locale.ROOT,
                        "%.1f L/100km vs reference %.1f L/100km",
                        fuel,
                        referenceFuel,
                    ),
                )
            energy != null && energy > 0.0 && referenceEnergy != null && referenceEnergy > 0.0 ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = (100.0 * referenceEnergy / energy).coerceIn(0.0, 100.0),
                    available = true,
                    unavailableReason = null,
                    formula = formula,
                    detail = String.format(
                        Locale.ROOT,
                        "%.0f Wh/km vs reference %.0f Wh/km",
                        energy,
                        referenceEnergy,
                    ),
                )
            fuel != null || energy != null ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = null,
                    available = false,
                    unavailableReason = UnavailableReasons.NO_EFFICIENCY_REFERENCE,
                    formula = formula,
                    detail = null,
                )
            else ->
                DrivingScoreComponent(
                    id = ScoreComponentIds.EFFICIENCY,
                    label = "Efficiency",
                    weight = weight,
                    score = null,
                    available = false,
                    unavailableReason = UnavailableReasons.NO_CONSUMPTION_SOURCE,
                    formula = formula,
                    detail = null,
                )
        }
    }

```

## A7. Telemetry / trip persistence model

### `domain-analytics/src/main/kotlin/com/aurocopilot/domain/analytics/VehicleRepository.kt` (lines 1-170)

```kotlin
package com.aurocopilot.domain.analytics

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * Time-series store and trip detector for vehicle metrics (post-Sprint-27 extension rung).
 * Pure Kotlin, no Android dependencies — implemented in `:vehicle-integration-analytics`
 * and consumed by the UI state, the agent queries, and the composition root.
 *
 * Responsibilities:
 *  - bounded per-metric history (retention by age AND count);
 *  - aggregates (min/max/avg/count) over closed windows;
 *  - trip detection from MOVEMENT (this platform exposes no ignition signal): a trip starts
 *    on the first sample above [VehicleRepositoryConfig.startSpeedMps] and ends after a
 *    sustained stop of [VehicleRepositoryConfig.endHoldDuration]; finalization delegates to
 *    the [AnalyticsEngine];
 *  - completed-trip history, optionally persisted through a [TripHistoryStore].
 *
 * Fail-closed posture: an unknown metric reads back as "no data" (null / empty), a failed
 * read is recorded as an error entry and never blocks successful metrics, and a corrupt
 * persisted trip file is DISCLOSED through [getTripHistoryProblem] rather than silently
 * presented as an empty history.
 */
interface VehicleRepository {

    /** Record one snapshot; callers may record single-metric snapshots as values arrive. */
    fun recordSnapshot(snapshot: TelemetrySnapshot)

    /** Latest successful value for a metric, or null when nothing was recorded. */
    fun getLatest(metricId: String): MetricValue.Success?

    /** Most recently published reading for a metric (success, unavailable, or error). */
    fun getLatestOrError(metricId: String): MetricValue?

    /** Successful history entries in [start, end], newest first, capped at [limit]. */
    fun getHistory(
        metricId: String,
        start: Instant,
        end: Instant = Instant.now(),
        limit: Int = Int.MAX_VALUE,
    ): List<MetricValue.Success>

    /** Aggregates over numeric history in [start, end]; null when no numeric data exists. */
    fun getAggregates(
        metricId: String,
        start: Instant,
        end: Instant = Instant.now(),
    ): MetricAggregates?

    /** Recorded read failures for a metric in [start, end]. */
    fun getErrors(
        metricId: String,
        start: Instant,
        end: Instant = Instant.now(),
    ): List<MetricValue.Error>

    /** Completed and in-progress trips whose [TripSummary.startTime] falls in the window. */
    fun getTrips(start: Instant, end: Instant = Instant.now()): List<TripSummary>

    /** A specific trip by id, or null. */
    fun getTrip(tripId: UUID): TripSummary?

    /** The in-progress trip, if a movement-defined trip is open. */
    fun getCurrentTrip(): TripSummary?

    /**
     * ADR-089 retention: removes completed trips that ended before [cutoff] and returns how many.
     * No default body on purpose — a repository that silently kept everything would turn the
     * driver's retention choice into a promise nothing keeps.
     */
    fun removeTripsEndedBefore(cutoff: Instant): Int

    /** ADR-089: removes every completed trip (the driver's erase); returns how many. */
    fun removeAllTrips(): Int

    /**
     * Non-null when the persisted trip history could not be read at startup. The history
     * then starts empty and the next save replaces the unreadable file — the problem is
     * stated, never silent.
     */
    fun getTripHistoryProblem(): String?

    /**
     * The closed kind of [getTripHistoryProblem], for the screen to localise (the string stays the
     * diagnostic detail). Default null keeps existing implementations source-compatible.
     */
    fun getTripHistoryProblemKind(): TripHistoryProblem? = null

    /** Live successful updates for one metric (no replay beyond the latest value). */
    fun observeLatest(metricId: String): Flow<MetricValue.Success>

    /**
     * Live readings for a set of metrics as one filtered map — a SINGLE upstream flow so the
     * UI collects once and does not fan out one collector per metric. Carries
     * [MetricValue.Unavailable] readings for derived metrics that could not be computed, so
     * the UI can state "unavailable" rather than omit or zero them.
     */
    fun observeLatestMetrics(metricIds: Set<String>): Flow<Map<String, MetricValue>>

    /** Trip updates: started, updated in progress, completed (completed last). */
    fun observeTrips(): Flow<TripSummary>

    /** Release resources (flows, in-memory state). Persisted trips stay on disk. */
    fun close()
}

/** Repository tuning — injected at construction for testability and rung selection. */
data class VehicleRepositoryConfig(
    /** Maximum history retention per metric. */
    val maxHistoryDuration: Duration = Duration.ofHours(24),
    /** Maximum data points retained per metric. */
    val maxDataPointsPerMetric: Int = 10_000,
    /** Window used for the rolling aggregates the UI refreshes on a timer. */
    val aggregationWindow: Duration = Duration.ofMinutes(5),
    /** Trips shorter than this are discarded. */
    val minTripDuration: Duration = Duration.ofSeconds(30),
    /** Metric read for trip detection (the movement signal). */
    val speedMetricId: String = MetricIds.VEHICLE_SPEED,
    /** Completed trips retained (oldest dropped first). */
    val maxStoredTrips: Int = 200,
    /** A trip still open after this long is force-finalized (bounds runaway trips). */
    val maxTripDuration: Duration = Duration.ofHours(2),
    /** A trip ends after the vehicle stays below [startSpeedMps] this long. */
    val endHoldDuration: Duration = Duration.ofSeconds(60),
    /** Movement threshold: the speed above which the vehicle counts as moving (m/s). */
    val startSpeedMps: Double = 0.3,
    /** Distance/idle integration ignores sample gaps longer than this (sparse sampling). */
    val maxSampleGap: Duration = Duration.ofSeconds(10),
    /** Vehicle scope recorded on trips this repository creates. */
    val vehicleScope: String = "default_vehicle",
)

/**
 * Trip-history persistence seam. Implementations must be fail-closed on read: an unreadable
 * payload is reported through [TripHistoryLoadResult.problem] with whatever trips WERE
 * recoverable (possibly none), never silently decoded into plausible-looking trips.
 */
interface TripHistoryStore {

    /** Load persisted completed trips, oldest first, plus a problem statement if any. */
    fun load(): TripHistoryLoadResult

    /** Replace the persisted history with [trips] (completed trips only, oldest first). */
    fun save(trips: List<TripSummary>)
}

/** Result of [TripHistoryStore.load]; [problem] is null on a clean (or first-run) load. */
data class TripHistoryLoadResult(
    val trips: List<TripSummary>,
    val problem: String?,
    val kind: TripHistoryProblem? = problem?.let { TripHistoryProblem.UNREADABLE },
)

/** Why the trip history is not fully healthy — closed, localised by the UI. */
enum class TripHistoryProblem {
    /** The file could not be read at all; the original is kept as a backup before the next save. */
    UNREADABLE,

    /** The file is from a format version this build does not read; it is kept as a backup. */
    UNSUPPORTED_VERSION,

    /** Some trip entries were unreadable and skipped; the rest were recovered. */
    ENTRIES_SKIPPED,

    /** A completed trip could not be written to the file. */
    SAVE_FAILED,
}
```

### `domain-analytics/src/main/kotlin/com/aurocopilot/domain/analytics/DataRetention.kt` (lines 1-68)

```kotlin
package com.aurocopilot.domain.analytics

import java.time.Duration
import java.time.Instant

/**
 * Data retention (profiles-activity-retention rung, ADR-089): how long this device keeps what it
 * records, and the pure rule that decides what a sweep removes.
 *
 * Everything this app records stays on the device (no cloud, no sync — the offline guarantee), so
 * retention is the driver's only lever on how much history the car accumulates. Each period is the
 * DRIVER's choice from a closed set; the app never keeps data longer than the chosen period, and a
 * sweep runs at start-up and periodically while the app is open.
 */
data class RetentionPolicy(
    /** Recorded trips (the vehicle's history, shared by every driver). */
    val trips: RetentionPeriod = RetentionPeriod.DAYS_90,
    /** The activity log. */
    val activity: RetentionPeriod = RetentionPeriod.DAYS_30,
    /** Saved conversation turns (only when the driver keeps them — the §20 consent gate). */
    val conversation: RetentionPeriod = RetentionPeriod.DAYS_30,
)

/** The closed choices. There is no "forever": everything recorded ages out. */
enum class RetentionPeriod(val days: Long) {
    DAYS_7(7),
    DAYS_30(30),
    DAYS_90(90),
    DAYS_365(365),
    ;

    val duration: Duration get() = Duration.ofDays(days)

    /** Anything recorded strictly before this instant is past retention at [now]. */
    fun cutoff(now: Instant): Instant = now.minus(duration)
}

/** A trip is past retention when it ENDED before the cutoff; one still in progress never is. */
fun TripSummary.isPastRetention(cutoff: Instant): Boolean =
    !isInProgress && (endTime ?: startTime).isBefore(cutoff)

/** An activity entry is past retention when it happened before the cutoff. */
fun ActivityEntry.isPastRetention(cutoff: Instant): Boolean = at.isBefore(cutoff)

/** What one sweep removed, per store — reported to the driver as counts, never as contents. */
data class RetentionSweepReport(
    val at: Instant,
    val tripsRemoved: Int,
    val activityRemoved: Int,
    val conversationTurnsRemoved: Int,
    /** Stores the sweep could not prune (class names only); the rest were still pruned. */
    val failures: List<String> = emptyList(),
) {
    val removedAnything: Boolean get() = tripsRemoved + activityRemoved + conversationTurnsRemoved > 0
}

/** A load that may have recovered only part of the file — the store convention. */
data class RetentionLoadResult(
    val policy: RetentionPolicy,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/** Persistence port for the driver's retention choices. */
interface RetentionPolicyStore {
    fun load(): RetentionLoadResult
    fun save(policy: RetentionPolicy)
}
```

### `vehicle-integration-analytics/src/main/kotlin/com/aurocopilot/vehicleintegration/analytics/JsonTripHistoryStore.kt` (lines 98-162)

255-line file. Shown: the on-disk encoding. TripSummary and DrivingScore are in A2.

```kotlin
    override fun save(trips: List<TripSummary>) {
        if (lastLoadLostData && Files.exists(file) && !Files.exists(backupFile)) Files.copy(file, backupFile)
        lastLoadLostData = false
        val root = buildJsonObject {
            put("formatVersion", JsonPrimitive(FORMAT_VERSION))
            put(
                "trips",
                buildJsonArray {
                    trips.takeLast(maxTrips).forEach { add(encodeTrip(it)) }
                },
            )
        }
        file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
        temp.writeText(root.toString(), Charsets.UTF_8)
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun encodeTrip(trip: TripSummary): JsonObject = buildJsonObject {
        putString("tripId", trip.tripId.toString())
        putString("vehicleScope", trip.vehicleScope)
        putLong("startTimeEpochMs", trip.startTime.toEpochMilli())
        putLong("endTimeEpochMs", trip.endTime?.toEpochMilli())
        putDouble("distanceKm", trip.distanceKm)
        putLong("durationSeconds", trip.durationSeconds)
        putDouble("avgSpeedKph", trip.avgSpeedKph)
        putDouble("maxSpeedKph", trip.maxSpeedKph)
        putLong("idleSeconds", trip.idleSeconds)
        putInt("hardAccelerationEvents", trip.hardAccelerationEvents)
        putInt("hardBrakingEvents", trip.hardBrakingEvents)
        putDouble("speedConsistency", trip.speedConsistency)
        putDouble("fuelConsumptionLPer100Km", trip.fuelConsumptionLPer100Km)
        putDouble("energyConsumptionWhPerKm", trip.energyConsumptionWhPerKm)
        trip.drivingScore?.let { put("drivingScore", encodeScore(it)) }
    }

    private fun encodeScore(score: DrivingScore): JsonObject = buildJsonObject {
        putDouble("overall", score.overall)
        putDouble("coverage", score.coverage)
        putString("unavailableReason", score.unavailableReason)
        put(
            "components",
            buildJsonArray {
                score.components.forEach { component ->
                    add(encodeComponent(component))
                }
            },
        )
    }

    private fun encodeComponent(component: DrivingScoreComponent): JsonObject = buildJsonObject {
        putString("id", component.id)
        putString("label", component.label)
        putDouble("weight", component.weight)
        putDouble("score", component.score)
        putBoolean("available", component.available)
        putString("unavailableReason", component.unavailableReason)
        putString("formula", component.formula)
        putString("detail", component.detail)
    }

```

## A8. Composition: vehicle adapter and analytics construction

### `app/src/main/kotlin/com/aurocopilot/app/AuroCopilotGraph.kt` (lines 479-520)

1,595-line file. Shown: the origin/adapter invariants and the simulated trip-file separation, then the analytics layer.

```kotlin
    init {
        // Plan Phase 5 (guardian review, finding 3): the drive simulator is only ever bound with
        // its origin DECLARED. An undeclared simulator would put synthetic figures on every
        // surface with nothing saying so — the one thing the origin declaration exists to prevent.
        // ACR-H1 (ADR-099, amending ADR-091 D4): OBD_ADAPTER is a graph's origin exactly when its
        // vehicle binding IS the OBD-II adapter (a head unit) — both ways, so neither can be mislabelled.
        require(dataOrigin != VehicleDataOrigin.OBD_ADAPTER || adapter is ObdLiveVehicleAdapter) {
            "dataOrigin=OBD_ADAPTER needs the OBD-II live adapter as the vehicle binding — declare PLATFORM or SIMULATED"
        }
        // One ELM327 serves one connection: a head unit's codes use the live link, never a second RFCOMM factory.
        require(dataOrigin != VehicleDataOrigin.OBD_ADAPTER || obdAdapters == null) {
            "an OBD_ADAPTER graph reads stored codes over its live link — obdAdapters must be null"
        }
        require(adapter !is ObdLiveVehicleAdapter || dataOrigin == VehicleDataOrigin.OBD_ADAPTER) {
            "ObdLiveVehicleAdapter bound with dataOrigin=$dataOrigin — an OBD-II vehicle must be declared " +
                "VehicleDataOrigin.OBD_ADAPTER"
        }
        require(adapter !is ScriptedDriveVehicleAdapter || dataOrigin == VehicleDataOrigin.SIMULATED) {
            "ScriptedDriveVehicleAdapter bound with dataOrigin=$dataOrigin — a simulated vehicle " +
                "must be declared VehicleDataOrigin.SIMULATED"
        }
    }

    /**
     * Where completed trips persist. Plan Phase 5 (guardian review, BLOCKER 1): a SIMULATED
     * graph never shares its history with a PLATFORM one — the trip format carries no origin, so
     * synthetic trips written by a demo build and read back by a vehicle build (same package, same
     * files directory, `adb install -r` keeps app data) would present as real driving history.
     * The separation is enforced HERE, at the one place every caller passes through, rather than
     * trusted to each caller's choice of path: a SIMULATED graph appends `.simulated` to the name.
     */
    private val tripHistoryFile: java.nio.file.Path? = analyticsTripHistoryFile?.let { path ->
        if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(path) else path
    }

    /** Dashboard-features rung: the driver's own maintenance schedule (user-entered, never vehicle data). */
    val maintenanceStore: com.aurocopilot.domain.analytics.MaintenanceStore? = maintenanceFile?.let { path ->
        com.aurocopilot.vehicleintegration.analytics.JsonMaintenanceStore(
            if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(path) else path,
        )
    }

```

### `app/src/main/kotlin/com/aurocopilot/app/AuroCopilotGraph.kt` (lines 584-688)

```kotlin
    val capabilityRegistry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }

    /** Single source of truth for tool shapes (L5) — shared by parser and processor. */
    val toolRegistry = ToolRegistry()

    // ---- analytics layer (opt-in; post-Sprint-27 extension rung) ----
    //
    // Dependency order matters: engine -> provider -> repository -> collector/queries.
    // An engine is pure, the provider reads the adapter, the repository ties them together.

    /** Deterministic formulas: derived metrics, trip finalization, driving score. */
    val analyticsEngine: com.aurocopilot.domain.analytics.AnalyticsEngine? =
        if (enableAnalytics) {
            DeterministicAnalyticsEngine(
                config = AnalyticsEngineConfig(vehicleType = vehicleType),
            )
        } else null

    /**
     * The metric source: capability-driven discovery over whichever adapter rung is bound.
     * On the JVM rung the mock exposes HVAC + audio metrics; the AAOS rung adds whatever
     * the image actually publishes (a capability the image lacks has no descriptor, and a
     * refused read is recorded as a typed error — never a fabricated value).
     */
    val vehicleDataProvider: com.aurocopilot.domain.analytics.VehicleDataProvider? =
        if (enableAnalytics) AdapterVehicleDataProvider(adapter = adapter, clock = clock) else null

    /** Bounded time-series, movement-defined trips, derived-metric materialization. */
    val vehicleRepository: com.aurocopilot.domain.analytics.VehicleRepository? =
        if (analyticsEngine != null && vehicleDataProvider != null) {
            InMemoryVehicleRepository(
                config = VehicleRepositoryConfig(),
                clock = clock,
                analyticsEngine = analyticsEngine,
                tripHistoryStore = tripHistoryFile?.let { JsonTripHistoryStore(it) },
            )
        } else null

    /**
     * OBD-UI plan P4: diagnostics follow the DECLARED origin. The platform binding states that
     * app-level AAOS exposes no stored codes; the simulator reports its fixed demo scenario (always
     * origin SIMULATED); an undeclared binding has no diagnostics surface at all. Read-only — no
     * tool reaches it.
     */
    val diagnosticsSource: DiagnosticsSource? = when (dataOrigin) {
        VehicleDataOrigin.SIMULATED -> ScriptedDiagnosticsSource(clock = clock)
        // ACR-O1 (ADR-091): with an adapter factory, a chosen OBD-II adapter answers; with none
        // chosen the platform's answer stands, unchanged (NO_APP_LEVEL_API).
        VehicleDataOrigin.PLATFORM -> obdAdapters?.let {
            com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource(it, PlatformDiagnosticsSource, clock)
        } ?: PlatformDiagnosticsSource
        // ADR-099: a head unit's stored codes travel the live adapter's own link (one ELM327, one
        // connection), still through Obd2DiagnosticsSource and so ACR-O1's PolicedObdTransport.
        VehicleDataOrigin.OBD_ADAPTER -> com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource(
            adapters = { (adapter as ObdLiveVehicleAdapter).borrowedLink()?.let(::LiveLinkTransport) },
            fallback = { DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE) },
            clock = clock,
        )
        null -> null
    }

    /**
     * ACR-O1 (ADR-091): reads the stored codes from the chosen adapter NOW — blocking Bluetooth I/O,
     * so callers run it off the main thread. Null when this graph has no OBD source.
     */
    fun refreshObdDiagnostics(): com.aurocopilot.domain.analytics.DiagnosticsReading? =
        (diagnosticsSource as? com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource)?.refresh()

    /** ACR-O1: drop the last adapter reading (the driver stopped using the adapter). */
    fun forgetObdDiagnostics() {
        (diagnosticsSource as? com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource)?.forget()
    }

    /** The typed deterministic query surface (agent-ready; ACR gating applies to tools). */
    val analyticsQueries: AnalyticsQueries? = run {
        val provider = vehicleDataProvider
        val repository = vehicleRepository
        if (provider != null && repository != null) {
            AnalyticsQueries(
                repository = repository,
                provider = provider,
                config = AnalyticsEngineConfig(vehicleType = vehicleType),
                clock = clock,
            )
        } else null
    }

    private val analyticsScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The provider -> repository pump; the shell starts/stops it around the bind lifecycle. */
    val telemetryCollector: TelemetryCollector? = run {
        val provider = vehicleDataProvider
        val repository = vehicleRepository
        if (provider != null && repository != null) {
            TelemetryCollector(
                provider = provider,
                repository = repository,
                scope = analyticsScope,
            )
        } else null
    }

    /** ADR-089: completed trips → activity entries, while collection runs. */
    private var tripActivityJob: kotlinx.coroutines.Job? = null

```

### `aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AuroCopilotActivity.kt` (lines 1580-1715)

1,952-line file. Shown: constructGraph, which picks the adapter for each build and passes every file path.

```kotlin
        fun constructGraph(app: android.content.Context, session: ShellSession): ShellBindResult {
            val directory = app.filesDir.resolve(MEMORY_DIRECTORY_NAME).toPath()
            // Plan Phase 5 (J-2): a SIMULATED build binds the deterministic drive simulator and
            // DECLARES that origin to the graph; a PLATFORM build binds CarService.
            val simulator = simulatorFor(VEHICLE_SOURCE, BuildConfig.SIM_SCENARIO)
            // ADR-100 (ACR-H1): a head-unit build reads the car through the paired OBD-II adapter,
            // behind ACR-O1's command policy, gated by BLUETOOTH_CONNECT. It never touches android.car.
            val obdLive = if (VEHICLE_SOURCE == VehicleDataOrigin.OBD_ADAPTER) {
                com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter(
                    opener = {
                        ObdAdapterPrefs(app).read()?.let { PolicedObdLink(BluetoothObdTransport.open(app, it.address)) }
                    },
                    permissions = HeadUnitPermissionState { hasBluetoothConnect(app) },
                )
            } else {
                null
            }
            // ADR-095: car permissions gate CAR data. The simulated vehicle is not the car and needs
            // none, so a SIMULATED build states that explicitly instead of relying on the old
            // "unknown means granted" default that no longer exists.
            val permissions: com.aurocopilot.domain.PermissionState =
                when {
                    simulator != null -> com.aurocopilot.app.GrantAllPermissions
                    obdLive != null -> HeadUnitPermissionState { hasBluetoothConnect(app) }
                    else -> PlatformShellPermissionState(app)
                }
            val adapter = simulator ?: obdLive ?: aaosVehicleAdapterFromContext(app, permissions)
            // A3: wait out the cold-boot window BEFORE the first construction attempt — bounded,
            // and on a background thread now, so the sleep blocks nothing the driver sees.
            for (attempt in 1..(if (simulator != null || obdLive != null) 0 else CONNECTION_RETRY_COUNT)) {
                try {
                    adapter.getCapabilities()
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (attempt == CONNECTION_RETRY_COUNT) {
                        (adapter as? AutoCloseable)?.close()
                        return ShellBindResult(
                            graph = null,
                            memoryError = UiMemoryError(cause = VEHICLE_BIND_FAILURE_CAUSE, recoverable = true),
                            simulator = null,
                        )
                    }
                    Thread.sleep(CONNECTION_RETRY_DELAY_MS)
                }
            }
            // P7 (ADR-052): platform TTS + the device-capable SLM transport, from the build seam.
            val ttsFactory = TextToSpeechEngineFactory(app)
            // Rung 29 (ADR-065, D7 as amended): read ONCE, before either attempt, so the memory
            // fallback is a fallback for the durable STORE only. ADR-065 D9's owed item — the
            // asset is ~39 KB — is discharged by construction: [constructGraph] is a COMPANION
            // function that cannot reach the Activity, and its caller statement runs on
            // Dispatchers.Default (Plan Phase 1), so this read never touches the main thread.
            // KEYNOTE: no scope is available here and none is required — an async wrapper that
            // referenced an Activity scope would deadlock the guarantee this function exists for
            // (the graph must not hold a screen the retained session outlives).
            val knowledgeBundle = app.assets.open(KNOWLEDGE_BUNDLE_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val tripFile = java.nio.file.Paths.get(app.filesDir.absolutePath, "analytics_trips.json")
            // ADR-092: the activity log is sealed under a Keystore-wrapped key in its own directory,
            // resolved ONCE before either attempt so a Keystore refusal costs the activity log only —
            // never the bind, and never a plaintext log (stated on the Activity surface).
            val activityKey = try {
                AndroidKeystoreKeySource(app.filesDir.toPath().resolve(ACTIVITY_CUSTODY_DIRECTORY))
            } catch (e: Exception) {
                null
            }
            session.activityCustodyUnavailable = activityKey == null
            fun build(durable: Boolean) = AuroCopilotGraph(
                adapter = adapter,
                permissions = permissions,
                modelScript = DemoSlmScripts.standard(),
                okfBundleJson = knowledgeBundle,
                memoryDirectory = if (durable) directory else null,
                memoryPersistence = session.memoryPersistence,
                // Rung 27 (ADR-040 D2/D3): key material wrapped under a non-exportable
                // AndroidKeyStore key; a Keystore refusal throws into the stated fallback.
                atRestKeySourceOverride = if (durable) AndroidKeystoreKeySource(directory) else null,
                // Rung 27 (ADR-045 D4): the capture window the mic press drives.
                pushToTalkHeld = { session.pushToTalkPressHeld },
                // ADR-105: the capture stopped listening — a running conversation is now "thinking".
                captureEnded = {
                    if (session.handsFreePhase == com.aurocopilot.ui.HandsFreePhase.LISTENING) {
                        session.handsFreePhase = com.aurocopilot.ui.HandsFreePhase.THINKING
                    }
                },
                // P4 (ADR-051): the decode-progress mirror — ticks the in-flight counter only.
                // Kept in the fallback too (plan I-14: the old fallback silently dropped it).
                decodeProgress = { _, partial ->
                    if (!partial.isFinal) session.partialTokenCount = partial.index + 1
                },
                platformTtsFactory = ttsFactory,
                platformTtsWorkDirectory = app.cacheDir.resolve("tts").toPath(),
                slmBinding = SLM_BINDING,
                slmBaseUrl = SLM_BASE_URL,
                // Plan Phase 2: where the side-loaded model lives (`adb push` target, see
                // tools/eval/README.md); only the IN_PROCESS_GGUF binding reads it.
                slmModelDirectory = app.filesDir.toPath().resolve(MODEL_DIRECTORY_NAME),
                slmModelFile = BuildConfig.SLM_MODEL_FILE,
                asrBinding = ASR_BINDING,
                asrServerBaseUrl = ASR_BASE_URL,
                // ACR-V1 (ADR-086): the on-device recognizer and the language the driver SPEAKS,
                // read per utterance from the persisted chrome choice (no Activity reference).
                platformAsrFactory = AndroidSpeechRecognitionEngine.Factory(app),
                asrLanguage = {
                    if (SharedPreferencesChromeLanguageStore(app).read() == ChromeLanguage.UR) {
                        com.aurocopilot.domain.Language.UR_SCRIPT
                    } else {
                        com.aurocopilot.domain.Language.EN
                    }
                },
                // The analytics pipeline + dashboard; the metrics that appear are exactly the
                // capabilities the bound adapter discovers. A SIMULATED graph keeps its own trip
                // file (AuroCopilotGraph enforces that).
                enableAnalytics = true,
                analyticsTripHistoryFile = tripFile,
                dataOrigin = VEHICLE_SOURCE,
                maintenanceFile = java.nio.file.Paths.get(app.filesDir.absolutePath, "maintenance.json"),
                dashboardPreferencesFile = java.nio.file.Paths.get(app.filesDir.absolutePath, "dashboard_pins.json"),
                // ADR-089: on-device only — the roster, the activity log, the retention choices.
                driverRosterFile = java.nio.file.Paths.get(app.filesDir.absolutePath, "drivers.json"),
                activityLogFile = activityKey?.let { java.nio.file.Paths.get(app.filesDir.absolutePath, "activity.json") },
                activityKeySource = activityKey,
                retentionPolicyFile = java.nio.file.Paths.get(app.filesDir.absolutePath, "retention.json"),
                // ACR-O1 (ADR-091): a PLATFORM build may read stored codes through the paired adapter the
                // driver chose; a SIMULATED build keeps its labelled demo codes. Null from the factory = none chosen.
                obdAdapters = if (VEHICLE_SOURCE == VehicleDataOrigin.PLATFORM) {
                    com.aurocopilot.domain.analytics.ObdTransportFactory {
                        ObdAdapterPrefs(app).read()?.let { BluetoothObdTransport.open(app, it.address) }
                    }
                } else {
                    null
                },
            )
            var memoryError: UiMemoryError? = null
            val graph = try {
```

### `vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosVehicleAdapterFactory.kt` (lines 1-55)

```kotlin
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
```

## A9. Every AndroidManifest.xml

There are no product flavours. The two source manifests below are the only AndroidManifest.xml
files in the repo outside build/ and third_party/ (`:ui-analytics` has none). The merged debug
manifest follows. The merged release manifest is identical to it apart from the
`android:debuggable` line (checked with `diff` this session).

### `aaos-shell/src/main/AndroidManifest.xml` (lines 1-94)

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- Sprint 16 (ADR-029): the AAOS shell entry. A thin L1 surface over the portable
     AuroCopilotGraph factory. ALL android.car access lives in :vehicle-integration
     (the only android.car importer — freeze principle 8); this module names no
     android.car type, and deliberately carries no android.car classpath entry either:
     the CarService binding arrives through that module's factory as a :domain
     VehicleAdapter. At runtime the API-35 image's own android.car classes resolve from
     the boot classpath — see the note on <application> below; there is intentionally
     NO <uses-library> declaration. -->
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <!-- Car property access is enforced by CarService per-property (protection levels);
         the deterministic permission gate inside the platform consumes PermissionState. -->
    <uses-permission android:name="android.car.permission.CAR_INFO" />
    <uses-permission android:name="android.car.permission.CONTROL_CAR_CLIMATE" />
    <uses-permission android:name="android.car.permission.CAR_SPEED" />

    <!-- Sprint-30 analytics device pass (2026-10-03): the powertrain / energy READ tiers.
         CarService filters the property list it hands back per caller, so a signal whose
         permission this install lacks is DISCOVERED AS UNSUPPORTED — which is exactly what
         the first device pass measured (speed only, engine and energy invisible).

         Tiers per AOSP's car-service manifest (android13..15 and main agree; ADR-095 — the
         2026-10-03 note here had CAR_POWERTRAIN as signature|privileged, which was wrong):
         CAR_SPEED and CAR_ENERGY dangerous (granted on request), CAR_POWERTRAIN normal (gear,
         ignition), CAR_ENGINE_DETAILED signature|privileged (RPM, oil level: a debug-signed
         install cannot hold it, so those stay discovered-as-unsupported here).
         Declaring a permission the install will not hold is not a weakening: the capability
         stays absent rather than being read some other way.

         No tool catalog entry is involved (ADR-008 untouched): these are telemetry bindings
         only, and none of them grants a WRITE. -->
    <uses-permission android:name="android.car.permission.CAR_POWERTRAIN" />
    <uses-permission android:name="android.car.permission.CAR_ENGINE_DETAILED" />
    <uses-permission android:name="android.car.permission.CAR_ENERGY" />

    <!-- ADR-095 (ACR accepted by the user, 2026-10-22): the two NORMAL read permissions the
         catalog's bindings need and this manifest never declared — outside temperature
         (CAR_EXTERIOR_ENVIRONMENT) and the EV charge port (CAR_ENERGY_PORTS). Both are
         install-time grants; neither grants a write. CarPermissionManifestTest pins that every
         binding's permission is declared. -->
    <uses-permission android:name="android.car.permission.CAR_EXTERIOR_ENVIRONMENT" />
    <uses-permission android:name="android.car.permission.CAR_ENERGY_PORTS" />

    <!-- Rung 27 (ADR-045 D4 discharge): the mic press drives the rung-25 capture port, whose
         production implementation opens a VOICE_RECOGNITION AudioRecord. Without this the
         recorder initializes in an error state and every press would state a capture refusal
         instead of the honest no-speech outcome the proof asserts. -->
    <uses-permission android:name="android.permission.RECORD_AUDIO" />

    <!-- ACR-V1 (ADR-086): package visibility for the platform speech recognizer (API 30+
         hides other apps' services unless queried). This declares NO permission: it lets
         SpeechRecognizer find the image's on-device RecognitionService. Recognition runs
         on-device only (createOnDeviceSpeechRecognizer) and the app still has no INTERNET
         permission, so the offline guarantee is unchanged. -->
    <!-- ACR-O1 (ADR-086, ADR-091): talk to an OBD-II adapter the driver PAIRED in the car's own
         Bluetooth settings (RFCOMM, read-only codes). Runtime-granted on API 31+; asked only from the
         Diagnostics card. No BLUETOOTH_SCAN (the app never discovers devices), no legacy BLUETOOTH /
         BLUETOOTH_ADMIN, and still no INTERNET permission - the offline guarantee is unchanged. -->
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
    <uses-feature android:name="android.hardware.bluetooth" android:required="false" />

    <queries>
        <intent>
            <action android:name="android.speech.RecognitionService" />
        </intent>
    </queries>

    <application
        android:label="@string/shell_app_name"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher"
        android:theme="@style/Theme.AuroCopilot"
        android:allowBackup="false"
        android:dataExtractionRules="@xml/data_extraction_rules">

        <!-- NOTE: no <uses-library android:name="android.car"> — the API-35 AAOS image
             places android.car on the BOOT classpath (verified: /system/etc/permissions
             has no android.car library entry), so dex references resolve at runtime
             without a shared-library declaration. Declaring one fails reconciliation
             (INSTALL_FAILED_MISSING_SHARED_LIBRARY). -->

        <activity
            android:name=".AuroCopilotActivity"
            android:exported="true"
            android:launchMode="singleTask"
            android:configChanges="orientation|screenSize|keyboardHidden">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

### `aaos-shell/src/llamaServerDevice/AndroidManifest.xml` (lines 1-18)

Merged into the DEBUG variant only, and only when the build passes -Paaos.slmBinding=LLAMA_SERVER_DEVICE.

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- ACR-I1 (ADR-101, the user's decision 2026-10-23): the ONLY place this app may ask for network.

     Merged into the DEBUG variant only, and only when the build selects
     -Paaos.slmBinding=LLAMA_SERVER_DEVICE (aaos-shell/build.gradle.kts). Every other build - the
     default FAKE debug build, every release build, the head-unit build - is assembled from
     src/main alone and keeps the offline guarantee (Phase 0 §20): no INTERNET permission.

     Why it exists: that binding talks to a llama-server over HTTP (the emulator reaches the
     host as 10.0.2.2), and Android refuses every socket - loopback included - without INTERNET.
     Cleartext is permitted for the loopback / emulator-host addresses only. -->
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />

    <application android:networkSecurityConfig="@xml/llama_server_device_network" />

</manifest>
```

### `aaos-shell/src/llamaServerDevice/res/xml/llama_server_device_network.xml` (lines 1-11)

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- ACR-I1 (ADR-101): cleartext HTTP only to the addresses a local llama-server can sit behind -
     the emulator's view of its host (10.0.2.2) and this device's own loopback. Everything else
     keeps the platform default (cleartext refused). Debug + LLAMA_SERVER_DEVICE builds only. -->
<network-security-config>
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">10.0.2.2</domain>
        <domain includeSubdomains="false">127.0.0.1</domain>
        <domain includeSubdomains="false">localhost</domain>
    </domain-config>
</network-security-config>
```

### `aaos-shell/src/main/res/xml/data_extraction_rules.xml` (lines 1-23)

```xml
<?xml version="1.0" encoding="utf-8"?>
<!--
  Everything this app stores stays on this head unit (the offline guarantee, Phase 0 Refinement §20):
  trips, the activity log, driver profiles, saved conversations and their keys. `allowBackup="false"`
  only covers Android 11 and earlier; on Android 12+ these rules are what the platform reads, so
  every domain is excluded from BOTH cloud backup and device-to-device transfer.
-->
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="root" />
        <exclude domain="file" />
        <exclude domain="database" />
        <exclude domain="sharedpref" />
        <exclude domain="external" />
    </cloud-backup>
    <device-transfer>
        <exclude domain="root" />
        <exclude domain="file" />
        <exclude domain="database" />
        <exclude domain="sharedpref" />
        <exclude domain="external" />
    </device-transfer>
</data-extraction-rules>
```

### `aaos-shell/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml` (lines 1-172)

MERGED, default debug build (vehicle source PLATFORM, SLM FAKE). Build-output file dated 2026-10-23 17:12; Gradle treated it as up to date this session.

```xml
<?xml version="1.0" encoding="utf-8"?>
<!--
 Sprint 16 (ADR-029): the AAOS shell entry. A thin L1 surface over the portable
     AuroCopilotGraph factory. ALL android.car access lives in :vehicle-integration
     (the only android.car importer — freeze principle 8); this module names no
     android.car type, and deliberately carries no android.car classpath entry either:
     the CarService binding arrives through that module's factory as a :domain
     VehicleAdapter. At runtime the API-35 image's own android.car classes resolve from
     the boot classpath — see the note on <application> below; there is intentionally
     NO <uses-library> declaration.
-->
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.aurocopilot.aaos"
    android:versionCode="27"
    android:versionName="0.1.0-sprint27" >

    <uses-sdk
        android:minSdkVersion="35"
        android:targetSdkVersion="35" />

    <!--
         Car property access is enforced by CarService per-property (protection levels);
         the deterministic permission gate inside the platform consumes PermissionState.
    -->
    <uses-permission android:name="android.car.permission.CAR_INFO" />
    <uses-permission android:name="android.car.permission.CONTROL_CAR_CLIMATE" />
    <uses-permission android:name="android.car.permission.CAR_SPEED" />

    <!--
         Sprint-30 analytics device pass (2026-10-03): the powertrain / energy READ tiers.
         CarService filters the property list it hands back per caller, so a signal whose
         permission this install lacks is DISCOVERED AS UNSUPPORTED — which is exactly what
         the first device pass measured (speed only, engine and energy invisible).

         Tiers per AOSP's car-service manifest (android13..15 and main agree; ADR-095 — the
         2026-10-03 note here had CAR_POWERTRAIN as signature|privileged, which was wrong):
         CAR_SPEED and CAR_ENERGY dangerous (granted on request), CAR_POWERTRAIN normal (gear,
         ignition), CAR_ENGINE_DETAILED signature|privileged (RPM, oil level: a debug-signed
         install cannot hold it, so those stay discovered-as-unsupported here).
         Declaring a permission the install will not hold is not a weakening: the capability
         stays absent rather than being read some other way.

         No tool catalog entry is involved (ADR-008 untouched): these are telemetry bindings
         only, and none of them grants a WRITE.
    -->
    <uses-permission android:name="android.car.permission.CAR_POWERTRAIN" />
    <uses-permission android:name="android.car.permission.CAR_ENGINE_DETAILED" />
    <uses-permission android:name="android.car.permission.CAR_ENERGY" />

    <!--
         ADR-095 (ACR accepted by the user, 2026-10-22): the two NORMAL read permissions the
         catalog's bindings need and this manifest never declared — outside temperature
         (CAR_EXTERIOR_ENVIRONMENT) and the EV charge port (CAR_ENERGY_PORTS). Both are
         install-time grants; neither grants a write. CarPermissionManifestTest pins that every
         binding's permission is declared.
    -->
    <uses-permission android:name="android.car.permission.CAR_EXTERIOR_ENVIRONMENT" />
    <uses-permission android:name="android.car.permission.CAR_ENERGY_PORTS" />

    <!--
         Rung 27 (ADR-045 D4 discharge): the mic press drives the rung-25 capture port, whose
         production implementation opens a VOICE_RECOGNITION AudioRecord. Without this the
         recorder initializes in an error state and every press would state a capture refusal
         instead of the honest no-speech outcome the proof asserts.
    -->
    <uses-permission android:name="android.permission.RECORD_AUDIO" />

    <!--
         ACR-V1 (ADR-086): package visibility for the platform speech recognizer (API 30+
         hides other apps' services unless queried). This declares NO permission: it lets
         SpeechRecognizer find the image's on-device RecognitionService. Recognition runs
         on-device only (createOnDeviceSpeechRecognizer) and the app still has no INTERNET
         permission, so the offline guarantee is unchanged.
    -->
    <!--
         ACR-O1 (ADR-086, ADR-091): talk to an OBD-II adapter the driver PAIRED in the car's own
         Bluetooth settings (RFCOMM, read-only codes). Runtime-granted on API 31+; asked only from the
         Diagnostics card. No BLUETOOTH_SCAN (the app never discovers devices), no legacy BLUETOOTH /
         BLUETOOTH_ADMIN, and still no INTERNET permission - the offline guarantee is unchanged.
    -->
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />

    <uses-feature
        android:name="android.hardware.bluetooth"
        android:required="false" />

    <queries>
        <intent>
            <action android:name="android.speech.RecognitionService" />
        </intent>
    </queries>

    <permission
        android:name="com.aurocopilot.aaos.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        android:protectionLevel="signature" />

    <uses-permission android:name="com.aurocopilot.aaos.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />

    <application
        android:allowBackup="false"
        android:appComponentFactory="androidx.core.app.CoreComponentFactory"
        android:dataExtractionRules="@xml/data_extraction_rules"
        android:debuggable="true"
        android:extractNativeLibs="false"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/shell_app_name"
        android:roundIcon="@mipmap/ic_launcher"
        android:theme="@style/Theme.AuroCopilot" >

        <!--
             NOTE: no <uses-library android:name="android.car"> — the API-35 AAOS image
             places android.car on the BOOT classpath (verified: /system/etc/permissions
             has no android.car library entry), so dex references resolve at runtime
             without a shared-library declaration. Declaring one fails reconciliation
             (INSTALL_FAILED_MISSING_SHARED_LIBRARY).
        -->

        <activity
            android:name="com.aurocopilot.aaos.AuroCopilotActivity"
            android:configChanges="orientation|screenSize|keyboardHidden"
            android:exported="true"
            android:launchMode="singleTask" >
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />

                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <uses-library
            android:name="androidx.window.extensions"
            android:required="false" />
        <uses-library
            android:name="androidx.window.sidecar"
            android:required="false" />

        <provider
            android:name="androidx.startup.InitializationProvider"
            android:authorities="com.aurocopilot.aaos.androidx-startup"
            android:exported="false" >
            <meta-data
                android:name="androidx.emoji2.text.EmojiCompatInitializer"
                android:value="androidx.startup" />
            <meta-data
                android:name="androidx.lifecycle.ProcessLifecycleInitializer"
                android:value="androidx.startup" />
            <meta-data
                android:name="androidx.profileinstaller.ProfileInstallerInitializer"
                android:value="androidx.startup" />
        </provider>

        <receiver
            android:name="androidx.profileinstaller.ProfileInstallReceiver"
            android:directBootAware="false"
            android:enabled="true"
            android:exported="true"
            android:permission="android.permission.DUMP" >
            <intent-filter>
                <action android:name="androidx.profileinstaller.action.INSTALL_PROFILE" />
            </intent-filter>
            <intent-filter>
                <action android:name="androidx.profileinstaller.action.SKIP_FILE" />
            </intent-filter>
            <intent-filter>
                <action android:name="androidx.profileinstaller.action.SAVE_PROFILE" />
            </intent-filter>
            <intent-filter>
                <action android:name="androidx.profileinstaller.action.BENCHMARK_OPERATION" />
            </intent-filter>
        </receiver>
    </application>

```

## A10. `aaos-shell/build.gradle.kts`: binding seams, SDK levels, build types, native/ABI block

### `aaos-shell/build.gradle.kts` (lines 30-129)

381-line file. Omitted: 1-29 (imports, header comment), 130-183 (release signing with debug-key fallback), 297-381 (compile options, buildFeatures, packaging, dependencies, signing-task wiring; the dependency list is in REVIEW_PACK section 2).

```kotlin
val slmBindingNames = setOf("FAKE", "LLAMA_SERVER_DEVICE", "LLAMA_SERVER_JVM", "IN_PROCESS_GGUF")
val asrBindingNames = setOf("FAKE", "LOCAL_SERVER", "PLATFORM_ON_DEVICE")
fun transportProperty(name: String, allowed: Set<String>, default: String): String {
    val raw = (findProperty(name) as String?) ?: default
    // A value may be supplied as either the bare member name or the fully-qualified form a
    // caller copies from the docs (`SlmBinding.FAKE`) — normalised here so both spellings
    // reach BuildConfig as the member name the runtime parser expects.
    val value = raw.substringAfterLast('.').trim()
    if (value !in allowed) {
        throw GradleException(
            "$name='$raw' is not a valid value — expected one of ${allowed.joinToString(", ")}. " +
                "An unknown transport is rejected at build time rather than coerced to a default.",
        )
    }
    return value
}

val resolvedSlmBinding = transportProperty("aaos.slmBinding", slmBindingNames, "FAKE")
// ADR-101 (guardian follow-up): LLAMA_SERVER_JVM is the JVM-host transport (java.net.http), which no
// Android runtime ships. In an APK it threw NoClassDefFoundError while the graph was being built - a
// crash at launch, not the AI_ERROR turn the graph promises - and R8 no longer hides that (the
// -dontwarn in proguard-rules.pro). The APK refuses it at configuration time instead; the device
// transport is LLAMA_SERVER_DEVICE.
if (resolvedSlmBinding == "LLAMA_SERVER_JVM") {
    throw GradleException(
        "aaos.slmBinding=LLAMA_SERVER_JVM is the JVM-host transport (java.net.http), which no Android APK " +
            "can load - build with LLAMA_SERVER_DEVICE for a llama-server on the device or the emulator's host.",
    )
}
// ADR-088: PLATFORM_ON_DEVICE binds the platform's on-device recognizer. ADR-105 (ACR-V2, the
// user's 2026-10-27 call: "default should be voice mode") makes it the DEFAULT, so the default build
// hears the driver; an image with no on-device recognizer fails closed with a stated "speech
// recognition failed" line. -Paaos.asrBinding=FAKE keeps the fixture transport. The recognizer is
// still unmeasured against the WER / latency gates (stated in ADR-105).
val resolvedAsrBinding = transportProperty("aaos.asrBinding", asrBindingNames, "PLATFORM_ON_DEVICE")

// Plan Phase 5 (decision J-2): the vehicle DATA SOURCE, same closed, build-validated seam. PLATFORM
// (the default) binds CarService exactly as before; SIMULATED binds the deterministic drive
// simulator and declares the data origin SIMULATED, which the shell states on every surface.
// A build is one or the other — there is no runtime switch that could quietly turn a simulated
// value into a claimed measurement.
// ADR-100 (ACR-H1): OBD_ADAPTER is the Android HEAD-UNIT build — the vehicle is a paired ELM327 OBD-II
// adapter, no android.car is touched, and the minimum is Android 12 (minSdk 31, BLUETOOTH_CONNECT only).
val vehicleSourceNames = setOf("PLATFORM", "SIMULATED", "OBD_ADAPTER")
val resolvedVehicleSource = transportProperty("aaos.vehicleSource", vehicleSourceNames, "PLATFORM")

// OBD-UI warnings: the simulator's demo scenario (same closed, build-validated seam). Meaningful only
// with aaos.vehicleSource=SIMULATED; the simulator is a debug instrument, so release ignores it.
val simScenarioNames = setOf("STANDARD", "LOW_FUEL", "LOW_OIL")
val resolvedSimScenario = transportProperty("aaos.simScenario", simScenarioNames, "STANDARD")

android {
    namespace = "com.aurocopilot.aaos"
    // compileSdk 37: Compose BOM 2026.09 artifacts (runtime 1.12.x) require APIs 37+ at
    // compile time. Independent of minSdk/targetSdk 35 (the Automotive API-35 image).
    compileSdk = 37

    // The chrome switches language at runtime (EN ⇄ UR, ADR-049) from resources inside the app.
    // A bundle split by language would install only the device's language and the in-app toggle
    // would then find no Urdu strings — so every language ships in every install (fully offline).
    bundle {
        language {
            enableSplit = false
        }
    }

    defaultConfig {
        applicationId = "com.aurocopilot.aaos"
        // The Automotive API-35 image is the dev rung (ADR-029); a head-unit build (ADR-100, the user's
        // "Android 12+") runs on Android 12 and later.
        minSdk = if (resolvedVehicleSource == "OBD_ADAPTER") 31 else 35
        targetSdk = 35
        // Rung 22 (ADR-038): the version stops being the Sprint-16 placeholder and becomes
        // sprint-derived. versionCode tracks the sprint number so an upgrade is monotonic and
        // a bug report names the rung it came from; the app is still pre-1.0 by design (no
        // rung in the ladder claims production readiness, and rung 27 is what would).
        //
        // Rung 27 (ADR-046 D1): bumped to 27 because THIS rung's evidence is the installed
        // artifact's own behaviour — the device proofs and the committed §28 transcript name
        // the rung they were measured on, and `versionCode` is how the transcript does that.
        // (Rungs 23–26 changed no shell code, which is why the number sat at 22.)
        versionCode = 27
        versionName = "0.1.0-sprint27"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // P13/P14 (ADR-060, ADR-061): the transport facts the shell passes to the composition
        // root. Defaults keep the deterministic fake — a build that names nothing is
        // byte-identical to the artifact rungs 12–28 shipped.
        buildConfigField("String", "SLM_BINDING", "\"$resolvedSlmBinding\"")
        buildConfigField("String", "ASR_BINDING", "\"$resolvedAsrBinding\"")
        buildConfigField("String", "VEHICLE_SOURCE", "\"$resolvedVehicleSource\"")
        buildConfigField("String", "SIM_SCENARIO", "\"$resolvedSimScenario\"")
        // Plan Phase 2: the side-loaded model FILE NAME for IN_PROCESS_GGUF (blank = the engine's
        // measured default). A bare file name only — it always resolves under files/models/.
        buildConfigField("String", "SLM_MODEL_FILE", "\"${(findProperty("aaos.slmModelFile") as String? ?: "").substringAfterLast('/').substringAfterLast('\\')}\"")
        // Empty means "use the transport's own default"; a non-empty value is the loopback
        // endpoint the caller started. Never a source literal (ADR-046 D8).
        buildConfigField("String", "SLM_BASE_URL", "\"${findProperty("aaos.slmBaseUrl") ?: ""}\"")
        buildConfigField("String", "ASR_BASE_URL", "\"${findProperty("aaos.asrBaseUrl") ?: ""}\"")
    }
```

### `aaos-shell/build.gradle.kts` (lines 184-296)

```kotlin
    buildTypes {
        getByName("debug") {
            // Deliberately no applicationIdSuffix: the instrumented tests and the manual
            // emulator loop install one package id, so a debug/release mix-up cannot present as
            // a passing test against the wrong variant.
            applicationIdSuffix = null
        }
        getByName("release") {
            // Plan Phase 5 (guardian review, finding 2): a RELEASE artifact always reads the real
            // vehicle. The simulator owns its own driving state (PARKED ~2 min of every loop), so
            // on a real head unit a simulated release would relax the in-app driving lock while
            // the car moves. The simulator is a debug/demo instrument; asking for it here is
            // overridden, and said so on every build that asks.
            // ADR-100: a head-unit (OBD_ADAPTER) release reads the real car too, so it stays OBD_ADAPTER;
            // only the simulator is overridden.
            if (resolvedVehicleSource == "SIMULATED") {
                buildLogger.warn(
                    "aaos-shell: aaos.vehicleSource=SIMULATED applies to DEBUG only — " +
                        "the release variant reads the real vehicle (PLATFORM).",
                )
            }
            val releaseSource = if (resolvedVehicleSource == "OBD_ADAPTER") "OBD_ADAPTER" else "PLATFORM"
            buildConfigField("String", "VEHICLE_SOURCE", "\"$releaseSource\"")
            // Guardian (2026-10-11): the scenario is inert without the simulator; pinned anyway so
            // the release BuildConfig states nothing a release cannot do.
            buildConfigField("String", "SIM_SCENARIO", "\"STANDARD\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    // ACR-I1 (ADR-101, the user's decision 2026-10-23): the LLAMA_SERVER_DEVICE binding talks HTTP
    // to a llama-server, and Android refuses every socket without INTERNET — so that binding could
    // never reach its server (cloud run 39946200055: AI_ERROR in 188 ms). The permission and a
    // loopback-only cleartext config are merged into the DEBUG variant of a build that selects this
    // binding, and nowhere else: src/main, every release and every other binding stay offline.
    if (resolvedSlmBinding == "LLAMA_SERVER_DEVICE") {
        // INTERNET itself is not host-limited (only cleartext is), so the build refuses any
        // configured model/ASR URL whose host is not loopback or the emulator's host: the opt-in
        // can reach a LOCAL server and nothing else (guardian review of ADR-101).
        val loopbackHosts = setOf("10.0.2.2", "127.0.0.1", "localhost")
        listOf("aaos.slmBaseUrl", "aaos.asrBaseUrl").forEach { name ->
            val url = (findProperty(name) as String?)?.trim().orEmpty()
            if (url.isNotEmpty()) {
                val host = runCatching { URI(url).host }.getOrNull()
                if (host !in loopbackHosts) {
                    throw GradleException(
                        "$name='$url' is not a loopback/emulator-host URL — under ACR-I1 the network " +
                            "binding may reach only ${loopbackHosts.joinToString(", ")}.",
                    )
                }
            }
        }
        sourceSets.getByName("debug") {
            manifest.srcFile("src/llamaServerDevice/AndroidManifest.xml")
            res.srcDir("src/llamaServerDevice/res")
        }
        buildLogger.lifecycle(
            "aaos-shell: aaos.slmBinding=LLAMA_SERVER_DEVICE — the DEBUG variant gains INTERNET " +
                "(loopback cleartext only, ACR-I1); the release variant stays offline and cannot reach the server.",
        )
    }

    // ADR-107: the spoken corpus (eval/audio) rides in the TEST apk only, for PlatformAsrAudioDeviceTest.
    sourceSets.getByName("androidTest") {
        assets.srcDir("../eval/audio")
    }

    testOptions {
        // The instrumented rung's results are reported separately and never folded into the
        // JVM gate's count (ADR-036 D3): an on-device test is evidence, not a unit test.
        //
        // Rung 27 (ADR-046 D3): per-test wall-clock bounds are declared on the @Test methods
        // themselves (`timeout = ...`), NOT here. The `execution = ORCHESTRATOR` form would
        // isolate each test in its own process — attractive, since the first device run of
        // this suite stalled for ~16 minutes with the app alive and the log idle, and the
        // only way out was killing the invocation, which left no result artifact at all —
        // but it requires the androidx.test orchestrator dependency, which rung 27 does not
        // otherwise need. A bound that costs no new dependency and is visible at the test
        // that needs it is the smaller change. NOTE: a timeout converts "no result" into "a
        // result"; it never proves a test was hung rather than merely slow, and it is never
        // a pass.
        animationsDisabled = true
    }

    // Plan Phase 2 (J-1): the in-process engine's native library — llama.cpp (third_party/
    // llama.cpp, a submodule pinned to a release tag) plus a small JNI bridge. Built ONLY when the
    // build selects IN_PROCESS_GGUF: every other build (the default FAKE one, the JVM gate, the
    // device proofs) stays free of a 15-minute C++ compile and of the native dependency. The
    // binding and its library travel together, so a build can never select the engine without
    // packaging it (and a build that packaged nothing states NATIVE_ENGINE_ABSENT at the turn).
    if (resolvedSlmBinding == "IN_PROCESS_GGUF") {
        ndkVersion = "28.2.13676358"
        defaultConfig {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release")
                }
            }
        }
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.31.6"
            }
        }
    }
```
