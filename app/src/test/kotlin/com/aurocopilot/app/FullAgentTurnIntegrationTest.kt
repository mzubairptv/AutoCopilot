package com.aurocopilot.app

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.tooling.CommandExecutor
import com.aurocopilot.tooling.CommandLifecycleTracker
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.IntentValidator
import com.aurocopilot.tooling.MvpToolCatalog
import com.aurocopilot.tooling.ToolRegistry
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Full-agent-turn integration test: wires the entire deterministic pipeline from
 * utterance to spoken response through every layer of the frozen architecture —
 *
 * utterance -> ConversationManager.startTurn -> ContextAssembler.assemble
 * -> FakeSlmProvider.generate (scripted decode) -> IntentValidator.validate
 * -> CommandExecutor.execute -> MockVehicleAdapter -> VerificationEngine
 * -> TurnResponder.respondToCommand -> TurnResponse
 *
 * This is the broadest integration proof in the suite: every deterministic layer
 * (L3 context, L4 SLM decode, L5 schema validation, L6 policy/lifecycle/verify,
 * L8 adapter, L3 response) runs in sequence against a real MockVehicleAdapter.
 *
 * Key fixture details:
 *  - The deterministic clock MUST be shared between the CommandExecutor and the
 *    CommandLifecycleTracker — otherwise the tracker (default Instant.now()) sees
 *    the command's fixed t0 timestamp as already expired.
 *  - ProtectionLevel.NORMAL capabilities (the mock default) are grantable when the
 *    PermissionState holds them (spec §4 as amended by ADR-095; the full-grant state does);
 *    to test an actual permission denial, DANGEROUS capabilities are used.
 */
class FullAgentTurnIntegrationTest {

    // ---- deterministic fixtures ----

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("integ-${idCounter++}".toByteArray())
    private fun clock(): Instant = t0
    private fun ids(): UUID = nextId()

    // full-grant PermissionState (every permission held, so NORMAL capabilities are grantable — ADR-095)
    private val granted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    // deny-all PermissionState (only effective for DANGEROUS/SIGNATURE_PRIVILEGED)
    private val denied = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    /** Builds the full deterministic chain against a fresh MockVehicleAdapter. */
    private data class TurnChain(
        val adapter: MockVehicleAdapter,
        val conversationManager: ConversationManager,
        val contextAssembler: ContextAssembler,
        val slm: FakeSlmProvider,
        val validator: IntentValidator,
        val executor: CommandExecutor,
        val responder: TurnResponder,
    )

    private fun chain(permissions: PermissionState = granted): TurnChain {
        val adapter = MockVehicleAdapter(
            clock = ::clock,
            idGenerator = ::ids,
        )
        val capReg = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val lifecycle = CommandLifecycleTracker(clock = ::clock, audit = audit)
        val conversationManager = ConversationManager(
            idGenerator = ::ids,
            clock = ::clock,
        )
        val contextAssembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = capReg,
            conversationManager = conversationManager,
            clock = ::clock,
        )
        val slm = FakeSlmProvider(
            script = FakeSlmProvider.defaultScript(),
            idGenerator = ::ids,
            clock = ::clock,
        )
        val validator = IntentValidator(
            toolRegistry = ToolRegistry(),
            idGenerator = ::ids,
            clock = ::clock,
        )
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = capReg,
            permissionState = permissions,
            lifecycle = lifecycle,
            idGenerator = ::ids,
            clock = ::clock,
            audit = audit,
        )
        val responder = TurnResponder()
        return TurnChain(adapter, conversationManager, contextAssembler, slm, validator, executor, responder)
    }

    /**
     * Drives one full write turn: session -> startTurn -> assemble -> generate ->
     * validate -> execute(SET) -> respondToCommand.
     */
    private fun runWriteTurn(
        c: TurnChain,
        utterance: String,
    ): Pair<CommandResult, String> {
        val session = c.conversationManager.createSession()
        val turn = c.conversationManager.startTurn(session.sessionId, utterance)
        val pack = c.contextAssembler.assemble(session.sessionId, turn.turnId, utterance)
        val intent = c.slm.generate(pack)
        val result = c.validator.validate(intent)
        assertIs<IntentValidationResult.Accepted>(result, "Intent should validate for '$utterance'")
        val tool = MvpToolCatalog.ALL.first { it.name == result.toolCall.toolName }
        val action = if (tool.execution == ExecutionSemantics.GET_PROPERTY) CommandAction.GET
        else CommandAction.SET
        val target = result.toolCall.boundArguments.values.firstOrNull()
        val cmdResult = c.executor.execute(result.toolCall, action, target)
        val response = c.responder.respondToCommand(cmdResult, requestLanguage = intent.language)
        return cmdResult to response.text
    }

    // ---- tests ----

    @Test
    fun `verified write turn produces success wording`() {
        val c = chain()
        val (cmdResult, text) = runWriteTurn(c, "set the temperature to 22")

        assertIs<CommandResult.Verified>(cmdResult)
        assertEquals(VerificationState.MATCHED, cmdResult.record.state)
        // ADR-133: the mock starts at 22, so the state holds and nothing moved.
        assertTrue(cmdResult.alreadyAtTarget)
        assertTrue(text.startsWith("No change needed —"), "Expected the no-change prefix, got: $text")
        // ADR-113: the value as said — "22 °C", not "22.0".
        assertTrue(text.contains("22 °C"), "Expected the observed value in the response, got: $text")
    }

    @Test
    fun `verified write turn with Roman-Urdu utterance produces Roman-Urdu success`() {
        val c = chain()
        val (cmdResult, text) = runWriteTurn(c, "temperature 22 pe set kar do")

        assertIs<CommandResult.Verified>(cmdResult)
        assertTrue(text.startsWith("Tabdeeli ki zaroorat nahi —"), "Expected the Roman-Urdu prefix, got: $text")
    }

    @Test
    fun `denied DANGEROUS capability produces denial not success`() {
        // NORMAL capabilities ignore PermissionState (computeGrantability returns true);
        // DANGEROUS capabilities actually consult permissionState.granted(id) == true.
        val dangerousCaps = listOf(
            VehicleCapability(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = "HVAC_TEMPERATURE_CONTROL",
                category = "HVAC",
                readable = true,
                writable = true,
                supported = true,
                protectionLevel = ProtectionLevel.DANGEROUS,
                safetyLevel = SafetyLevel.NON_CRITICAL,
                grantableToThisApp = true,
                dataType = CapabilityDataType.FLOAT,
                unit = null,
                source = CapabilitySource.SYSTEM,
            ),
        )
        val adapter = MockVehicleAdapter(
            capabilities = dangerousCaps,
            clock = ::clock,
            idGenerator = ::ids,
        )
        val capReg = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val lifecycle = CommandLifecycleTracker(clock = ::clock, audit = audit)
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = capReg,
            permissionState = denied,
            lifecycle = lifecycle,
            idGenerator = ::ids,
            clock = ::clock,
            audit = audit,
        )
        val responder = TurnResponder()

        val toolCall = ToolCall(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            toolCallId = ids(),
            intentId = ids(),
            toolName = "set_hvac_temperature",
            boundArguments = mapOf("temperature" to Value.NumberValue(22.0)),
            requiredCapability = "HVAC_TEMPERATURE_CONTROL",
            safetyClassification = SafetyClassification.COMFORT,
            timestamp = clock(),
        )
        val cmdResult = executor.execute(toolCall, CommandAction.SET, Value.NumberValue(22.0))
        val response = responder.respondToCommand(cmdResult)

        assertIs<CommandResult.Denied>(cmdResult)
        assertTrue(
            !response.text.startsWith("Done —"),
            "Denied turn must NOT produce success wording, got: ${response.text}",
        )
    }

    @Test
    fun `read-only turn returns observed value without execution`() {
        val c = chain()

        // get_hvac_state tool has capability = "HVAC" (a category, not a property ID);
        // the executor's read path needs a specific property ID. We use a direct ToolCall
        // with requiredCapability = "HVAC_TEMPERATURE_CONTROL" to test the GET branch.
        val toolCall = ToolCall(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            toolCallId = ids(),
            intentId = ids(),
            toolName = "get_hvac_state",
            boundArguments = emptyMap(),
            requiredCapability = "HVAC_TEMPERATURE_CONTROL",
            safetyClassification = SafetyClassification.READ_ONLY,
            timestamp = clock(),
        )
        val cmdResult = c.executor.execute(toolCall, CommandAction.GET, targetValue = null)

        assertIs<CommandResult.ReadResult>(cmdResult)
        assertIs<Value.NumberValue>(cmdResult.observed)
        val response = c.responder.respondToCommand(cmdResult)
        assertTrue(
            response.text.startsWith("Currently —"),
            "Expected read-out prefix, got: ${response.text}",
        )
    }

    @Test
    fun `code-switched utterance routes through full pipeline to verified`() {
        val c = chain()
        val (cmdResult, text) = runWriteTurn(c, "AC 22 pe kar do")

        assertIs<CommandResult.Verified>(cmdResult)
        // MIXED language resolves to ROMAN_UR register
        assertTrue(text.startsWith("Tabdeeli ki zaroorat nahi —"), "Expected Roman-Urdu for MIXED, got: $text")
        // ADR-113: the value as said — "22 °C", not "22.0".
        assertTrue(text.contains("22 °C"), "Expected the value in the response, got: $text")
    }
}
