package com.aurocopilot.vehicleintegration.aaos

import android.car.drivingstate.CarUxRestrictionsManager
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarInternalErrorException
import android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback
import android.car.hardware.property.CarPropertyManager
import android.car.hardware.property.PropertyAccessDeniedSecurityException
import android.car.hardware.property.PropertyNotAvailableAndRetryException
import android.car.hardware.property.PropertyNotAvailableException
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleEvent
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.VehicleStateSnapshot
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.computeGrantability
import com.aurocopilot.domain.conformsTo
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Sprint 3 (roadmap §21): the android.car-backed [VehicleAdapter] — the ONLY place in the
 * codebase where `android.car` imports may exist (Phase 0.2 Part 27, ADR-010). This is real
 * integration code pointed at a swappable backend: on an AAOS emulator image the backend is
 * the real CarService + reference VHAL backed by FakeVehicleHardware (feasibility §5, §13);
 * on the JVM the identical code path is exercised through a CarPropertyManager test double
 * bridged to [FakeVehicleHardware] (Part 26 "Vehicle Adapter Tests" / "Mock VHAL Tests").
 *
 * Fail-closed contract (every path maps onto the pinned VehicleError/Result types — never a
 * default value, never silent success):
 *  - unknown capability id            -> CAPABILITY_ERROR (read: exception; write: failure result)
 *  - property not exposed by vehicle  -> CAPABILITY_ERROR (discovered, never assumed)
 *  - writable property not exposed at the binding's area -> CAPABILITY_ERROR, discovered as
 *    unsupported (ADR-131: the area is the vehicle's fact, and the catalog's value is unmeasured
 *    on any real image)
 *  - access denied by CarService      -> PERMISSION_ERROR (PropertyAccessDeniedSecurityException)
 *  - property unavailable             -> VEHICLE_ERROR  (PropertyNotAvailable* / scripted fault)
 *  - CarService internal error        -> VEHICLE_ERROR  (CarInternalErrorException)
 *  - argument/type mismatch           -> VALIDATION_ERROR (IllegalArgumentException, non-conforming Value)
 *  - discovery itself failing         -> VEHICLE_ERROR exception (no silent empty-capability list)
 *  - subscription-lifecycle / delivery errors (onErrorEvent, non-AVAILABLE change status,
 *    malformed callback payload) -> [subscriptionErrors] error stream (ADR-019 D1);
 *    the last-known-good value is retained, never a fabricated Value
 *
 * Scope discipline:
 *  - ACK/NACK-level only (Phase 0 Refinement §9): REPORTED_SUCCESS means "the write was
 *    accepted", never "done". This adapter NEVER self-verifies — `verified` stays null and
 *    only the verification engine's observed outcome (spec §8) licenses success wording.
 *  - `cmd.timeout` is accepted but not simulated on the JVM path; TIMEOUT outcomes are a
 *    command-lifecycle concern (Sprint 2), not synthesized here.
 *  - No policy re-evaluation: authorization happened upstream (L6); the adapter enforces
 *    only platform-level access reality (writability, exposure, permissions).
 *  - Emitted VehicleEvents are unsolicited (correlationId = null): a change callback is not
 *    the command's verification signal (spec §6), identical to MockVehicleAdapter.
 *
 * @param managerProvider obtains the CarPropertyManager. Called per operation so a lost
 *   CarService connection surfaces as a per-operation error, never as a cached stale handle.
 *   On-device this is [AaosCarConnection.open]; in JVM tests it returns the fake-backed double.
 * @param capabilityCatalog static domain-id ↔ AAOS property-id bindings (configuration)
 * @param permissionState the app's runtime permission state, used ONLY for discovery-time
 *   grantability via the frozen [computeGrantability] (fail-closed: unknown -> not grantable)
 * @param clock injectable time source for deterministic tests
 * @param idGenerator injectable UUID source for deterministic tests
 * @param tryEmitSubscriptionErrorOverride test-only emission seam (Part 26 deterministic
 *   testing): replaces the real `tryEmit` against the subscription-error SharedFlow so the
 *   buffer-exhaustion (false-return) path is reachable deterministically in tests. Production
 *   callers use the default.
 * @param uxManagerProvider ADR-062: obtains the `CarUxRestrictionsManager` for
 *   [drivingState]. Called per read (same per-operation resolution as [managerProvider]);
 *   `null` is a legal answer and means [UxMode.UNKNOWN] — fail-closed. On-device this is
 *   [AaosCarConnection.openUxRestrictionsManager]; JVM tests pass a fake or the default.
 *   Appended with a default to keep every pre-rung positional call site compiling.
 * @param uxLifecycleSource ADR-063: the connection lifecycle behind
 *   [drivingStateUpdates] (read-then-register on ready, drop-to-UNKNOWN on ready=false).
 *   Default null = no source: the stream tracks the per-call reads instead of transitions
 *   — the fail-closed answer for adapters built without one. Also appended-with-a-default.
 */
class AaosVehicleAdapter(
    private val managerProvider: () -> CarPropertyManager,
    private val capabilityCatalog: AaosCapabilityCatalog = AaosCapabilityCatalog.DEFAULT,
    private val permissionState: PermissionState,
    private val clock: () -> Instant = { Instant.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val tryEmitSubscriptionErrorOverride: ((VehicleError) -> Boolean)? = null,
    uxManagerProvider: () -> CarUxRestrictionsManager? = { null },
    uxLifecycleSource: UxModeLifecycleSource? = null,
    /**
     * Plan I-07/I-20: what [close] releases after unregistering this adapter's callbacks — the
     * factory binds it to the shared CarService connection. Default: nothing to release.
     */
    private val onClose: () -> Unit = {},
) : VehicleAdapter, AutoCloseable {

    /**
     * ADR-062: the driving-state binding. Per-call read, never throws; every absence or
     * failure maps to [UxMode.UNKNOWN] — never PARKED (see [AaosUxModeBinding]). ADR-063
     * adds the lifecycle source for the transition stream.
     */
    private val uxModeBinding = AaosUxModeBinding(uxManagerProvider, uxLifecycleSource)

    private val lock = Any()

    /** Structured errors behind `errorRef` values — harness surface, like the mock's. */
    private val recentErrors: MutableList<VehicleError> = mutableListOf()

    /** Unsolicited change events republished from subscription callbacks. */
    private val _events =
        MutableSharedFlow<VehicleEvent>(replay = 0, extraBufferCapacity = EVENT_BUFFER_CAPACITY)

    /** Harness surface: property-change events observed through registered subscriptions. */
    val events: Flow<VehicleEvent> get() = _events

    /** Harness surface: structured errors behind the `errorRef`s of failure results. */
    fun recentErrorsSnapshot(): List<VehicleError> = synchronized(lock) { recentErrors.toList() }

    /**
     * ADR-019 D1: subscription-lifecycle and delivery errors surface on this dedicated
     * error stream. The three previously-silent callback drop sites
     * ([CarPropertyEventCallback.onErrorEvent], a non-AVAILABLE change-callback status, a
     * malformed change-callback payload) each emit here INSTEAD of only silently retaining
     * the last-known-good value. An emission never fabricates a [Value]: the value flow is
     * untouched and the last-known-good value stays queryable via [getProperty].
     */
    private val _subscriptionErrors =
        MutableSharedFlow<VehicleError>(replay = 0, extraBufferCapacity = EVENT_BUFFER_CAPACITY)

    override val subscriptionErrors: SharedFlow<VehicleError>
        get() = _subscriptionErrors

    /**
     * Emission seam behind [emitSubscriptionError]: the real `tryEmit` in production, an
     * injected double in tests (see [tryEmitSubscriptionErrorOverride]). Initialized after
     * [_subscriptionErrors] (property-initializer order).
     */
    private val tryEmitSubscriptionError: (VehicleError) -> Boolean =
        tryEmitSubscriptionErrorOverride ?: { error -> _subscriptionErrors.tryEmit(error) }

    /** Dropped subscription-error count; guarded by [lock]. */
    private var droppedSubscriptionErrors: Long = 0

    /**
     * Monotonically increasing count of subscription errors that could NOT be emitted onto
     * [subscriptionErrors] because the SharedFlow buffer (no replay, extra buffer
     * [EVENT_BUFFER_CAPACITY]) was full at emission time — i.e. observers that were slow or
     * absent lost those errors. ADR-019 D1 deliberately disclaims buffer/replay guarantees,
     * so the drop itself is contract-legal; this counter exists so the drop is observable
     * (no silent failure) in diagnostics.
     */
    val droppedSubscriptionErrorCount: Long
        get() = synchronized(lock) { droppedSubscriptionErrors }

    private data class Subscription(
        val flow: MutableSharedFlow<Value>,
        val managerCallback: CarPropertyEventCallback,
    )

    private val subscriptions: MutableMap<String, Subscription> = mutableMapOf()

    @Volatile
    private var closed = false

    /**
     * Plan I-07/I-20 (ADR-063 D5's "owed and named" teardown): unregisters every property
     * callback this adapter registered, then releases its CarService connection ([onClose]).
     * Idempotent and best-effort — a teardown failure (CarService already gone) is not a reason
     * to keep the rest alive. A subscription flow already handed out simply stops emitting.
     */
    override fun close() {
        val registered = synchronized(lock) {
            if (closed) return
            closed = true
            subscriptions.values.toList().also { subscriptions.clear() }
        }
        if (registered.isNotEmpty()) {
            runCatching {
                val manager = managerProvider()
                registered.forEach { runCatching { manager.unregisterCallback(it.managerCallback) } }
            }
        }
        runCatching(onClose)
    }

    // ---- capability discovery ----

    override fun getCapabilities(): List<VehicleCapability> {
        // Fail-closed: if discovery itself fails we cannot return an empty list (that would
        // silently misreport the vehicle as having no capabilities) — the failure surfaces.
        val exposedAreas = exposedAreaIds(context = "getCapabilities")

        return (capabilityCatalog.bindings + capabilityCatalog.vendorContextBindings).map { binding ->
            val supported = isDiscoveredSupported(binding, exposedAreas)
            val capability = VehicleCapability(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = binding.capabilityId,
                category = binding.category,
                readable = binding.readable,
                writable = binding.writable,
                supported = supported,
                protectionLevel = binding.protectionLevel,
                safetyLevel = binding.safetyLevel,
                // placeholder, replaced by the frozen grantability computation below
                grantableToThisApp = false,
                dataType = binding.dataType,
                unit = binding.unit,
                source = binding.source,
                // ACR-070 ACR-A: vendor-table entries carry their own contextOnly flag
                // (structurally forced to true by the catalog init); catalog entries are
                // configured surface and stay false.
                contextOnly = binding.contextOnly,
            )
            // spec §4 pure rule (amended by ADR-095): NORMAL -> held; DANGEROUS -> runtime-granted;
            // SIGNATURE_PRIVILEGED -> OEM-allowlisted/system-signed; unknown -> false.
            capability.copy(grantableToThisApp = computeGrantability(capability, permissionState))
        }
    }

    // ---- reads ----

    override fun getProperty(id: String): Value {
        val binding = requireBinding(id, context = "getProperty")
        requireExposed(binding, context = "getProperty")?.let {
            throw VehicleAdapterException(it)
        }
        val manager = managerProvider()
        val carValue = try {
            manager.getProperty(nativeClassFor(binding.dataType), binding.propertyId, binding.areaId)
        } catch (error: Exception) {
            throw mapToReadException(error, binding, context = "getProperty")
        }
        if (carValue.status != CarPropertyValue.STATUS_AVAILABLE) {
            // Fail-closed: a non-AVAILABLE status never becomes a default value.
            throw VehicleAdapterException(
                vehicleError(
                    type = ErrorType.VEHICLE_ERROR,
                    detail = "getProperty: property ${binding.propertyId}/${binding.areaId} " +
                        "reported status ${carValue.status} (not AVAILABLE)",
                    correlationId = null,
                ),
            )
        }
        return toDomainValue(carValue.getValue(), binding, context = "getProperty")
    }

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
                // ADR-108: registerCallback subscribes the whole PROPERTY, so CarService delivers
                // every area's change on this callback. Only the binding's own area is this
                // capability's observation — the passenger seat's temperature is not the driver's,
                // and must neither update this flow nor be published as this capability's event.
                if (value.areaId != binding.areaId) return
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

    // ---- writes ----

    override fun setProperty(id: String, value: Value): VehicleCommandResult {
        val commandId = idGenerator()
        val correlationId = idGenerator()
        val now = clock()
        val binding = capabilityCatalog.bindingForCapability(id)
            ?: return failureResultFor(
                commandId, correlationId, now,
                capabilityError(
                    "setProperty: unknown capability/property '$id'",
                    correlationId,
                ),
            )
        if (!binding.writable) {
            return failureResultFor(
                commandId, correlationId, now,
                capabilityError(
                    "setProperty: capability '${binding.capabilityId}' is not writable",
                    correlationId,
                ),
            )
        }
        if (!value.conformsTo(binding.dataType)) {
            return failureResultFor(
                commandId, correlationId, now,
                validationError(
                    "setProperty: value $value does not type-conform to ${binding.dataType.wire} " +
                        "of '${binding.capabilityId}'",
                    correlationId,
                ),
            )
        }
        val nativeValue = try {
            toNativeValue(value, binding)
        } catch (error: VehicleAdapterException) {
            return failureResultFor(commandId, correlationId, now, error.error)
        }
        requireWritableArea(binding, context = "setProperty", correlationId = correlationId)
            ?.let { return failureResultFor(commandId, correlationId, now, it) }
        return try {
            managerProvider().setProperty(
                nativeClassFor(binding.dataType),
                binding.propertyId,
                binding.areaId,
                nativeValue,
            )
            // ACK-level success (Phase 0 Refinement §9): the write was accepted; this is
            // NOT "done" — only verification (spec §8) licenses success wording.
            VehicleCommandResult(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                commandId = commandId,
                correlationId = correlationId,
                outcome = CommandOutcome.REPORTED_SUCCESS,
                reportedValue = value,
                errorRef = null,
                timestamp = now,
            )
        } catch (error: Exception) {
            failureResultFor(commandId, correlationId, now, mapWriteError(error, binding, correlationId))
        }
    }

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult {
        val now = clock()
        val binding = capabilityCatalog.bindingForCapability(cmd.capability)
            ?: return failureResultFor(
                cmd.commandId, cmd.correlationId, now,
                capabilityError(
                    "executeCommand: unknown capability '${cmd.capability}'",
                    cmd.correlationId,
                ),
            )

        return when (cmd.action) {
            CommandAction.GET -> {
                if (!binding.readable) {
                    return failureResultFor(
                        cmd.commandId, cmd.correlationId, now,
                        capabilityError(
                            "executeCommand: capability '${binding.capabilityId}' is not readable",
                            cmd.correlationId,
                        ),
                    )
                }
                requireExposed(binding, context = "executeCommand(GET)")
                    ?.let { return failureResultFor(cmd.commandId, cmd.correlationId, now, it) }
                try {
                    val value = readValueThroughManager(
                        binding,
                        context = "executeCommand(GET)",
                        correlationId = cmd.correlationId,
                    )
                    VehicleCommandResult(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        commandId = cmd.commandId,
                        correlationId = cmd.correlationId,
                        outcome = CommandOutcome.REPORTED_SUCCESS,
                        reportedValue = value,
                        errorRef = null,
                        timestamp = now,
                    )
                } catch (error: VehicleAdapterException) {
                    failureResultFor(cmd.commandId, cmd.correlationId, now, error.error)
                }
            }

            CommandAction.SET, CommandAction.EXECUTE -> {
                // The adapter maps a write command onto its single bound argument; per-tool
                // argument binding (zone -> areaId etc.) is the ToolSchema concern (spec §3).
                val argument = cmd.arguments.values.singleOrNull()
                    ?: return failureResultFor(
                        cmd.commandId, cmd.correlationId, now,
                        validationError(
                            "executeCommand: adapter expects exactly one argument for a write " +
                                "command (got ${cmd.arguments.size})",
                            cmd.correlationId,
                        ),
                    )
                if (!binding.writable) {
                    return failureResultFor(
                        cmd.commandId, cmd.correlationId, now,
                        capabilityError(
                            "executeCommand: capability '${binding.capabilityId}' is not writable",
                            cmd.correlationId,
                        ),
                    )
                }
                if (!argument.conformsTo(binding.dataType)) {
                    return failureResultFor(
                        cmd.commandId, cmd.correlationId, now,
                        validationError(
                            "executeCommand: argument $argument does not type-conform to " +
                                "${binding.dataType.wire} of '${binding.capabilityId}'",
                            cmd.correlationId,
                        ),
                    )
                }
                val nativeValue = try {
                    toNativeValue(argument, binding)
                } catch (error: VehicleAdapterException) {
                    return failureResultFor(cmd.commandId, cmd.correlationId, now, error.error)
                }
                requireWritableArea(binding, context = "executeCommand(write)", correlationId = cmd.correlationId)
                    ?.let { return failureResultFor(cmd.commandId, cmd.correlationId, now, it) }
                return try {
                    managerProvider().setProperty(
                        nativeClassFor(binding.dataType),
                        binding.propertyId,
                        binding.areaId,
                        nativeValue,
                    )
                    VehicleCommandResult(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        commandId = cmd.commandId,
                        correlationId = cmd.correlationId,
                        outcome = CommandOutcome.REPORTED_SUCCESS,
                        reportedValue = argument,
                        errorRef = null,
                        timestamp = now,
                    )
                } catch (error: Exception) {
                    failureResultFor(
                        cmd.commandId, cmd.correlationId, now,
                        mapWriteError(error, binding, cmd.correlationId),
                    )
                }
            }
        }
    }

    // ---- state snapshot ----

    override fun getVehicleState(): VehicleStateSnapshot {
        val exposedAreas = exposedAreaIds(context = "getVehicleState")
        val snapshot = LinkedHashMap<String, VehicleState>()
        for (binding in capabilityCatalog.bindings) {
            // ADR-131: the snapshot covers what discovery reports as supported, so one binding at an
            // area the vehicle does not expose cannot fail the read of every other property.
            if (!isDiscoveredSupported(binding, exposedAreas)) continue
            // Fail-closed: a single failing read fails the whole snapshot. Silently omitting
            // the property would fabricate a "fresh vehicle view" that lies by omission; a
            // partial-snapshot shape would need contract support (flagged in the report).
            val value = readValueThroughManager(binding, context = "getVehicleState")
            val observedAt = lastReadTimestampNanos(binding)
            snapshot[binding.capabilityId] = VehicleState(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                propertyId = binding.capabilityId,
                // The adapter does not own desired/verified — those views belong to the
                // state manager and verification engine upstream (Part 19, ADR-011).
                desired = null,
                current = value,
                reported = value,
                verified = null,
                consistent = true,
                freshness = observedAt,
                // The adapter never models staleness; stale-state fixtures are layered on
                // top by the test architecture, not inside this adapter (same as the mock).
                status = StateStatus.FRESH,
            )
        }
        return snapshot
    }

    // ---- driving state ----

    /**
     * ADR-062: the platform's distraction-optimization answer through [AaosUxModeBinding] —
     * a per-call read of `CarUxRestrictionsManager`, never throwing, UNKNOWN on any absence
     * or failure. Never inferred from gear or speed (the platform's own service owns that
     * derivation).
     */
    override fun drivingState(): UxMode = uxModeBinding.current()

    /**
     * ADR-063: the transition-observing stream. First access starts the listener binding
     * (read-then-register through the [UxModeLifecycleSource]); without a source the stream
     * tracks the per-call reads, so it can lag a transition only until the next read — never
     * answer a value no observation produced.
     */
    override val drivingStateUpdates: StateFlow<UxMode>
        get() = uxModeBinding.start()

    // ---- internals: access checks ----

    /** The set of property ids the vehicle actually exposes (fail-closed on discovery failure). */
    private fun exposedPropertyIds(context: String): Set<Int> = exposedAreaIds(context).keys

    /**
     * Each exposed property's area ids (fail-closed on discovery failure). CarService leaves out what
     * this caller may not access, so a property missing here is absent OR not permitted: the list
     * alone cannot say which, and nothing downstream may claim it can.
     */
    private fun exposedAreaIds(context: String): Map<Int, Set<Int>> = try {
        managerProvider().getPropertyList()
            .groupBy { it.propertyId }
            .mapValues { (_, configs) -> configs.flatMap { it.areaIds.asIterable() }.toSet() }
    } catch (error: Exception) {
        throw VehicleAdapterException(
            vehicleError(
                type = ErrorType.VEHICLE_ERROR,
                detail = "$context: capability discovery failed: ${error::class.simpleName}: ${error.message}",
                correlationId = null,
            ),
        )
    }

    private fun requireBinding(id: String, context: String): AaosCapabilityCatalog.Binding =
        capabilityCatalog.bindingForCapability(id)
            ?: throw VehicleAdapterException(
                capabilityError("$context: unknown capability/property '$id'", correlationId = null),
            )

    /** CAPABILITY_ERROR when the catalog's property is not exposed by this vehicle. */
    private fun requireExposed(
        binding: AaosCapabilityCatalog.Binding,
        context: String,
    ): VehicleError? {
        val exposed = exposedPropertyIds(context)
        if (binding.propertyId in exposed) return null
        return capabilityError(
            "$context: property ${binding.propertyId}/${binding.areaId} is not exposed by " +
                "this vehicle ('${binding.capabilityId}' discovered as unsupported)",
            correlationId = null,
        )
    }

    /**
     * ADR-131: a write goes to exactly one area, so a writable binding is supported only where the
     * vehicle exposes THAT area. Read-only telemetry keeps the property-level answer.
     */
    private fun isDiscoveredSupported(
        binding: AaosCapabilityCatalog.Binding,
        exposedAreas: Map<Int, Set<Int>>,
    ): Boolean {
        val areas = exposedAreas[binding.propertyId] ?: return false
        return !binding.writable || binding.areaId in areas
    }

    /**
     * ADR-131: the reason a write may not proceed, or null. CAPABILITY_ERROR unless the vehicle
     * exposes [binding]'s property AT its area, so a wrong area is named as one instead of reaching
     * the manager and coming back as an argument error. A failed discovery is returned rather than
     * thrown: the port promises that a write-path failure is a REPORTED_FAILURE result.
     */
    private fun requireWritableArea(
        binding: AaosCapabilityCatalog.Binding,
        context: String,
        correlationId: UUID,
    ): VehicleError? {
        val exposedAreas = try {
            exposedAreaIds(context)
        } catch (error: VehicleAdapterException) {
            return error.error
        }
        val areas = exposedAreas[binding.propertyId]
            ?: return capabilityError(
                "$context: property ${binding.propertyId}/${binding.areaId} is not exposed by " +
                    "this vehicle ('${binding.capabilityId}' discovered as unsupported)",
                correlationId,
            )
        if (binding.areaId in areas) return null
        return capabilityError(
            "$context: property ${binding.propertyId} ('${binding.capabilityId}') is exposed at " +
                "areas ${areas.joinToString()}, not at the binding's area ${binding.areaId}",
            correlationId,
        )
    }

    // ---- internals: reads/writes through the manager ----

    private fun readValueThroughManager(
        binding: AaosCapabilityCatalog.Binding,
        context: String,
        correlationId: UUID? = null,
    ): Value {
        val manager = managerProvider()
        val carValue = try {
            manager.getProperty(nativeClassFor(binding.dataType), binding.propertyId, binding.areaId)
        } catch (error: Exception) {
            throw mapToReadException(error, binding, context, correlationId)
        }
        if (carValue.status != CarPropertyValue.STATUS_AVAILABLE) {
            throw VehicleAdapterException(
                vehicleError(
                    type = ErrorType.VEHICLE_ERROR,
                    detail = "$context: property ${binding.propertyId}/${binding.areaId} reported " +
                        "status ${carValue.status} (not AVAILABLE)",
                    correlationId = correlationId,
                ),
            )
        }
        val value = toDomainValue(carValue.getValue(), binding, context)
        lastReadTimestampNanosByBinding[binding.capabilityId] = carValue.getTimestamp()
        return value
    }

    /** Nanos-timestamp of the most recent raw read, for VehicleState.freshness. */
    private fun lastReadTimestampNanos(binding: AaosCapabilityCatalog.Binding): Instant =
        lastReadTimestampNanosByBinding[binding.capabilityId]
            ?.let { Instant.ofEpochMilli(it / 1_000_000) }
            ?: clock()

    private val lastReadTimestampNanosByBinding: MutableMap<String, Long> = mutableMapOf()

    // ---- internals: error mapping (fail-closed, onto the pinned taxonomy) ----

    /**
     * Read-path failure mapping: exceptions surface as [VehicleAdapterException]. A
     * command-bound read (executeCommand GET) passes the command's [correlationId] so the
     * produced VehicleError stays correlation-linked like the write path; context reads
     * without a command pass null.
     */
    private fun mapToReadException(
        error: Exception,
        binding: AaosCapabilityCatalog.Binding,
        context: String,
        correlationId: UUID? = null,
    ): VehicleAdapterException = when (error) {
        is VehicleAdapterException -> error
        is PropertyAccessDeniedSecurityException -> VehicleAdapterException(
            permissionError(
                "$context: access to property ${binding.propertyId}/${binding.areaId} denied " +
                    "by CarService ('${binding.capabilityId}')",
                correlationId,
            ),
        )
        is PropertyNotAvailableAndRetryException, is PropertyNotAvailableException -> VehicleAdapterException(
            vehicleError(
                type = ErrorType.VEHICLE_ERROR,
                detail = "$context: property ${binding.propertyId}/${binding.areaId} is not " +
                    "available ('${binding.capabilityId}')",
                correlationId = correlationId,
            ),
        )
        is CarInternalErrorException -> VehicleAdapterException(
            vehicleError(
                type = ErrorType.VEHICLE_ERROR,
                detail = "$context: CarService internal error for property " +
                    "${binding.propertyId}/${binding.areaId} ('${binding.capabilityId}')",
                correlationId = correlationId,
            ),
        )
        is IllegalArgumentException -> VehicleAdapterException(
            validationError(
                "$context: invalid argument for property ${binding.propertyId}/${binding.areaId} " +
                    "('${binding.capabilityId}'): ${error.message}",
                correlationId,
            ),
        )
        else -> VehicleAdapterException(
            vehicleError(
                type = ErrorType.VEHICLE_ERROR,
                detail = "$context: unexpected failure for property " +
                    "${binding.propertyId}/${binding.areaId} ('${binding.capabilityId}'): " +
                    "${error::class.simpleName}: ${error.message}",
                correlationId = correlationId,
            ),
        )
    }

    /** Write-path failure mapping: exceptions surface as REPORTED_FAILURE results. */
    private fun mapWriteError(
        error: Exception,
        binding: AaosCapabilityCatalog.Binding,
        correlationId: UUID?,
    ): VehicleError = when (error) {
        is VehicleAdapterException -> error.error
        is PropertyAccessDeniedSecurityException -> permissionError(
            "setProperty: access to property ${binding.propertyId}/${binding.areaId} denied " +
                "by CarService ('${binding.capabilityId}')",
            correlationId,
        )
        is PropertyNotAvailableAndRetryException, is PropertyNotAvailableException -> vehicleError(
            type = ErrorType.VEHICLE_ERROR,
            detail = "setProperty: property ${binding.propertyId}/${binding.areaId} is not " +
                "available ('${binding.capabilityId}')",
            correlationId = correlationId,
        )
        is CarInternalErrorException -> vehicleError(
            type = ErrorType.VEHICLE_ERROR,
            detail = "setProperty: CarService internal error for property " +
                "${binding.propertyId}/${binding.areaId} ('${binding.capabilityId}')",
            correlationId = correlationId,
        )
        is IllegalArgumentException -> validationError(
            "setProperty: invalid argument for property ${binding.propertyId}/${binding.areaId} " +
                "('${binding.capabilityId}'): ${error.message}",
            correlationId,
        )
        else -> vehicleError(
            type = ErrorType.VEHICLE_ERROR,
            detail = "setProperty: unexpected failure for property " +
                "${binding.propertyId}/${binding.areaId} ('${binding.capabilityId}'): " +
                "${error::class.simpleName}: ${error.message}",
            correlationId = correlationId,
        )
    }

    private fun newError(type: ErrorType, detail: String, correlationId: UUID?): VehicleError {
        val error = VehicleError(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            errorId = idGenerator(),
            type = type,
            // Logged only, never shown to the user (Part 21 propagation rule).
            internalDetail = detail,
            userTemplateKey = "error.${type.name.lowercase()}",
            correlationId = correlationId,
            layer = ErrorLayer.L8,
            timestamp = clock(),
        )
        synchronized(lock) { recentErrors.add(error) }
        return error
    }

    /**
     * Emits [error] onto [subscriptionErrors] (ADR-019 D1). The SharedFlow carries an
     * extra buffer sized like the event stream so emissions from CarService callbacks
     * succeed without suspending collectors; the same buffer-exhaustion caveat as
     * [_events] applies (recorded once there — no replay guarantee beyond SharedFlow
     * defaults per ADR-019 D1).
     *
     * Buffer exhaustion (ADR-019 D1): the drop itself is contract-legal — D1 disclaims
     * buffer/replay guarantees — but it is never SILENT: a failed [tryEmitSubscriptionError]
     * increments [droppedSubscriptionErrorCount] (observable, monotonic). Unlike the
     * JVM-runnable [MockVehicleAdapter] (which throws on exhaustion), this adapter cannot
     * throw here: it runs inside CarService-provided callbacks
     * ([CarPropertyEventCallback.onErrorEvent] / [CarPropertyEventCallback.onChangeEvent]),
     * and an exception escaping a CarService callback would crash the caller's process —
     * a far worse failure than a counted, diagnostic-observable drop. The value flow and
     * the last-known-good value are untouched either way.
     */
    private fun emitSubscriptionError(error: VehicleError) {
        if (!tryEmitSubscriptionError(error)) {
            synchronized(lock) { droppedSubscriptionErrors += 1 }
        }
    }

    private fun capabilityError(detail: String, correlationId: UUID?): VehicleError =
        newError(ErrorType.CAPABILITY_ERROR, detail, correlationId)

    private fun permissionError(detail: String, correlationId: UUID?): VehicleError =
        newError(ErrorType.PERMISSION_ERROR, detail, correlationId)

    private fun validationError(detail: String, correlationId: UUID?): VehicleError =
        newError(ErrorType.VALIDATION_ERROR, detail, correlationId)

    private fun vehicleError(type: ErrorType, detail: String, correlationId: UUID?): VehicleError =
        newError(type, detail, correlationId)

    private fun failureResultFor(
        commandId: UUID,
        correlationId: UUID,
        now: Instant,
        error: VehicleError,
    ): VehicleCommandResult = VehicleCommandResult(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = commandId,
        correlationId = correlationId,
        outcome = CommandOutcome.REPORTED_FAILURE,
        reportedValue = null,
        errorRef = error.errorId,
        timestamp = now,
    )

    // ---- internals: value conversion (fail-closed, no defaults) ----

    /**
     * Raw VHAL value -> domain [Value]; anything unmappable — including a value whose type
     * does not conform to the binding's declared [AaosCapabilityCatalog.Binding.dataType]
     * (e.g. a String payload arriving on a FLOAT capability through a change callback) — is
     * a VEHICLE_ERROR, never a guess. The manager's typed getProperty call protects the
     * read path; this declared-type check is what keeps the CALLBACK path (onChangeEvent),
     * where no class check exists, from flowing a mistyped Value into :domain.
     */
    private fun toDomainValue(raw: Any?, binding: AaosCapabilityCatalog.Binding, context: String): Value {
        val value = when (raw) {
            is Float -> Value.NumberValue(raw.toDouble())
            is Double -> Value.NumberValue(raw)
            is Int -> Value.NumberValue(raw.toDouble())
            is Long -> Value.NumberValue(raw.toDouble())
            is Short -> Value.NumberValue(raw.toDouble())
            is Byte -> Value.NumberValue(raw.toDouble())
            is Boolean -> Value.BooleanValue(raw)
            is String -> Value.StringValue(raw)
            null -> throw VehicleAdapterException(
                vehicleError(
                    type = ErrorType.VEHICLE_ERROR,
                    detail = "$context: null value from property ${binding.propertyId} " +
                        "('${binding.capabilityId}') — VHAL values are never null when AVAILABLE",
                    correlationId = null,
                ),
            )
            else -> throw VehicleAdapterException(
                vehicleError(
                    type = ErrorType.VEHICLE_ERROR,
                    detail = "$context: unsupported value type ${raw::class.simpleName} from " +
                        "property ${binding.propertyId} ('${binding.capabilityId}')",
                    correlationId = null,
                ),
            )
        }
        // Fail-closed declared-type conformance (same rule as the write path): a raw payload
        // that wraps into the wrong domain Value type must never cross into :domain.
        if (!value.conformsTo(binding.dataType)) {
            throw VehicleAdapterException(
                vehicleError(
                    type = ErrorType.VEHICLE_ERROR,
                    detail = "$context: value $value (${raw::class.simpleName}) does not conform " +
                        "to declared dataType ${binding.dataType.wire} of " +
                        "'${binding.capabilityId}'",
                    correlationId = null,
                ),
            )
        }
        return value
    }

    /** Domain [Value] -> raw VHAL value for the binding's declared data type. */
    private fun toNativeValue(value: Value, binding: AaosCapabilityCatalog.Binding): Any =
        when (binding.dataType) {
            CapabilityDataType.FLOAT ->
                (value as? Value.NumberValue)?.v?.toFloat()
                    ?: throw VehicleAdapterException(
                        validationError(
                            "toNativeValue: $value is not a number for FLOAT property " +
                                "${binding.propertyId}",
                            correlationId = null,
                        ),
                    )

            CapabilityDataType.INT -> {
                val number = (value as? Value.NumberValue)?.v
                    ?: throw VehicleAdapterException(
                        validationError(
                            "toNativeValue: $value is not a number for INT property " +
                                "${binding.propertyId}",
                            correlationId = null,
                        ),
                    )
                if (number % 1.0 != 0.0) {
                    throw VehicleAdapterException(
                        validationError(
                            "toNativeValue: $number is non-integral for INT property " +
                                "${binding.propertyId}",
                            correlationId = null,
                        ),
                    )
                }
                number.toInt()
            }

            CapabilityDataType.BOOLEAN ->
                (value as? Value.BooleanValue)?.v
                    ?: throw VehicleAdapterException(
                        validationError(
                            "toNativeValue: $value is not a boolean for BOOLEAN property " +
                                "${binding.propertyId}",
                            correlationId = null,
                        ),
                    )

            CapabilityDataType.ENUM ->
                (value as? Value.StringValue)?.v
                    ?: throw VehicleAdapterException(
                        validationError(
                            "toNativeValue: $value is not a string for ENUM property " +
                                "${binding.propertyId}",
                            correlationId = null,
                        ),
                    )
        }

    /**
     * The Class argument the real CarPropertyManager API requires per property type.
     *
     * The platform's `getProperty(Class,II)` does an IDENTITY check — `value.getClass()
     * != clazz` — against the BOXED runtime class of the VHAL value, and it prints the
     * class the CALLER passed as "Expected". Measured on the API-35 automotive image
     * (AAI5.260516.001.A1, emulator-5554, 2026-10-03): passing the primitive class threw
     * `Invalid property type. Expected: float, but was: class java.lang.Float` from the
     * subscription seed read, and an uncaught throw there killed the process. Kotlin's
     * `Float::class.java` IS the primitive (`Float.TYPE`) — unlike Java's `Float.class` —
     * so the FLOAT/BOOLEAN entries must use the `.javaObjectType` (boxed) class to match
     * the `Float`/`Boolean` instances the VHAL actually returns. INT was already boxed
     * (`Integer`), which is why speed was the only property that crashed.
     */
    private fun nativeClassFor(dataType: CapabilityDataType): Class<*> =
        when (dataType) {
            CapabilityDataType.FLOAT -> Float::class.javaObjectType
            CapabilityDataType.INT -> Integer::class.java
            CapabilityDataType.BOOLEAN -> Boolean::class.javaObjectType
            CapabilityDataType.ENUM -> String::class.java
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
