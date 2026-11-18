package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandExecutor
import com.aurocopilot.tooling.CommandLifecycleTracker
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.ConfirmationCorrelationRegistry
import com.aurocopilot.tooling.ConfirmationExecutor
import com.aurocopilot.tooling.GroupReadExecutor
import com.aurocopilot.tooling.RefusalReason
import com.aurocopilot.tooling.ToolRegistry
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Sprint 14 composed-rung tests (ADR-027): the §13.2 confirmation loop closed end-to-end —
 * a confirmable SET ends pending with the correlation carried on the turn outcome, a later
 * "yes" re-drives the FULL chain (fresh licensing record), "no" acknowledges without
 * execution (audited), and anything else while pending is an ordinary turn (the registry
 * keeps the entry until consumed or expired). The deterministic clock drives expiry.
 */
class ConfirmationTurnProcessorTest {

    private val ids = SequentialIds()

    /** Controllable clock: the harness advances it explicitly (expiry test). */
    private val clockMillis = longArrayOf(1_700_000_000_000L)
    private fun clock(): Instant = Instant.ofEpochMilli(clockMillis[0])
    private fun tickBy(millis: Long) {
        clockMillis[0] += millis
    }

    // ------------------------------------------------------------- fixtures

    private val grantAll = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    private class Harness(
        val adapter: ConfirmMapVehicleAdapter,
        val manager: ConversationManager,
        val processor: CommandTurnProcessor,
        val registry: ConfirmationCorrelationRegistry,
        val audit: InMemoryBoundedAuditLog,
    )

    private fun harness(confirmationRequired: Boolean = true, permissions: PermissionState = grantAll): Harness {
        val caps = listOf(
            capability("HVAC_TEMPERATURE_CONTROL", "HVAC", CapabilityDataType.FLOAT),
            capability("AUDIO_VOLUME_CONTROL", "AUDIO", CapabilityDataType.INT),
        )
        val registry = CapabilityRegistry().apply { refresh(caps) }
        val adapter = ConfirmMapVehicleAdapter(caps, ids = { ids.next() }, millis = { clockMillis[0] })
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock() })
        val policyConfiguration = PolicyConfiguration(
            confirmationRequiredOverrides = if (confirmationRequired) setOf(SafetyClassification.COMFORT) else emptySet(),
        )
        // ONE executor, shared by the processor, the group reader, and the §13.2 re-drive —
        // exactly the composition-root shape (ADR-027 D3).
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = permissions,
            lifecycle = CommandLifecycleTracker(clock = { clock() }, audit = audit),
            idGenerator = { ids.next() },
            clock = { clock() },
            audit = audit,
            policyConfiguration = policyConfiguration,
        )
        val confirmationRegistry = ConfirmationCorrelationRegistry(clock = { clock() })
        val confirmationExecutor = ConfirmationExecutor(
            commandExecutor = executor,
            registry = confirmationRegistry,
            audit = audit,
            clock = { clock() },
        )
        val toolRegistry = ToolRegistry()
        val processor = CommandTurnProcessor(
            conversationManager = manager,
            assembler = ContextAssembler(
                adapter = adapter,
                capabilityRegistry = registry,
                conversationManager = manager,
                clock = { clock() },
            ),
            model = FakeSlmProvider(script = script, idGenerator = { ids.next() }, clock = { clock() }, audit = audit),
            parser = StructuredGenerationParser(toolRegistry, { ids.next() }, { clock() }),
            executor = executor,
            responder = TurnResponder(),
            toolRegistry = toolRegistry,
            groupRead = GroupReadExecutor(
                commandExecutor = executor,
                capabilityRegistry = registry,
                idGenerator = { ids.next() },
                clock = { clock() },
            ),
            confirmations = confirmationExecutor,
            audit = audit,
        )
        return Harness(adapter, manager, processor, confirmationRegistry, audit)
    }

    private val script = mapOf(
        "set the temperature to 22" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.97,"language":"EN","arguments":{"temperature":22.0}}""",
        "what is the hvac state" to
            """{"intent":"get_hvac_state","requestedTool":"get_hvac_state","target":"HVAC","confidence":0.98,"language":"EN","arguments":{}}""",
    )

    // ------------------------------------------------------- pending arm

    @Test
    fun `confirmable SET ends pending with the correlation carried`() {
        val h = harness()
        val session = h.processor.openSession()

        val outcome = h.processor.process(session, "set the temperature to 22", Language.EN)

        val required = assertIs<CommandResult.ConfirmationRequired>(outcome.result)
        val pending = assertNotNull(outcome.pendingConfirmation)
        assertEquals(required.decision.confirmationCorrelationId, pending.correlationId)
        assertEquals("set_hvac_temperature", pending.toolName)
        assertEquals("temperature=22.0", pending.argumentsSummary)
        assertEquals(Value.NumberValue(22.0), pending.targetValue)
        assertEquals(1, h.registry.pendingCount(), "the pending arm registered the entry")
        // ADR-112: the prompt states the action and the value it will set (was the generic
        // "Please confirm — say yes to proceed.", which named neither).
        assertEquals("Set the temperature to 22? Say yes or no.", outcome.response.text)
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"), "nothing executed yet")
    }

    @Test
    fun `without the override the same request executes verified with no pending state`() {
        val h = harness(confirmationRequired = false)
        val session = h.processor.openSession()

        val outcome = h.processor.process(session, "set the temperature to 22", Language.EN)

        val verified = assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(licensesSuccessClaim(verified.record))
        assertNull(outcome.pendingConfirmation)
        assertEquals(0, h.registry.pendingCount())
    }

    // ------------------------------------------------------- the confirm turn

    @Test
    fun `yes re-drives the full chain and the reply is licensed by the fresh record`() {
        val h = harness()
        val session = h.processor.openSession()
        val asked = h.processor.process(session, "set the temperature to 22", Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation)

        val outcome = h.processor.processConfirmation(session, "yes", pending, Language.EN)

        val verified = assertIs<CommandResult.Verified>(outcome.result)
        assertEquals(VerificationState.MATCHED, verified.record.state)
        assertTrue(licensesSuccessClaim(verified.record))
        // ADR-133: this harness starts at 22, so the state holds and nothing moved.
        assertTrue(outcome.response.text.startsWith("No change needed — "), outcome.response.text)
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
        assertEquals(0, h.registry.pendingCount(), "single-use: consumed by the confirm")
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    /** ADR-131: the "yes" re-runs policy, and a refusal then names what was refused, as a first ask does. */
    @Test
    fun `a yes that policy then denies says what was refused and that nothing changed`() {
        var held = true
        val permissions = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = held
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = held
        }
        val h = harness(permissions = permissions)
        val session = h.processor.openSession()
        val pending = assertNotNull(h.processor.process(session, "set the temperature to 22", Language.EN).pendingConfirmation)
        held = false

        val outcome = h.processor.processConfirmation(session, "yes", pending, Language.EN)

        assertIs<CommandResult.Denied>(outcome.result)
        assertEquals("This app isn't permitted to control climate on this car, so nothing was changed.", outcome.response.text)
        assertTrue(h.audit.events().any { it.type == SecurityEventType.PERMISSION_DENIAL })
    }

    @Test
    fun `roman urdu and urdu script affirmations classify through the same closed set`() {
        for (answer in listOf("haan", "جی ہاں", "theek hai", "karo")) {
            val h = harness()
            val session = h.processor.openSession()
            val asked = h.processor.process(session, "set the temperature to 22", Language.ROMAN_UR)
            val pending = assertNotNull(asked.pendingConfirmation, answer)

            val outcome = h.processor.processConfirmation(session, answer, pending, Language.ROMAN_UR)

            assertIs<CommandResult.Verified>(outcome.result, answer)
            assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"), answer)
        }
    }

    @Test
    fun `garbage while pending runs as an ordinary turn and the entry stays pending`() {
        val h = harness()
        val session = h.processor.openSession()
        val asked = h.processor.process(session, "set the temperature to 22", Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation)

        val outcome = h.processor.processConfirmation(session, "what is the hvac state", pending, Language.EN)

        assertNull(outcome.result, "a read never produces a single-command result")
        assertTrue(outcome.response.text.startsWith("Currently — "), outcome.response.text)
        assertEquals(1, h.registry.pendingCount(), "the pending entry is untouched by an ordinary turn")
        // ...and the confirmation still works afterwards.
        val later = h.processor.processConfirmation(session, "yes", pending, Language.EN)
        assertIs<CommandResult.Verified>(later.result)
    }

    // ------------------------------------------------------- the deny turn

    @Test
    fun `no consumes the entry and acknowledges without execution`() {
        val h = harness()
        val session = h.processor.openSession()
        val asked = h.processor.process(session, "set the temperature to 22", Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation)

        val outcome = h.processor.processConfirmation(session, "no", pending, Language.EN)

        assertNull(outcome.result, "nothing executed")
        assertEquals("Alright, I cancelled that — nothing was changed.", outcome.response.text)
        assertEquals(0, h.registry.pendingCount())
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"), "vehicle untouched")
        assertTrue(h.audit.events().any { it.type == SecurityEventType.POLICY_DENIAL }, "denyConfirmed audits")
    }

    // ------------------------------------------------------- fail-closed arms

    @Test
    fun `replayed correlation id discards - the second yes refuses and executes nothing`() {
        val h = harness()
        val session = h.processor.openSession()
        val asked = h.processor.process(session, "set the temperature to 22", Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation)

        val first = h.processor.processConfirmation(session, "yes", pending, Language.EN)
        assertIs<CommandResult.Verified>(first.result)

        val replay = h.processor.processConfirmation(session, "yes", pending, Language.EN)
        val refused = assertIs<CommandResult.Refused>(replay.result)
        assertEquals(RefusalReason.CONFIRMATION_NOT_PENDING, refused.reason)
        assertEquals(22.0, (h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL") as Value.NumberValue).v)
    }

    @Test
    fun `expired pending confirmation discards on the clock`() {
        val h = harness()
        val session = h.processor.openSession()
        val asked = h.processor.process(session, "set the temperature to 22", Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation)

        tickBy(ConfirmationCorrelationRegistry.DEFAULT_CONFIRMATION_TIMEOUT_MILLIS + 1)

        val outcome = h.processor.processConfirmation(session, "yes", pending, Language.EN)
        val refused = assertIs<CommandResult.Refused>(outcome.result)
        assertEquals(RefusalReason.CONFIRMATION_NOT_PENDING, refused.reason)
        assertEquals(0, h.registry.pendingCount())
    }

    @Test
    fun `unknown text is never coerced to an answer but exact variants classify`() {
        // Not answers (even near-misses) — closed-set discipline (spec §0).
        for (notAnswer in listOf("yes please do", "confirm it for me", "maybe", "yess", "حاں")) {
            val h = harness()
            val session = h.processor.openSession()
            val asked = h.processor.process(session, "set the temperature to 22", Language.EN)
            val pending = assertNotNull(asked.pendingConfirmation, notAnswer)
            val outcome = h.processor.processConfirmation(session, notAnswer, pending, Language.EN)
            assertNull(outcome.result, notAnswer)
            assertEquals(1, h.registry.pendingCount(), "$notAnswer must not consume the entry")
        }
        // Exact variants DO classify (each in its own harness — one pending per harness).
        for (answer in listOf("Confirmed", "  proceed  ", "DO IT", "Cancel", "NAHIN")) {
            val h = harness()
            val session = h.processor.openSession()
            val asked = h.processor.process(session, "set the temperature to 22", Language.EN)
            val pending = assertNotNull(asked.pendingConfirmation, answer)
            h.processor.processConfirmation(session, answer, pending, Language.EN)
            assertEquals(0, h.registry.pendingCount(), "$answer must classify and consume")
        }
    }

    /** Recognizers punctuate: whisper wrote the owner's spoken "yes" as "Yes." (2026-11-17). */
    @Test
    fun `a punctuated answer from a recognizer still classifies`() {
        for (answer in listOf("Yes.", "Haan!", "ji, haan", "ہاں۔", "جی ہاں۔", "Theek hai...", "Yes .")) {
            val h = harness()
            val session = h.processor.openSession()
            val pending = assertNotNull(h.processor.process(session, "set the temperature to 22", Language.EN).pendingConfirmation, answer)
            val outcome = h.processor.processConfirmation(session, answer, pending, Language.EN)
            assertIs<CommandResult.Verified>(outcome.result, answer)
            assertEquals(0, h.registry.pendingCount(), "$answer must confirm and consume")
        }
        for (answer in listOf("No.", "Nahin.", "نہیں۔", "Cancel kar do.", "ji nahi!")) {
            val h = harness()
            val session = h.processor.openSession()
            val pending = assertNotNull(h.processor.process(session, "set the temperature to 22", Language.EN).pendingConfirmation, answer)
            val outcome = h.processor.processConfirmation(session, answer, pending, Language.EN)
            assertNull(outcome.result, answer)
            assertEquals(0, h.registry.pendingCount(), "$answer must deny and consume")
            assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"), answer)
        }
    }

    /** Removing punctuation must not turn a mixed or questioning reply into an answer. */
    @Test
    fun `punctuation removal never makes a non-answer an answer`() {
        for (notAnswer in listOf("Yes, no, wait.", "Haan... nahi nahi.", "Haan?", "Yes?", "ek minute ruko.", "yes. please do")) {
            val h = harness()
            val session = h.processor.openSession()
            val pending = assertNotNull(h.processor.process(session, "set the temperature to 22", Language.EN).pendingConfirmation, notAnswer)
            val outcome = h.processor.processConfirmation(session, notAnswer, pending, Language.EN)
            assertNull(outcome.result, notAnswer)
            assertEquals(1, h.registry.pendingCount(), "$notAnswer must not consume the entry")
        }
    }

    /** ADR-143: the pending confirmation names the arguments it binds, so a surface can tell a one-value write. */
    @Test
    fun `a pending confirmation names its bound arguments`() {
        val h = harness()
        val session = h.processor.openSession()
        val pending = assertNotNull(h.processor.process(session, "set the temperature to 22", Language.EN).pendingConfirmation)
        assertEquals(setOf("temperature"), pending.boundArgumentNames)
    }

    // ------------------------------------------------------- helpers

    private fun capability(
        id: String,
        category: String,
        dataType: CapabilityDataType,
    ) = VehicleCapability(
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
}

/** Map-backed write/read adapter (same contract as the other conversation test fixtures). */
private class ConfirmMapVehicleAdapter(
    private val capabilities: List<VehicleCapability>,
    private val ids: () -> UUID,
    private val millis: () -> Long,
) : VehicleAdapter {

    private val values: MutableMap<String, Value> = LinkedHashMap(
        mapOf(
            "HVAC_TEMPERATURE_CONTROL" to Value.NumberValue(22.0),
            "AUDIO_VOLUME_CONTROL" to Value.NumberValue(20.0),
        ),
    )

    override fun getCapabilities(): List<VehicleCapability> = capabilities

    override fun getProperty(id: String): Value =
        values[id] ?: throw IllegalArgumentException("unknown property $id")

    override fun setProperty(id: String, value: Value): VehicleCommandResult {
        values[id] = value
        return VehicleCommandResult(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = ids(),
            correlationId = ids(),
            outcome = CommandOutcome.REPORTED_SUCCESS,
            reportedValue = value,
            errorRef = null,
            timestamp = Instant.ofEpochMilli(millis()),
        )
    }

    override fun subscribeToProperty(id: String): Flow<Value> = flowOf()

    override val subscriptionErrors: MutableSharedFlow<VehicleError> = MutableSharedFlow()

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
        setProperty(cmd.capability, cmd.arguments.values.firstOrNull() ?: Value.NullValue)

    override fun getVehicleState(): Map<String, VehicleState> = values.mapValues { (id, value) ->
        VehicleState(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            propertyId = id,
            desired = null,
            current = value,
            reported = null,
            verified = null,
            consistent = true,
            freshness = Instant.ofEpochMilli(millis()),
            status = StateStatus.FRESH,
        )
    }

}
