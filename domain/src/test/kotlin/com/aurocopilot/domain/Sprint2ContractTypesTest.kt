package com.aurocopilot.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): Tool / ToolSchema / ParameterSpec contract shapes
 * (spec §3). The frozen MVP instances themselves are pinned in :tooling (MvpToolCatalog);
 * here we pin the structural rules any Tool must obey.
 */
class ToolTest {

    private fun parameterSpec(
        type: ParameterType = ParameterType.NUMBER,
        required: Boolean = true,
        enumValues: List<String>? = null,
        min: Double? = null,
        max: Double? = null,
    ) = ParameterSpec(type = type, required = required, enumValues = enumValues, min = min, max = max)

    private fun tool(
        execution: ExecutionSemantics = ExecutionSemantics.SET_PROPERTY,
        strategy: ToolVerificationStrategy = ToolVerificationStrategy.EVENT_DRIVEN,
        schema: ToolSchema = ToolSchema(emptyMap()),
        classification: SafetyClassification = SafetyClassification.COMFORT,
    ) = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_hvac_temperature",
        schema = schema,
        capability = "HVAC_TEMPERATURE_CONTROL",
        safetyClassification = classification,
        execution = execution,
        verification = VerificationSemantics(strategy, ToleranceClass.EXACT_MATCH),
    )

    @Test
    fun `parameterSpec allows enumValues only for ENUM type`() {
        assertFailsWith<IllegalStateException> {
            parameterSpec(type = ParameterType.NUMBER, enumValues = listOf("A"))
        }
        assertFailsWith<IllegalStateException> {
            parameterSpec(type = ParameterType.ENUM) // missing enumValues
        }
        parameterSpec(type = ParameterType.ENUM, enumValues = listOf("DRIVER")) // ok
    }

    @Test
    fun `parameterSpec allows min and max only for NUMBER type`() {
        assertFailsWith<IllegalStateException> {
            parameterSpec(type = ParameterType.BOOLEAN, min = 0.0)
        }
        assertFailsWith<IllegalStateException> {
            parameterSpec(type = ParameterType.STRING, max = 10.0)
        }
        parameterSpec(type = ParameterType.NUMBER, min = 16.0, max = 30.0) // ok
    }

    @Test
    fun `parameterSpec rejects min above max`() {
        assertFailsWith<IllegalStateException> {
            parameterSpec(type = ParameterType.NUMBER, min = 30.0, max = 16.0)
        }
    }

    @Test
    fun `parameterSpec rejects an empty enumValues list (closed set with no members is malformed)`() {
        assertFailsWith<IllegalStateException> {
            parameterSpec(type = ParameterType.ENUM, enumValues = emptyList())
        }
    }

    @Test
    fun `verification strategy NONE is only valid for GET_PROPERTY tools`() {
        assertFailsWith<IllegalStateException> {
            tool(execution = ExecutionSemantics.SET_PROPERTY, strategy = ToolVerificationStrategy.NONE)
        }
        tool(execution = ExecutionSemantics.GET_PROPERTY, strategy = ToolVerificationStrategy.NONE) // ok
        tool(execution = ExecutionSemantics.SET_PROPERTY, strategy = ToolVerificationStrategy.EVENT_DRIVEN) // ok
    }

    @Test
    fun `closed enum wire parses reject unknown values`() {
        assertFailsWith<IllegalArgumentException> { ExecutionSemantics.fromWire("SET_STATE") }
        assertFailsWith<IllegalArgumentException> { ToolVerificationStrategy.fromWire("MAGIC") }
        assertFailsWith<IllegalArgumentException> { ParameterType.fromWire("float") }
        assertEquals(ExecutionSemantics.SET_PROPERTY, ExecutionSemantics.fromWire("SET_PROPERTY"))
        assertEquals(ParameterType.NUMBER, ParameterType.fromWire("number"))
    }

    @Test
    fun `schemaVersion must equal CURRENT_SCHEMA_VERSION (ADR-015, ADR-018 D4 pass)`() {
        assertFailsWith<IllegalArgumentException> {
            tool().copy(schemaVersion = 0)
        }
    }

    @Test
    fun `schemaVersion from an unknown future version is rejected at construction (ADR-015)`() {
        assertFailsWith<IllegalArgumentException> {
            tool().copy(schemaVersion = CURRENT_SCHEMA_VERSION + 1)
        }
    }
}

/**
 * Unit Tests layer: ToolCall contract shape (spec §2) — including the load-bearing
 * construction rule that a ToolCall only exists after L5 schema validation succeeds.
 */
class ToolCallTest {

    private val toolCallId = java.util.UUID.nameUUIDFromBytes("toolCall-1".toByteArray())
    private val intentId = java.util.UUID.nameUUIDFromBytes("intent-1".toByteArray())
    private val t0 = java.time.Instant.parse("2026-01-01T00:00:00Z")

    private fun toolCall(schemaVersion: Int = CURRENT_SCHEMA_VERSION) = ToolCall(
        schemaVersion = schemaVersion,
        toolCallId = toolCallId,
        intentId = intentId,
        toolName = "set_hvac_temperature",
        boundArguments = mapOf("temperature" to Value.NumberValue(22.0)),
        requiredCapability = "HVAC_TEMPERATURE_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        timestamp = t0,
    )

    @Test
    fun `carries traceability FK back to the producing intent`() {
        assertEquals(intentId, toolCall().intentId)
    }

    @Test
    fun `schemaVersion must equal CURRENT_SCHEMA_VERSION (ADR-015, ADR-018 D4 pass)`() {
        assertFailsWith<IllegalArgumentException> { toolCall(schemaVersion = 0) }
    }

    @Test
    fun `schemaVersion from an unknown future version is rejected at construction (ADR-015)`() {
        assertFailsWith<IllegalArgumentException> { toolCall(schemaVersion = CURRENT_SCHEMA_VERSION + 1) }
    }

    @Test
    fun `blank toolName and requiredCapability are refused`() {
        assertFailsWith<IllegalArgumentException> { toolCall().copy(toolName = " ") }
        assertFailsWith<IllegalArgumentException> { toolCall().copy(requiredCapability = "") }
    }
}

/**
 * Unit Tests layer: Intent contract shape and pinned-order state machine (spec §1).
 */
class IntentTest {

    private fun intent(
        state: IntentState = IntentState.PARSED,
        confidence: Float = 0.9f,
    ) = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = java.util.UUID.nameUUIDFromBytes("intent".toByteArray()),
        turnId = java.util.UUID.nameUUIDFromBytes("turn".toByteArray()),
        userRequestId = java.util.UUID.nameUUIDFromBytes("request".toByteArray()),
        intent = "set_hvac_temperature",
        target = "HVAC",
        entities = mapOf("temperature" to EntityValue.NumberValue(22.0)),
        arguments = mapOf("temperature" to Value.NumberValue(22.0)),
        contextRequirements = listOf("HVAC_TEMPERATURE_CONTROL"),
        requestedTool = "set_hvac_temperature",
        confidence = confidence,
        ambiguityState = AmbiguityState.RESOLVED,
        responseMode = ResponseMode.CONFIRM_RESULT,
        rawUtterance = "set the temperature to 22",
        language = Language.EN,
        state = state,
        timestamp = java.time.Instant.parse("2026-01-01T00:00:00Z"),
    )

    @Test
    fun `confidence is bounded to the spec range`() {
        assertFailsWith<IllegalArgumentException> { intent(confidence = 1.5f) }
        assertFailsWith<IllegalArgumentException> { intent(confidence = -0.1f) }
        intent(confidence = 0.0f)
        intent(confidence = 1.0f)
    }

    @Test
    fun `schemaVersion from an unknown future version is rejected at construction (ADR-015)`() {
        assertFailsWith<IllegalArgumentException> {
            intent().copy(schemaVersion = CURRENT_SCHEMA_VERSION + 1)
        }
    }

    @Test
    fun `pinned-order transitions are forward-only`() {
        val parsed = intent(state = IntentState.UNPARSED).transitionTo(IntentState.PARSED)
        val resolved = parsed.transitionTo(IntentState.RESOLVED)
        assertEquals(IntentState.VALID, resolved.transitionTo(IntentState.VALID).state)
    }

    @Test
    fun `illegal transitions are rejected not coerced`() {
        assertFailsWith<IllegalStateException> {
            intent(state = IntentState.UNPARSED).transitionTo(IntentState.VALID)
        }
        assertFailsWith<IllegalStateException> {
            intent(state = IntentState.AMBIGUOUS).transitionTo(IntentState.PARSED) // backwards
        }
        assertFailsWith<IllegalStateException> {
            intent(state = IntentState.VALID).transitionTo(IntentState.INVALID) // terminal
        }
    }

    @Test
    fun `REJECTED is reachable from PARSED and RESOLVED only`() {
        assertEquals(IntentState.REJECTED, intent().transitionTo(IntentState.REJECTED).state)
        assertEquals(
            IntentState.REJECTED,
            intent(state = IntentState.RESOLVED).transitionTo(IntentState.REJECTED).state,
        )
    }

    @Test
    fun `schemaVersion must equal CURRENT_SCHEMA_VERSION (ADR-015, ADR-018 D4 pass)`() {
        assertFailsWith<IllegalArgumentException> { intent().copy(schemaVersion = 0) }
    }

    @Test
    fun `closed enum wire parses reject unknown values`() {
        assertFailsWith<IllegalArgumentException> { Language.fromWire("DE") }
        assertFailsWith<IllegalArgumentException> { IntentState.fromWire("MAYBE") }
        assertFailsWith<IllegalArgumentException> { ResponseMode.fromWire("SHOUT") }
        assertFailsWith<IllegalArgumentException> { AmbiguityState.fromWire("PERHAPS") }
        // VehicleZone: the catalog's optional zone parameter enum — closed set (spec §3.1).
        assertFailsWith<IllegalArgumentException> { VehicleZone.fromWire("REAR") }
        assertFailsWith<IllegalArgumentException> { VehicleZone.fromWire("driver") } // exact match only
        assertFailsWith<IllegalArgumentException> { VehicleZone.fromWire("") }
        assertEquals(VehicleZone.DRIVER, VehicleZone.fromWire("DRIVER"))
        assertEquals(VehicleZone.ALL, VehicleZone.fromWire("ALL"))
    }

    @Test
    fun `entity values coerce into the post-coercion Value space`() {
        assertEquals(Value.StringValue("DRIVER"), EntityValue.StringValue("DRIVER").toValue())
        assertEquals(Value.NumberValue(22.0), EntityValue.NumberValue(22.0).toValue())
        assertEquals(Value.BooleanValue(true), EntityValue.BooleanValue(true).toValue())
        assertTrue(EntityValue.StringValue("DRIVER").toValue() is Value.StringValue)
    }
}

/**
 * Unit Tests layer: CommandLifecycleState — the pinned §13.1 transition graph vocabulary.
 * The tracker enforcing it is tested in :tooling.
 */
class CommandLifecycleStateTest {

    @Test
    fun `happy path follows the pinned order`() {
        assertEquals(CommandLifecycleState.VALIDATED, CommandLifecycleState.CREATED.successor)
        assertEquals(CommandLifecycleState.POLICY_CHECKED, CommandLifecycleState.VALIDATED.successor)
        assertEquals(CommandLifecycleState.AUTHORIZED, CommandLifecycleState.POLICY_CHECKED.successor)
        assertEquals(CommandLifecycleState.EXECUTING, CommandLifecycleState.AUTHORIZED.successor)
        assertEquals(CommandLifecycleState.REPORTED, CommandLifecycleState.EXECUTING.successor)
        assertEquals(CommandLifecycleState.VERIFYING, CommandLifecycleState.REPORTED.successor)
        assertEquals(CommandLifecycleState.VERIFIED, CommandLifecycleState.VERIFYING.successor)
        assertNull(CommandLifecycleState.VERIFIED.successor)
    }

    @Test
    fun `CREATED can never jump to EXECUTING (no-shortcut rule)`() {
        assertTrue(CommandLifecycleState.EXECUTING !in CommandLifecycleState.LEGAL_TRANSITIONS.getValue(CommandLifecycleState.CREATED))
    }

    @Test
    fun `only DENIED and EXECUTION_FAILED and VERIFIED are terminal`() {
        assertEquals(
            setOf(
                CommandLifecycleState.VERIFIED,
                CommandLifecycleState.DENIED,
                CommandLifecycleState.EXECUTION_FAILED,
            ),
            CommandLifecycleState.TERMINAL_STATES,
        )
    }

    @Test
    fun `LEGAL_TRANSITIONS is exactly the spec 13-1 graph - nothing more, nothing less`() {
        // ADR-018 D3 amended the pinned graph with the verification-failure escape
        // VERIFYING -> EXECUTION_FAILED; VERIFIED remains the only success terminal.
        val pinned = mapOf(
            CommandLifecycleState.CREATED to setOf(CommandLifecycleState.VALIDATED),
            CommandLifecycleState.VALIDATED to setOf(
                CommandLifecycleState.POLICY_CHECKED,
                CommandLifecycleState.DENIED,
            ),
            CommandLifecycleState.POLICY_CHECKED to setOf(
                CommandLifecycleState.AUTHORIZED,
                CommandLifecycleState.DENIED,
            ),
            CommandLifecycleState.AUTHORIZED to setOf(
                CommandLifecycleState.EXECUTING,
                CommandLifecycleState.DENIED,
            ),
            CommandLifecycleState.EXECUTING to setOf(
                CommandLifecycleState.REPORTED,
                CommandLifecycleState.EXECUTION_FAILED,
            ),
            CommandLifecycleState.REPORTED to setOf(CommandLifecycleState.VERIFYING),
            CommandLifecycleState.VERIFYING to setOf(
                CommandLifecycleState.VERIFIED,
                CommandLifecycleState.EXECUTION_FAILED, // ADR-018 D3 failure escape
            ),
            CommandLifecycleState.VERIFIED to emptySet(),
            CommandLifecycleState.DENIED to emptySet(),
            CommandLifecycleState.EXECUTION_FAILED to emptySet(),
        )
        assertEquals(pinned, CommandLifecycleState.LEGAL_TRANSITIONS)
        // Every state is accounted for and no state is its own successor (no self-loops).
        assertEquals(CommandLifecycleState.entries.toSet(), pinned.keys)
        for ((from, targets) in pinned) {
            assertTrue(from !in targets, "no self-loop allowed at $from (spec §13.1)")
        }
    }
}
