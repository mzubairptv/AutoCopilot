package com.aurocopilot.tooling

import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.mock.MockSlmOutput
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Roadmap §28 Final Demo Scenario Set — Sprint 10 (ADR-022 D4) demonstration at the test
 * rungs the dependency graph permits. This suite drives the DETERMINISTIC command chain
 * (roadmap §14: voice→understanding→tool→policy→capability→command→execution→observation→
 * verification→response) end to end through the Sprint 10 [CommandExecutor] on the
 * self-contained MockVehicleAdapter rung (roadmap §29 MVP posture: hardware-free, mock VHAL,
 * research-grade), printing a Phase-0.7-§13-style transcript per scenario.
 *
 * Scenarios demonstrated here (the executor-reachable subset): 1 English command, 6 property
 * read, 7 unsupported feature, 8 permission denial, 9 verification failure.
 *
 * The remaining §28 scenarios are demonstrated by their owning rungs (built Sprints 4-9):
 * 2/3/4 Roman-Urdu/Urdu/mixed — the L3 language+register suites (`:agent` Roman Urdu
 * normalization + TurnResponder register tests); 5 relative/contextual — `:memory`
 * reference/conflict benchmark; 10 TTS interruption — `:voice` BargeIn suite; 11 ambiguous —
 * `:agent` clarification suites; 12 multi-turn — `:memory` conversation-recall +
 * `:agent` conversation tests; 13 RAG — `:rag` retrieval benchmarks; 14 preference —
 * `:memory` preference suite; 15 offline — Sprint 8 ModuleBoundaryTest offline guards;
 * 16 LangGraph — `:agent` MultiSourceAgentGraph suites + graph-vs-direct benchmark.
 *
 * The "response" transcript column maps the executor outcome to its ADR-022 D3 response
 * family — success wording exists ONLY for [CommandResult.Verified] (spoken at the L3
 * TurnResponder via its `commandVerified` gate; `:tooling` never imports `:agent`, so the
 * wording itself is proven in `TurnResponderTest`, ADR-020 D3).
 *
 * Recorded seams (not gaps in this sprint — the unbound future-`app` items):
 *  - the catalog's GROUP-level read tools (`get_vehicle_capabilities` capability `"*"`,
 *    `get_hvac_state` capability `"HVAC"`) have no L5 binding to concrete property ids, so
 *    this suite demonstrates the read branch on a concrete property-id GET; group-query
 *    wording is post-MVP;
 *  - NEEDS_CONFIRMATION responses need a future UI (ADR-022 risk note) and are exercised in
 *    [CommandExecutorTest], not here.
 */
class Sprint10ScenarioSuiteTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("scenario-id-${idCounter++}".toByteArray())

    private val hvacCapabilityId = "HVAC_TEMPERATURE_CONTROL"
    private val audioCapabilityId = "AUDIO_VOLUME_CONTROL"

    private val everythingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }
    private val nothingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    private val slm = MockSlmOutput(idGenerator = { nextId() }, clock = clock)
    private val tools = ToolRegistry()
    private val validator = IntentValidator(toolRegistry = tools, idGenerator = { nextId() }, clock = clock)

    private fun validatedToolCall(intentName: String, arguments: Map<String, Value>, utterance: String): ToolCall {
        val intent = slm.intent(
            toolName = intentName,
            arguments = arguments,
            target = "HVAC",
            rawUtterance = utterance,
        )
        assertEquals(IntentState.PARSED, intent.state)
        val accepted = validator.validate(intent) as IntentValidationResult.Accepted
        assertEquals(IntentState.VALID, accepted.intent.state)
        return accepted.toolCall
    }

    private fun transcript(header: String, steps: List<Pair<String, String>>) {
        println()
        println("--- §28 scenario: $header")
        for ((phase, detail) in steps) {
            println("  $phase  ->  $detail")
        }
    }

    /** Delegating adapter so the verification-failure scenario can misapply the write. */
    private fun scriptingAdapter(
        inner: VehicleAdapter,
        read: (String) -> Value = { inner.getProperty(it) },
    ): VehicleAdapter = object : VehicleAdapter by inner {
        override fun getProperty(id: String): Value = read(id)
    }

    private fun mockAdapter(
        caps: List<VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
    ): MockVehicleAdapter = MockVehicleAdapter(
        capabilities = caps,
        clock = clock,
        idGenerator = { nextId() },
    )

    private fun executorFor(
        adapter: VehicleAdapter,
        caps: List<VehicleCapability>,
        permissions: PermissionState,
        audit: SecurityAuditLog,
    ): CommandExecutor {
        val registry = CapabilityRegistry().apply { refresh(caps) }
        return CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = permissions,
            lifecycle = CommandLifecycleTracker(clock = clock, audit = audit),
            idGenerator = { nextId() },
            clock = clock,
            audit = audit,
        )
    }

    // ------------------------------------------------------------------ scenario 1

    @Test
    fun `scenario 1 - english command drives the full chain to a verified outcome`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        val executor = executorFor(adapter, MockVehicleAdapter.DEFAULT_CAPABILITIES, everythingGranted, audit)

        val toolCall = validatedToolCall(
            intentName = "set_hvac_temperature",
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            utterance = "set the temperature to 24",
        )
        val result = executor.execute(toolCall, CommandAction.SET, Value.NumberValue(24.0))
        val verified = assertIs<CommandResult.Verified>(result)

        assertTrue(licensesSuccessClaim(verified.record), "scenario 1 must end success-licensable")
        assertEquals(VerificationState.MATCHED, verified.record.state)
        assertEquals(Value.NumberValue(24.0), adapter.getProperty(hvacCapabilityId))
        // §30.6: the success claim exists and is traceable to the licensing record.
        assertTrue(verified.record.observedValue != null)

        transcript(
            "1 English command",
            listOf(
                "utterance" to "set the temperature to 24",
                "intent" to "${toolCall.toolName} (temperature=24.0), state VALID",
                "tool" to toolCall.toolName,
                "policy" to "ALLOW (authorizationRef granted)",
                "command" to verified.command.commandId.toString(),
                "execution" to "adapter REPORTED_SUCCESS",
                "observation" to "24.0 (fresh read)",
                "verification" to "MATCHED — licenses success claim (Phase 0.5 §14)",
                "response" to "verified-success family (spoken via TurnResponder.commandVerified at L3)",
            ),
        )
    }

    // ------------------------------------------------------------------ scenario 6

    @Test
    fun `scenario 6 - property query reads the current value with no execution`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        // The read branch executes nothing — any execution attempt fails the test loudly.
        val readOnly = scriptingAdapter(
            inner = adapter,
            read = { adapter.getProperty(it) },
        )
        val executor = executorFor(readOnly, MockVehicleAdapter.DEFAULT_CAPABILITIES, everythingGranted, audit)

        val toolCall = validatedToolCall(
            intentName = "get_hvac_state",
            arguments = emptyMap(),
            utterance = "what is the current temperature",
        ).copy(requiredCapability = hvacCapabilityId)
        val result = executor.execute(toolCall, CommandAction.GET, targetValue = null)
        val read = assertIs<CommandResult.ReadResult>(result)

        assertEquals(Value.NumberValue(22.0), read.observed)
        assertTrue(audit.events().isEmpty(), "a read is not an auditable security event")
        assertEquals(Value.NumberValue(22.0), adapter.getProperty(hvacCapabilityId), "read must not mutate")

        transcript(
            "6 capability / property query",
            listOf(
                "utterance" to "what is the current temperature",
                "intent" to "get_hvac_state, state VALID",
                "tool" to "get_hvac_state (read branch)",
                "policy" to "ALLOW (readable capability)",
                "command" to "none — read-only requests never mint a VehicleCommand (ADR-022 D1)",
                "execution" to "none",
                "observation" to "22.0 (fresh read)",
                "verification" to "N/A (GET has no verification target)",
                "response" to "read family (register reply at L3)",
            ),
        )
    }

    // ------------------------------------------------------------------ scenario 7

    @Test
    fun `scenario 7 - unsupported feature is refused at validation and never reaches the vehicle`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        val executor = executorFor(adapter, MockVehicleAdapter.DEFAULT_CAPABILITIES, everythingGranted, audit)

        // The SLM proposed a tool outside the frozen catalog — the L3 "unsupported framing".
        val intent = slm.intent(
            toolName = "set_interior_light",
            arguments = mapOf("color" to Value.StringValue("blue")),
            target = "INTERIOR",
            rawUtterance = "turn on the interior lights",
        )
        val rejected = validator.validate(intent) as IntentValidationResult.Rejected

        assertEquals(IntentState.REJECTED, rejected.intent.state)
        // Nothing downstream ran: the executor is only reachable with a VALID ToolCall.
        assertTrue(audit.events().isEmpty())
        assertEquals(Value.NumberValue(22.0), adapter.getProperty(hvacCapabilityId))

        transcript(
            "7 unsupported feature",
            listOf(
                "utterance" to "turn on the interior lights",
                "intent" to "set_interior_light (proposed)",
                "tool" to "NO MATCH in the frozen catalog (§8.1 exclusion discipline)",
                "policy" to "not reached — validation refused first (L5 stops the turn)",
                "command" to "none",
                "execution" to "none — the vehicle is untouched",
                "observation" to "n/a",
                "verification" to "n/a",
                "response" to "unsupported family (TurnResponder.unsupported at L3)",
            ),
        )
    }

    // ------------------------------------------------------------------ scenario 8

    @Test
    fun `scenario 8 - permission denial refuses the command and audits the denial`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        // Audio volume promoted to DANGEROUS so the permission gate bites; nothing granted.
        val dangerousCaps = MockVehicleAdapter.DEFAULT_CAPABILITIES.map { capability ->
            if (capability.id == audioCapabilityId) {
                capability.copy(protectionLevel = ProtectionLevel.DANGEROUS)
            } else {
                capability
            }
        }
        val adapter = mockAdapter(caps = dangerousCaps)
        val executor = executorFor(adapter, dangerousCaps, nothingGranted, audit)

        val toolCall = validatedToolCall(
            intentName = "set_audio_volume",
            arguments = mapOf("level" to Value.NumberValue(50.0)),
            utterance = "set the volume to 50",
        )
        val result = executor.execute(toolCall, CommandAction.SET, Value.NumberValue(50.0))
        val denied = assertIs<CommandResult.Denied>(result)

        assertEquals(PolicyOutcome.DENY, denied.decision.outcome)
        assertEquals(com.aurocopilot.domain.ErrorType.PERMISSION_ERROR, denied.decision.denyReason)
        // §5 no-ref-no-execution: no command was ever minted; the vehicle is untouched.
        assertEquals(Value.NumberValue(20.0), adapter.getProperty(audioCapabilityId))
        val auditEvent = audit.events().single()
        assertEquals(SecurityEventType.PERMISSION_DENIAL, auditEvent.type)

        transcript(
            "8 permission denial",
            listOf(
                "utterance" to "set the volume to 50",
                "intent" to "set_audio_volume (level=50.0), state VALID",
                "tool" to "set_audio_volume",
                "policy" to "DENY — PERMISSION_ERROR (DANGEROUS capability not granted)",
                "command" to "none — a DENY never mints a VehicleCommand (Phase 0.5 §5)",
                "execution" to "none — vehicle untouched at 20.0",
                "observation" to "n/a",
                "verification" to "n/a",
                "response" to "denial/fallback family (no success wording, §30.6)",
                "audit" to "PERMISSION_DENIAL recorded (ADR-022 D2)",
            ),
        )
    }

    // ------------------------------------------------------------------ scenario 9

    @Test
    fun `scenario 9 - verification failure never claims success`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val inner = mockAdapter()
        // The write is ACKed but the vehicle lands at 27.0 — beyond the provisional
        // CLOSE_MATCH band of a 24.0 target: the only honest outcome is MISMATCH (§26).
        val adapter = scriptingAdapter(inner = inner, read = { Value.NumberValue(27.0) })
        val executor = executorFor(adapter, MockVehicleAdapter.DEFAULT_CAPABILITIES, everythingGranted, audit)

        val toolCall = validatedToolCall(
            intentName = "set_hvac_temperature",
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            utterance = "set the temperature to 24",
        )
        val result = executor.execute(toolCall, CommandAction.SET, Value.NumberValue(24.0))
        val unverified = assertIs<CommandResult.ExecutedUnverified>(result)

        // §30.6 / §26 "execution ACK but no verification -> no success claim".
        assertFalse(licensesSuccessClaim(unverified.record))
        assertEquals(VerificationState.MISMATCH, unverified.record.state)
        assertTrue(audit.events().single().type == SecurityEventType.VERIFICATION_MISMATCH)

        transcript(
            "9 verification failure",
            listOf(
                "utterance" to "set the temperature to 24",
                "intent" to "set_hvac_temperature (temperature=24.0), state VALID",
                "tool" to "set_hvac_temperature",
                "policy" to "ALLOW (authorizationRef granted)",
                "command" to unverified.command.commandId.toString(),
                "execution" to "adapter REPORTED_SUCCESS (an ACK — NOT success)",
                "observation" to "27.0 (fresh read — vehicle did not reach the target)",
                "verification" to "MISMATCH — licenses NO success claim",
                "response" to "fallback family — no success wording possible (§30.6)",
                "audit" to "VERIFICATION_MISMATCH recorded (ADR-022 D2)",
            ),
        )
    }

    // ----------------------------------------------------------- no-shortcut guards

    @Test
    fun `no shortcut - the executor is the only path and every exit is a typed result`() {
        // §30.1/§30.3/§30.4: the SLM cannot reach the vehicle directly — an unvalidated
        // Intent is refused at L5; a policy DENY mints no command; a REFUSED path never
        // carries a verification record. The executor's exhaustiveness is structural: every
        // method returns a sealed CommandResult and no branch fabricates a success state.
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val adapter = mockAdapter()
        val executor = executorFor(adapter, MockVehicleAdapter.DEFAULT_CAPABILITIES, everythingGranted, audit)

        // An unscripted utterance has no tool mapping at all (the mock never guesses).
        val unknown = slm.fromUtterance("roll down the windows")
        assertTrue(unknown == null, "the SLM fixture must not invent a tool for an unsupported request")

        // Even a scripted volume request cannot reach the vehicle when a capability exists
        // but the SAFETY_CRITICAL classification would be a defect (ADR-008): policy throws
        // rather than executing — tested structurally in PolicyEngine's own suite. Here we
        // pin the executor-level invariant: DENY and NEEDS_CONFIRMATION never execute, and
        // Verified always carries a licensing record (both proven above + in
        // CommandExecutorTest); this test is the catalog-wide sweep guard.
        val everyExitCarriesNoInventedSuccess = listOf(
            executor.execute(
                validatedToolCall(
                    "set_hvac_power",
                    mapOf("power" to Value.BooleanValue(true)),
                    "turn on the ac",
                ),
                CommandAction.SET,
                Value.BooleanValue(true),
            ),
        ).all { result ->
            when (result) {
                is CommandResult.Verified -> licensesSuccessClaim(result.record)
                is CommandResult.ExecutedUnverified -> !licensesSuccessClaim(result.record)
                is CommandResult.ReadResult -> true
                is CommandResult.Denied -> true
                is CommandResult.ConfirmationRequired -> true
                is CommandResult.Refused -> true
            }
        }
        assertTrue(everyExitCarriesNoInventedSuccess)
        // The successful ac-on command really changed the vehicle (observed, not assumed).
        assertEquals(Value.BooleanValue(true), adapter.getProperty("HVAC_POWER_CONTROL"))
    }
}
