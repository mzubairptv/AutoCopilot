package com.aurocopilot.agent

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.agent.context.ConversationContext
import com.aurocopilot.agent.conversation.ConversationTurnSummary
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.VehicleStateSnapshot
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** Deterministic millisecond clock (Sprint 3 test-support pattern, re-declared here so
 *  :agent keeps its TEST classpath free of a :vehicle-integration edge — ADR-019 D3
 *  pinned test edges only between :tooling and :vehicle-integration; :agent gets none). */
internal class DeterministicClock(startMillis: Long = 1_700_000_000_000L) {
    private var millis: Long = startMillis
    fun tick(): Instant = Instant.ofEpochMilli(millis).also { millis += 1 }
}

/** Deterministic UUID source (counter-based, unique within the process). */
internal class SequentialIds {
    private var counter: Long = 0
    fun next(): UUID = UUID(0x4A6E000000000000L + counter, counter).also { counter += 1 }
}

/** Four capabilities mirroring the MVP surface (HVAC temperature/power/fan + audio volume). */
internal fun defaultCapabilities(): List<VehicleCapability> = listOf(
    capability("HVAC_TEMPERATURE_CONTROL", "HVAC", CapabilityDataType.FLOAT),
    capability("HVAC_POWER_CONTROL", "HVAC", CapabilityDataType.BOOLEAN),
    capability("HVAC_FAN_CONTROL", "HVAC", CapabilityDataType.INT),
    capability("AUDIO_VOLUME_CONTROL", "AUDIO", CapabilityDataType.INT),
)

private fun capability(id: String, category: String, dataType: CapabilityDataType) =
    VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = category,
        readable = true,
        writable = true,
        supported = true,
        protectionLevel = ProtectionLevel.NORMAL,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = dataType,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )

/**
 * Test-only [VehicleAdapter] fake for L3 tests (Part 26 "Agent Tests" rung): the L3 layer
 * reaches the vehicle exclusively through the :domain port, so :agent's tests need no
 * concrete adapter module. Implements the FULL port including [subscriptionErrors]
 * (ADR-019 D1: every adapter implementation surfaces the error stream).
 */
internal class FakeVehicleAdapter(
    private val capabilities: List<VehicleCapability> = defaultCapabilities(),
    initialValues: Map<String, Value> = mapOf(
        "HVAC_TEMPERATURE_CONTROL" to Value.NumberValue(22.0),
        "HVAC_POWER_CONTROL" to Value.BooleanValue(false),
        "HVAC_FAN_CONTROL" to Value.NumberValue(0.0),
        "AUDIO_VOLUME_CONTROL" to Value.NumberValue(20.0),
    ),
) : VehicleAdapter {

    private val values: MutableMap<String, Value> = LinkedHashMap(initialValues)
    private val valueFlows: Map<String, MutableStateFlow<Value>> =
        values.mapValues { (_, v) -> MutableStateFlow(v) }

    override val subscriptionErrors = MutableSharedFlow<VehicleError>()

    override fun getCapabilities(): List<VehicleCapability> = capabilities.toList()

    override fun getProperty(id: String): Value =
        values[id] ?: throw VehicleAdapterException(
            VehicleError(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                errorId = UUID.randomUUID(),
                type = com.aurocopilot.domain.ErrorType.CAPABILITY_ERROR,
                internalDetail = "FakeVehicleAdapter: unknown property '$id'",
                userTemplateKey = "error.capability_error",
                correlationId = null,
                layer = com.aurocopilot.domain.ErrorLayer.L8,
                timestamp = Instant.now(),
            ),
        )

    override fun subscribeToProperty(id: String): Flow<Value> = valueFlows.getValue(id)

    override fun setProperty(id: String, value: Value): VehicleCommandResult =
        throw UnsupportedOperationException("FakeVehicleAdapter is a read-path fixture")

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult {
        check(cmd.action == CommandAction.GET) {
            "FakeVehicleAdapter is a read-path fixture"
        }
        return VehicleCommandResult(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = cmd.commandId,
            correlationId = cmd.correlationId,
            outcome = com.aurocopilot.domain.CommandOutcome.REPORTED_SUCCESS,
            reportedValue = getProperty(cmd.capability),
            errorRef = null,
            timestamp = Instant.now(),
        )
    }

    override fun getVehicleState(): VehicleStateSnapshot = values.mapValues { (id, value) ->
        VehicleState(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            propertyId = id,
            desired = null,
            current = value,
            reported = value,
            verified = null,
            consistent = true,
            freshness = Instant.EPOCH,
            status = StateStatus.FRESH,
        )
    }
}

/**
 * Hand-built pack for decoder/provider tests that bypass the assembler: the current
 * utterance rides the LAST conversation summary (the attribution channel — see
 * [com.aurocopilot.agent.slm.SlmOutputDecoder]).
 */
internal fun packFor(
    ids: SequentialIds,
    currentUtterance: String,
    turnId: UUID = ids.next(),
): ContextPack = ContextPack(
    schemaVersion = CURRENT_SCHEMA_VERSION,
    turnId = turnId,
    coarseDomains = listOf("HVAC"),
    conversationContext = ConversationContext(
        turns = listOf(
            ConversationTurnSummary(
                turnId = ids.next(),
                utteranceSummary = "earlier turn",
                outcome = "completed",
            ),
            ConversationTurnSummary(
                turnId = turnId,
                utteranceSummary = currentUtterance,
                outcome = "open",
            ),
        ),
        sessionId = ids.next(),
    ),
    vehicleContext = null,
    userContext = null,
    knowledgeContext = null,
    temporalContext = null,
    drivingContext = null,
    tokenBudget = 2048,
    assembledAt = Instant.ofEpochMilli(1_700_000_000_000L),
)
