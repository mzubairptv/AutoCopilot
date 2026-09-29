package com.aurocopilot.vehicleintegration

import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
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
import com.aurocopilot.domain.Value.BooleanValue
import com.aurocopilot.domain.Value.NumberValue
import com.aurocopilot.domain.conformsTo
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sprint 1 deterministic vehicle backend (roadmap §19): a pure-Kotlin [VehicleAdapter]
 * implementation with no Android/AAOS dependency, so the whole deterministic core is
 * testable fast and without an emulator (Phase 0.2 Part 26 "Domain Tests" rung).
 *
 * Behaviour model (deterministic, no randomness):
 *  - A fixed capability set aligned with the MVP capability references in contract spec §3.1
 *    (HVAC temperature / power / fan, audio volume). Grantability is `true` — the docs
 *    sanction "mock: yes" for the mock (Phase 0 Refinement §9).
 *  - Successful writes take effect immediately: `current`/`reported` update, a
 *    [VehicleEvent] is emitted, freshness advances. `verified` stays `null`: an adapter
 *    never self-verifies — only the verification engine's observed outcome (spec §8) may
 *    license success wording, so the mock must not manufacture it.
 *  - Read-path failures throw [VehicleAdapterException] carrying a structured
 *    [VehicleError]; write-path failures return `REPORTED_FAILURE` results (Part 21 shapes).
 *  - `cmd.timeout` is accepted but not simulated: TIMEOUT outcomes are produced by the
 *    command lifecycle (roadmap §20, Sprint 2), not by this mock.
 *
 * Mock-only harness surface (not part of the pinned VehicleAdapter contract, spec §12):
 * [events], [recentErrorsSnapshot], [injectSubscriptionError] (ADR-019 D1 scripting), and
 * [scriptDrivingState] (ADR-062 scripting: DRIVING/PARKED/UNKNOWN) exist so fixtures can
 * observe emitted events, the structured errors behind `errorRef` values,
 * subscription-error scenarios, and driving-state scenarios.
 *
 * @param clock injectable time source for deterministic tests
 * @param idGenerator injectable UUID source for deterministic tests
 */
class MockVehicleAdapter(
    capabilities: List<VehicleCapability> = DEFAULT_CAPABILITIES,
    initialValues: Map<String, Value> = DEFAULT_INITIAL_VALUES,
    private val clock: () -> Instant = { Instant.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
) : VehicleAdapter {

    private val lock = Any()

    private val capabilitiesById: LinkedHashMap<String, VehicleCapability> =
        LinkedHashMap<String, VehicleCapability>().apply {
            for (capability in capabilities) {
                val previous = put(capability.id, capability)
                require(previous == null) {
                    "Duplicate mock capability id '${capability.id}'"
                }
            }
        }

    private val currentValues: LinkedHashMap<String, Value> = LinkedHashMap<String, Value>().apply {
        for (id in capabilitiesById.keys) {
            val seed = initialValues[id] ?: mockSeedValue(capabilitiesById.getValue(id))
            put(id, seed)
        }
    }

    private val desiredValues: LinkedHashMap<String, Value> = LinkedHashMap()

    private val lastUpdate: LinkedHashMap<String, Instant> = LinkedHashMap<String, Instant>().apply {
        val now = clock()
        for (id in capabilitiesById.keys) put(id, now)
    }

    private val propertyFlows: Map<String, MutableStateFlow<Value>> =
        currentValues.mapValues { (_, value) -> MutableStateFlow(value) }

    private val _events =
        MutableSharedFlow<VehicleEvent>(replay = 0, extraBufferCapacity = EVENT_BUFFER_CAPACITY)

    /**
     * ADR-019 D1: subscription-lifecycle and delivery errors ride this dedicated stream.
     * Scripted via [injectSubscriptionError]; an emission here NEVER touches the value
     * flows or [currentValues] — the last-known-good value is retained and stays readable
     * via [getProperty].
     */
    private val _subscriptionErrors =
        MutableSharedFlow<VehicleError>(replay = 0, extraBufferCapacity = EVENT_BUFFER_CAPACITY)

    private val recentErrors: MutableList<VehicleError> = mutableListOf()

    /**
     * ADR-062: the scripted driving state. Default [UxMode.UNKNOWN] — the mock models an
     * adapter with no driving-state source until a test scripts one, and UNKNOWN is the
     * fail-closed member (absence is not a parked car). Guarded by [lock].
     */
    private var drivingStateMode: UxMode = UxMode.UNKNOWN

    /** Mock-only: successful property changes emitted as [VehicleEvent]s (correlationId null: unsolicited). */
    val events: Flow<VehicleEvent> get() = _events

    /** Mock-only: structured errors behind `errorRef` values returned in [VehicleCommandResult]s. */
    fun recentErrorsSnapshot(): List<VehicleError> = synchronized(lock) { recentErrors.toList() }

    override fun getCapabilities(): List<VehicleCapability> =
        synchronized(lock) { capabilitiesById.values.toList() }

    override fun getProperty(id: String): Value {
        synchronized(lock) {
            requireTracked(id, context = "getProperty")
            return currentValues.getValue(id)
        }
    }

    override fun subscribeToProperty(id: String): Flow<Value> {
        synchronized(lock) {
            requireTracked(id, context = "subscribeToProperty")
            return propertyFlows.getValue(id)
        }
    }

    override val subscriptionErrors: SharedFlow<VehicleError>
        get() = _subscriptionErrors

    override fun drivingState(): UxMode = synchronized(lock) { drivingStateMode }

    /**
     * ADR-063: the mock's transition stream — a mock has no connection to lose, so its
     * stream says exactly what [scriptDrivingState] scripted, defaulting to the port's
     * UNKNOWN answer (fail-closed, absence is not a parked car).
     */
    override val drivingStateUpdates: StateFlow<UxMode>
        get() = drivingStateUpdatesView

    /** The flow behind [drivingStateUpdates]; seeded from the same UNKNOWN default. */
    private val _drivingStateUpdates = MutableStateFlow(UxMode.UNKNOWN)

    /** Stable read-only view: collectors get an identity-stable [StateFlow]. */
    private val drivingStateUpdatesView = _drivingStateUpdates.asStateFlow()

    /**
     * Mock-only harness surface (ADR-062/063 test scripting): sets what [drivingState]
     * answers AND publishes it on [drivingStateUpdates], so a scripted transition is
     * observable through both ports exactly as a real one would be — DRIVING, PARKED,
     * or UNKNOWN. Never throws, exactly like the port contract.
     */
    fun scriptDrivingState(mode: UxMode) {
        synchronized(lock) { drivingStateMode = mode }
        _drivingStateUpdates.value = mode
    }

    /**
     * Mock-only harness surface (ADR-019 D1 test scripting): emits a subscription error for
     * the already-tracked property [propertyId] onto [subscriptionErrors]. Fail-closed:
     *
     *  - an unknown property id throws [VehicleAdapterException] (the mock never invents a
     *    property that was not subscribed/discovered);
     *  - the value flow and stored value are deliberately untouched — a subscription error
     *    NEVER fabricates a Value (last-known-good retained);
     *  - a failed emission (error-stream buffer exhausted) throws rather than silently
     *    dropping the error (Part 21 no-silent-failure invariant).
     *
     * @param type the canonical error type — defaults to [ErrorType.VEHICLE_ERROR]
     */
    fun injectSubscriptionError(
        propertyId: String,
        detail: String,
        type: ErrorType = ErrorType.VEHICLE_ERROR,
        correlationId: UUID? = null,
    ) {
        val error: VehicleError
        synchronized(lock) {
            requireTracked(propertyId, context = "injectSubscriptionError")
            error = newError(
                type = type,
                detail = "injectSubscriptionError(${propertyId}): $detail",
                correlationId = correlationId,
            )
        }
        if (!_subscriptionErrors.tryEmit(error)) {
            throw IllegalStateException(
                "MockVehicleAdapter: subscription-error emission for '$propertyId' was " +
                    "dropped (error-stream buffer exhausted) — refusing to fail silently"
            )
        }
    }

    override fun setProperty(id: String, value: Value): VehicleCommandResult {
        val commandId = idGenerator()
        val correlationId = idGenerator()
        val now = clock()
        synchronized(lock) {
            val failure = failureResultForWrite(id, value, context = "setProperty")
            if (failure != null) return failure(commandId, correlationId, now)

            applyWrite(id, value, now)
            return VehicleCommandResult(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                commandId = commandId,
                correlationId = correlationId,
                outcome = CommandOutcome.REPORTED_SUCCESS,
                reportedValue = value,
                errorRef = null,
                timestamp = now,
            )
        }
    }

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult {
        val now = clock()
        synchronized(lock) {
            val capability = capabilitiesById[cmd.capability]
            if (capability == null) {
                return reportFailure(
                    commandId = cmd.commandId,
                    correlationId = cmd.correlationId,
                    now = now,
                    error = newError(
                        type = ErrorType.CAPABILITY_ERROR,
                        detail = "executeCommand: unknown capability '${cmd.capability}'",
                        correlationId = cmd.correlationId,
                    ),
                )
            }

            when (cmd.action) {
                CommandAction.GET -> {
                    if (!capability.readable) {
                        return reportFailure(
                            commandId = cmd.commandId,
                            correlationId = cmd.correlationId,
                            now = now,
                            error = newError(
                                type = ErrorType.CAPABILITY_ERROR,
                                detail = "executeCommand: capability '${capability.id}' is not readable",
                                correlationId = cmd.correlationId,
                            ),
                        )
                    }
                    return VehicleCommandResult(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        commandId = cmd.commandId,
                        correlationId = cmd.correlationId,
                        outcome = CommandOutcome.REPORTED_SUCCESS,
                        reportedValue = currentValues.getValue(capability.id),
                        errorRef = null,
                        timestamp = now,
                    )
                }

                CommandAction.SET, CommandAction.EXECUTE -> {
                    // The mock maps a write command onto its single bound argument; per-tool
                    // argument binding/validation is the Sprint 2 ToolSchema concern (spec §3).
                    val argument = cmd.arguments.values.singleOrNull()
                    if (argument == null) {
                        return reportFailure(
                            commandId = cmd.commandId,
                            correlationId = cmd.correlationId,
                            now = now,
                            error = newError(
                                type = ErrorType.VALIDATION_ERROR,
                                detail = "executeCommand: mock expects exactly one argument " +
                                    "for a write command (got ${cmd.arguments.size})",
                                correlationId = cmd.correlationId,
                            ),
                        )
                    }
                    val failure =
                        failureResultForWrite(capability.id, argument, context = "executeCommand")
                    if (failure != null) return failure(cmd.commandId, cmd.correlationId, now)

                    applyWrite(capability.id, argument, now)
                    return VehicleCommandResult(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        commandId = cmd.commandId,
                        correlationId = cmd.correlationId,
                        outcome = CommandOutcome.REPORTED_SUCCESS,
                        reportedValue = argument,
                        errorRef = null,
                        timestamp = now,
                    )
                }
            }
        }
    }

    override fun getVehicleState(): VehicleStateSnapshot {
        synchronized(lock) {
            val snapshot = LinkedHashMap<String, VehicleState>()
            for (id in capabilitiesById.keys) {
                val current = currentValues.getValue(id)
                snapshot[id] = VehicleState(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    propertyId = id,
                    desired = desiredValues[id],
                    current = current,
                    // The mock vehicle reports back immediately on write; a lagging/inconsistent
                    // reported view is a Fake-VHAL scenario (Sprint 3), not a mock one.
                    reported = current,
                    // An adapter never self-verifies: only the verification engine's observed
                    // outcome (spec §8) may populate `verified` upstream.
                    verified = null,
                    consistent = true,
                    freshness = lastUpdate.getValue(id),
                    // The deterministic mock never models staleness; stale-state fixtures are
                    // layered on top by the test architecture, not inside this adapter.
                    status = StateStatus.FRESH,
                )
            }
            return snapshot
        }
    }

    // ---- internals ----

    /**
     * Shared write-validation used by [setProperty] and [executeCommand]. Returns a function
     * producing the REPORTED_FAILURE result when the write must be rejected, `null` when the
     * write may proceed.
     */
    private fun failureResultForWrite(
        id: String,
        value: Value,
        context: String,
    ): ((commandId: UUID, correlationId: UUID, now: Instant) -> VehicleCommandResult)? {
        val capability = capabilitiesById[id]
            ?: return { commandId, correlationId, now ->
                reportFailure(
                    commandId, correlationId, now,
                    newError(
                        type = ErrorType.CAPABILITY_ERROR,
                        detail = "$context: unknown capability/property '$id'",
                        correlationId = correlationId,
                    ),
                )
            }
        if (!capability.writable) {
            return { commandId, correlationId, now ->
                reportFailure(
                    commandId, correlationId, now,
                    newError(
                        type = ErrorType.CAPABILITY_ERROR,
                        detail = "$context: capability '${capability.id}' is not writable",
                        correlationId = correlationId,
                    ),
                )
            }
        }
        if (!value.conformsTo(capability.dataType)) {
            return { commandId, correlationId, now ->
                reportFailure(
                    commandId, correlationId, now,
                    newError(
                        type = ErrorType.VALIDATION_ERROR,
                        detail = "$context: value $value does not type-conform to " +
                            "${capability.dataType.wire} of '${capability.id}'",
                        correlationId = correlationId,
                    ),
                )
            }
        }
        return null
    }

    /** Precondition: caller holds [lock] and has validated the write. */
    private fun applyWrite(id: String, value: Value, now: Instant) {
        currentValues[id] = value
        desiredValues[id] = value
        lastUpdate[id] = now
        propertyFlows.getValue(id).value = value
        val event = VehicleEvent(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            eventId = idGenerator(),
            propertyId = id,
            value = value,
            // setProperty/executeCommand ACKs are not the command's verification signal
            // (spec §6: correlationId is present only for a known command's verification
            // signal; the pinned adapter interface passes no command identity here).
            correlationId = null,
            timestamp = now,
        )
        _events.tryEmit(event)
    }

    private fun requireTracked(id: String, context: String) {
        if (id !in capabilitiesById) {
            throw VehicleAdapterException(
                newError(
                    type = ErrorType.CAPABILITY_ERROR,
                    detail = "$context: unknown capability/property '$id'",
                    correlationId = null,
                )
            )
        }
    }

    private fun newError(type: ErrorType, detail: String, correlationId: UUID?): VehicleError {
        val error = VehicleError(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            errorId = idGenerator(),
            type = type,
            // Logged only, never shown to the user (Part 21).
            internalDetail = detail,
            userTemplateKey = "error.${type.name.lowercase()}",
            correlationId = correlationId,
            layer = ErrorLayer.L8,
            timestamp = clock(),
        )
        synchronized(lock) { recentErrors.add(error) }
        return error
    }

    private fun reportFailure(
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

    private fun mockSeedValue(capability: VehicleCapability): Value = when (capability.dataType) {
        CapabilityDataType.FLOAT, CapabilityDataType.INT -> NumberValue(0.0)
        CapabilityDataType.BOOLEAN -> BooleanValue(false)
        CapabilityDataType.ENUM -> Value.StringValue("UNSET")
    }

    companion object {
        private const val EVENT_BUFFER_CAPACITY = 64

        /**
         * Capability ids exactly as referenced by the MVP tool catalog (contract spec §3.1);
         * the catalog itself (Tool/ToolSchema records) is Sprint 2 scope and is not built here.
         */
        val DEFAULT_CAPABILITIES: List<VehicleCapability> = listOf(
            VehicleCapability(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = "HVAC_TEMPERATURE_CONTROL",
                category = "HVAC",
                readable = true,
                writable = true,
                supported = true,
                protectionLevel = ProtectionLevel.NORMAL,
                safetyLevel = SafetyLevel.NON_CRITICAL,
                grantableToThisApp = true, // Phase 0 Refinement §9: "mock: yes"
                dataType = CapabilityDataType.FLOAT,
                unit = null,
                source = CapabilitySource.SYSTEM,
            ),
            VehicleCapability(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = "HVAC_POWER_CONTROL",
                category = "HVAC",
                readable = true,
                writable = true,
                supported = true,
                protectionLevel = ProtectionLevel.NORMAL,
                safetyLevel = SafetyLevel.NON_CRITICAL,
                grantableToThisApp = true,
                dataType = CapabilityDataType.BOOLEAN,
                unit = null,
                source = CapabilitySource.SYSTEM,
            ),
            VehicleCapability(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = "HVAC_FAN_CONTROL",
                category = "HVAC",
                readable = true,
                writable = true,
                supported = true,
                protectionLevel = ProtectionLevel.NORMAL,
                safetyLevel = SafetyLevel.NON_CRITICAL,
                grantableToThisApp = true,
                dataType = CapabilityDataType.INT,
                unit = null,
                source = CapabilitySource.SYSTEM,
            ),
            VehicleCapability(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = "AUDIO_VOLUME_CONTROL",
                category = "AUDIO",
                readable = true,
                writable = true,
                supported = true,
                protectionLevel = ProtectionLevel.NORMAL,
                safetyLevel = SafetyLevel.NON_CRITICAL,
                grantableToThisApp = true,
                dataType = CapabilityDataType.INT,
                unit = null,
                source = CapabilitySource.SYSTEM,
            ),
        )

        /**
         * Arbitrary-but-deterministic mock seeds (temperature 22.0 in the doc's canonical
         * example units, volume 20/100); tests inject their own via [initialValues].
         */
        val DEFAULT_INITIAL_VALUES: Map<String, Value> = mapOf(
            "HVAC_TEMPERATURE_CONTROL" to NumberValue(22.0),
            "HVAC_POWER_CONTROL" to BooleanValue(false),
            "HVAC_FAN_CONTROL" to NumberValue(0.0),
            "AUDIO_VOLUME_CONTROL" to NumberValue(20.0),
        )
    }
}
