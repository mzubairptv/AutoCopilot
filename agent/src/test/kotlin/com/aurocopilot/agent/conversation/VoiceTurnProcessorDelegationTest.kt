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
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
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
 * Sprint 13 delegation tests (ADR-026): with a [CommandTurnProcessor] delegate bound, a
 * voice turn runs the FULL freeze-§8 chain — the spoken command is executed, observed and
 * VERIFIED, and the reply wording is verification-gated exactly like the text channel.
 * The voice-specific ASR-confidence gate stays ahead of delegation (no turn, no execution),
 * and the Sprint-6 legacy reply leg (delegate == null) is preserved for reply-only rungs.
 */
class VoiceTurnProcessorDelegationTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    // ------------------------------------------------------------- fixtures

    private val grantAll = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }
    private val denyAll = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    private class Harness(
        val adapter: DelegationMapVehicleAdapter,
        val manager: ConversationManager,
        val voice: VoiceTurnProcessor,
        val audit: InMemoryBoundedAuditLog,
        val registry: ConfirmationCorrelationRegistry,
    )

    private fun harness(
        script: Map<String, String>,
        permissions: PermissionState = grantAll,
        dangerousTemperature: Boolean = false,
        bindDelegate: Boolean = true,
        confirmationRequired: Boolean = false,
    ): Harness {
        val caps = listOf(
            hvacCapability(dangerous = dangerousTemperature),
            hvacCapability(id = "AUDIO_VOLUME_CONTROL", category = "AUDIO", dataType = CapabilityDataType.INT),
        )
        val adapter = DelegationMapVehicleAdapter(caps, ids = { ids.next() }, clock = { clock.tick() })
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val confirmationRegistry = ConfirmationCorrelationRegistry(clock = { clock.tick() })
        val registry = CapabilityRegistry().apply { refresh(caps) }
        val toolRegistry = ToolRegistry()
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = permissions,
            lifecycle = CommandLifecycleTracker(clock = { clock.tick() }, audit = audit),
            idGenerator = { ids.next() },
            clock = { clock.tick() },
            audit = audit,
            policyConfiguration = PolicyConfiguration(
                confirmationRequiredOverrides =
                    if (confirmationRequired) setOf(SafetyClassification.COMFORT) else emptySet(),
            ),
        )
        val confirmationExecutor = ConfirmationExecutor(
            commandExecutor = executor,
            registry = confirmationRegistry,
            audit = audit,
            clock = { clock.tick() },
        )
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )
        val responder = TurnResponder()
        val delegate = CommandTurnProcessor(
            conversationManager = manager,
            assembler = assembler,
            model = FakeSlmProvider(script = script, idGenerator = { ids.next() }, clock = { clock.tick() }, audit = audit),
            parser = StructuredGenerationParser(toolRegistry, { ids.next() }, { clock.tick() }),
            executor = executor,
            responder = responder,
            toolRegistry = toolRegistry,
            groupRead = GroupReadExecutor(
                commandExecutor = executor,
                capabilityRegistry = registry,
                idGenerator = { ids.next() },
                clock = { clock.tick() },
            ),
            confirmations = confirmationExecutor,
            audit = audit,
        )
        val voice = VoiceTurnProcessor(
            conversationManager = manager,
            assembler = assembler,
            model = FakeSlmProvider(script = script, idGenerator = { ids.next() }, clock = { clock.tick() }, audit = audit),
            responder = responder,
            audit = audit,
            delegate = if (bindDelegate) delegate else null,
        )
        return Harness(adapter, manager, voice, audit, confirmationRegistry)
    }

    private fun hvacCapability(
        id: String = "HVAC_TEMPERATURE_CONTROL",
        category: String = "HVAC",
        dataType: CapabilityDataType = CapabilityDataType.FLOAT,
        dangerous: Boolean = false,
    ) = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = category,
        readable = true,
        writable = true,
        supported = true,
        protectionLevel = if (dangerous) ProtectionLevel.DANGEROUS else ProtectionLevel.NORMAL,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = dataType,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )

    private val script = mapOf(
        "set the temperature to 22" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.97,"language":"EN","arguments":{"temperature":22.0}}""",
        "temperature 22 pe set kar do" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.93,"language":"ROMAN_UR","arguments":{"temperature":22.0}}""",
        "what is the hvac state" to
            """{"intent":"get_hvac_state","requestedTool":"get_hvac_state","target":"HVAC","confidence":0.98,"language":"EN","arguments":{}}""",
        "turn on the interior lights" to FakeSlmProvider.UNKNOWN_TOOL_OUTPUT,
    )

    // ------------------------------------------------------- delegated chain

    @Test
    fun `delegated voice command executes the verified SET chain`() {
        val h = harness(script)
        val session = h.voice.newSession()

        // ADR-112 (S1): a spoken write asks first, naming the heard value; "yes" runs the chain.
        val asked = h.voice.process(session, "set the temperature to 22", 0.98f, Language.EN)
        assertIs<CommandResult.ConfirmationRequired>(asked.result)
        assertEquals("Set the temperature to 22? Say yes or no.", asked.response.text)
        val outcome = h.voice.processConfirmation(session, "yes", 0.98f, asked.pendingConfirmation!!, Language.EN)

        val verified = assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(licensesSuccessClaim(verified.record), "success wording requires a licensing record")
        assertEquals(VerificationState.MATCHED, verified.record.state)
        // ADR-133: this harness starts at 22, so the state holds and nothing moved.
        assertTrue(outcome.response.text.startsWith("No change needed — "), "verification-gated EN wording")
        assertEquals(Language.EN, outcome.response.language)
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
        assertTrue(h.manager.turn(outcome.turnId!!)!!.isCompleted)
    }

    @Test
    fun `roman urdu voice command is answered in roman urdu through the delegate`() {
        val h = harness(script)
        val session = h.voice.newSession()

        // ADR-112 (S1): the question is in Roman Urdu too, and "haan" confirms.
        val asked = h.voice.process(session, "temperature 22 pe set kar do", 0.95f, Language.ROMAN_UR)
        assertEquals("Temperature 22 kar doon? Haan ya nahi kahiye.", asked.response.text)
        assertEquals(Language.ROMAN_UR, asked.response.language)
        val outcome = h.voice.processConfirmation(session, "haan", 0.95f, asked.pendingConfirmation!!, Language.ROMAN_UR)

        assertIs<CommandResult.Verified>(outcome.result)
        assertEquals(Language.ROMAN_UR, outcome.response.language)
        assertTrue(outcome.response.text.startsWith("Tabdeeli ki zaroorat nahi — "))
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun `voice read request binds through the group executor and never mints a command`() {
        val h = harness(script)
        val session = h.voice.newSession()

        val outcome = h.voice.process(session, "what is the hvac state", 0.97f, Language.EN)

        assertNull(outcome.result, "a group read never produces a single-command result")
        assertTrue(outcome.response.text.startsWith("Currently — "), outcome.response.text)
        assertTrue(h.manager.turn(outcome.turnId!!)!!.isCompleted)
    }

    // ------------------------------------------------- voice-specific gate

    @Test
    fun `low ASR confidence gates BEFORE delegation - no turn and no execution`() {
        val h = harness(script)
        val session = h.voice.newSession()

        val outcome = h.voice.process(session, "set the temperature to 22", 0.2f, Language.EN)

        assertNull(outcome.turnId)
        assertNull(outcome.result, "nothing was captured — nothing may execute")
        assertEquals("Sorry, I didn't catch that. Could you say it again?", outcome.response.text)
        assertEquals(0, h.manager.session(session)!!.turnIds.size, "no turn was opened")
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"), "vehicle untouched")
    }

    // --------------------------------------------------- rejection families

    @Test
    fun `voice catalog miss is refused before L5 and the vehicle is untouched`() {
        val h = harness(script)
        val session = h.voice.newSession()

        val outcome = h.voice.process(session, "turn on the interior lights", 0.95f, Language.EN)

        assertNull(outcome.result)
        assertEquals("That isn't something I can do yet.", outcome.response.text)
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
        assertTrue(h.manager.turn(outcome.turnId!!)!!.isCompleted)
    }

    @Test
    fun `voice model failure falls back to not-understood and audits MODEL_FAILURE`() {
        val h = harness(script = emptyMap())
        val session = h.voice.newSession()

        val outcome = h.voice.process(session, "set the temperature to 22", 0.95f, Language.EN)

        assertNull(outcome.result)
        assertEquals("Sorry, I didn't understand that. Could you rephrase it?", outcome.response.text)
        assertTrue(h.audit.events().any { it.type == SecurityEventType.MODEL_FAILURE })
        assertTrue(h.manager.turn(outcome.turnId!!)!!.isCompleted, "no leaked open turn")
    }

    @Test
    fun `voice permission denial maps to the denial family and audits the event`() {
        // The mock's NORMAL capabilities are held here (spec §4 as amended by ADR-095) — the gate only
        // bites a DANGEROUS capability, so promote it exactly like the demo's scenario 8.
        val h = harness(script, permissions = denyAll, dangerousTemperature = true)
        val session = h.voice.newSession()

        val outcome = h.voice.process(session, "set the temperature to 22", 0.95f, Language.EN)

        val denied = assertIs<CommandResult.Denied>(outcome.result)
        assertEquals(ErrorType.PERMISSION_ERROR, denied.decision.denyReason)
        assertEquals("This app isn't permitted to control climate on this car, so nothing was changed.", outcome.response.text)
        assertTrue(h.audit.events().any { it.type == SecurityEventType.PERMISSION_DENIAL })
    }

    // --------------------------------------------- voice confirmation (ADR-027)

    @Test
    fun `voice confirmation answer rides the same closed-set machine as text`() {
        val h = harness(script, confirmationRequired = true)
        val session = h.voice.newSession()

        // A confirmable SET through voice ends pending (correlation carried on the outcome).
        val asked = h.voice.process(session, "set the temperature to 22", 0.98f, Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation, "the pending form must reach the L2 surface")
        assertEquals(1, h.registry.pendingCount())

        // The spoken answer goes through the SAME ASR-confidence gate + closed-set classifier.
        val confirmed = h.voice.processConfirmation(session, "yes", 0.95f, pending, Language.EN)
        val verified = assertIs<CommandResult.Verified>(confirmed.result)
        assertTrue(licensesSuccessClaim(verified.record))
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
        assertEquals(0, h.registry.pendingCount(), "single-use consume")

        // A mis-heard answer gates BEFORE the machine — nothing consumed, nothing executed.
        val asked2 = h.voice.process(session, "set the temperature to 22", 0.98f, Language.EN)
        val pending2 = assertNotNull(asked2.pendingConfirmation)
        val misheard = h.voice.processConfirmation(session, "yes", 0.2f, pending2, Language.EN)
        assertNull(misheard.turnId)
        assertEquals(1, h.registry.pendingCount(), "low-confidence answer consumes nothing")
    }

    @Test
    fun `null delegate keeps the Sprint-6 reply leg - no execution and legacy wording`() {
        val h = harness(script, bindDelegate = false)
        val session = h.voice.newSession()

        val outcome = h.voice.process(session, "set the temperature to 22", 0.98f, Language.EN)

        assertNull(outcome.result, "the reply leg never executes")
        assertTrue(outcome.response.text.startsWith("Understood: set_hvac_temperature"), outcome.response.text)
        assertTrue(h.manager.turn(outcome.turnId!!)!!.isCompleted)
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"), "vehicle untouched")
    }
}

/** Minimal map-backed adapter for :agent tests — named uniquely: the same-package
 *  CommandTurnProcessorTest.kt already owns the top-level name `MapVehicleAdapter`. */
private class DelegationMapVehicleAdapter(
    private val capabilities: List<VehicleCapability>,
    private val ids: () -> UUID,
    private val clock: () -> Instant,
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
            timestamp = clock(),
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
            freshness = clock(),
            status = StateStatus.FRESH,
        )
    }
}
