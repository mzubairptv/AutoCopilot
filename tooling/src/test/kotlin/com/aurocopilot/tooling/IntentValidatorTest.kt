package com.aurocopilot.tooling

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.mock.MockSlmOutput
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): the L5 Intent Validator (Phase 0.2 Part 8, roadmap
 * §20) — schema validation happens here, BEFORE any ToolCall exists (spec §2).
 */
class IntentValidatorTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var idCounter = 0
    private val nextId = { UUID.nameUUIDFromBytes("validator-id-${idCounter++}".toByteArray()) }

    private val registry = ToolRegistry()
    private val validator = IntentValidator(
        toolRegistry = registry,
        idGenerator = nextId,
        clock = { t0 },
    )

    /** PARSED intent proposing the named tool with the given (untrusted) arguments. */
    private fun intent(
        toolName: String,
        arguments: Map<String, Value> = emptyMap(),
        state: IntentState = IntentState.PARSED,
        ambiguityState: AmbiguityState = AmbiguityState.RESOLVED,
        requestedTool: String? = toolName,
        rawUtterance: String = "utterance for $toolName",
    ) = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = UUID.nameUUIDFromBytes("intent-$toolName-${arguments.hashCode()}".toByteArray()),
        turnId = UUID.nameUUIDFromBytes("turn".toByteArray()),
        userRequestId = UUID.nameUUIDFromBytes("request".toByteArray()),
        intent = toolName,
        target = "HVAC",
        entities = emptyMap(),
        arguments = arguments,
        contextRequirements = emptyList(),
        requestedTool = requestedTool,
        confidence = MockSlmOutput.MOCK_CONFIDENCE,
        ambiguityState = ambiguityState,
        responseMode = ResponseMode.CONFIRM_RESULT,
        rawUtterance = rawUtterance,
        language = Language.EN,
        state = state,
        timestamp = t0,
    )

    // ---- happy path ----

    @Test
    fun `valid arguments advance the intent to VALID and produce a schema-validated ToolCall`() {
        val result = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted

        assertEquals(IntentState.VALID, result.intent.state)
        val toolCall = result.toolCall
        assertEquals("set_hvac_temperature", toolCall.toolName)
        assertEquals(result.intent.intentId, toolCall.intentId)
        assertEquals("HVAC_TEMPERATURE_CONTROL", toolCall.requiredCapability)
        assertEquals(SafetyClassification.COMFORT, toolCall.safetyClassification)
        assertEquals(mapOf("temperature" to Value.NumberValue(22.0)), toolCall.boundArguments)
    }

    @Test
    fun `optional parameters bind when supplied and are omitted when absent`() {
        val withZone = validator.validate(
            intent(
                "set_hvac_temperature",
                mapOf(
                    "temperature" to Value.NumberValue(22.0),
                    "zone" to Value.StringValue("DRIVER"),
                ),
            )
        ) as IntentValidationResult.Accepted
        assertEquals(
            mapOf(
                "temperature" to Value.NumberValue(22.0),
                "zone" to Value.StringValue("DRIVER"),
            ),
            withZone.toolCall.boundArguments,
        )

        val withoutZone = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted
        assertTrue("zone" !in withoutZone.toolCall.boundArguments)
    }

    @Test
    fun `zero-parameter read tools validate trivially`() {
        for (name in listOf("get_vehicle_capabilities", "get_vehicle_state", "get_hvac_state", "get_audio_state")) {
            val result = validator.validate(intent(name)) as IntentValidationResult.Accepted
            assertEquals(SafetyClassification.READ_ONLY, result.toolCall.safetyClassification)
            assertEquals(IntentState.VALID, result.intent.state)
        }
    }

    // ---- tool resolution (state REJECTED per spec §1) ----

    @Test
    fun `no matching tool rejects the intent as REJECTED, never silently drops it`() {
        val result = validator.validate(intent("set_interior_light")) as IntentValidationResult.Rejected
        assertEquals(IntentState.REJECTED, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
    }

    @Test
    fun `requestedTool takes precedence over intent name when resolving the tool`() {
        val mismatched = intent("set_hvac_temperature", requestedTool = "set_fan_speed")
            .copy(arguments = mapOf("speed" to Value.NumberValue(3.0)))
        val result = validator.validate(mismatched) as IntentValidationResult.Accepted
        assertEquals("set_fan_speed", result.toolCall.toolName)
        assertEquals("HVAC_FAN_CONTROL", result.toolCall.requiredCapability)
    }

    // ---- schema validation failures (state INVALID per Part 8) ----

    @Test
    fun `missing required argument is INVALID`() {
        val result = validator.validate(intent("set_hvac_temperature")) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
    }

    @Test
    fun `wrong argument type is INVALID`() {
        val result = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.StringValue("warm")))
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `out-of-range number is INVALID (spec 3-1 placeholder bounds)`() {
        for (value in listOf(15.9, 30.1)) {
            val result = validator.validate(
                intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(value)))
            ) as IntentValidationResult.Rejected
            assertEquals(IntentState.INVALID, result.intent.state)
        }
        // inclusive bounds
        for (value in listOf(16.0, 30.0)) {
            val result = validator.validate(
                intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(value)))
            )
            assertTrue(result is IntentValidationResult.Accepted)
        }
    }

    @Test
    fun `value outside the zone enum's closed set is INVALID`() {
        val result = validator.validate(
            intent(
                "set_hvac_temperature",
                mapOf(
                    "temperature" to Value.NumberValue(22.0),
                    "zone" to Value.StringValue("TRUNK"),
                ),
            )
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `unknown argument key is INVALID (fail-closed shape check)`() {
        val result = validator.validate(
            intent(
                "set_hvac_temperature",
                mapOf(
                    "temperature" to Value.NumberValue(22.0),
                    "turbo" to Value.BooleanValue(true),
                ),
            )
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `boolean slot with a non-boolean value is INVALID`() {
        val result = validator.validate(
            intent("set_hvac_power", mapOf("power" to Value.NumberValue(1.0)))
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `string-typed parameter rejects non-string values and binds exact strings`() {
        // No MVP-catalog tool declares a STRING parameter, so register a conforming test tool
        // to exercise the STRING branch of the schema validation (fail-closed branch check).
        val localRegistry = ToolRegistry(initial = emptyList()).apply {
            register(
                Tool(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    name = "test_set_label",
                    schema = com.aurocopilot.domain.ToolSchema(
                        parameters = mapOf(
                            "label" to com.aurocopilot.domain.ParameterSpec(
                                type = com.aurocopilot.domain.ParameterType.STRING,
                                required = true,
                                enumValues = null,
                                min = null,
                                max = null,
                            ),
                        ),
                    ),
                    capability = "HVAC",
                    safetyClassification = SafetyClassification.READ_ONLY,
                    execution = com.aurocopilot.domain.ExecutionSemantics.GET_PROPERTY,
                    verification = com.aurocopilot.domain.VerificationSemantics(
                        com.aurocopilot.domain.ToolVerificationStrategy.NONE,
                        com.aurocopilot.domain.ToleranceClass.EXACT_MATCH,
                    ),
                ),
            )
        }
        val localValidator = IntentValidator(
            toolRegistry = localRegistry,
            idGenerator = nextId,
            clock = { t0 },
        )

        val bad = localValidator.validate(
            intent("test_set_label", mapOf("label" to Value.NumberValue(7.0)))
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, bad.intent.state)

        val good = localValidator.validate(
            intent("test_set_label", mapOf("label" to Value.StringValue("driver")))
        ) as IntentValidationResult.Accepted
        assertEquals(mapOf("label" to Value.StringValue("driver")), good.toolCall.boundArguments)
    }

    // ---- entry-state / ambiguity gates ----

    @Test
    fun `validation refuses intents not positioned for validation and leaves them untouched`() {
        for (state in listOf(IntentState.UNPARSED, IntentState.AMBIGUOUS, IntentState.VALID, IntentState.INVALID, IntentState.REJECTED)) {
            val raw = intent("set_fan_speed", mapOf("speed" to Value.NumberValue(3.0)), state = state)
            val result = validator.validate(raw) as IntentValidationResult.Rejected
            assertEquals(state, result.intent.state)
        }
    }

    @Test
    fun `NEEDS_CLARIFICATION intent is looped back as AMBIGUOUS, never handed to L5`() {
        val raw = intent(
            "set_fan_speed",
            mapOf("speed" to Value.NumberValue(3.0)),
            ambiguityState = AmbiguityState.NEEDS_CLARIFICATION,
        )
        val result = validator.validate(raw) as IntentValidationResult.Rejected
        assertEquals(IntentState.AMBIGUOUS, result.intent.state)
    }

    @Test
    fun `unsupported vehicle-domain wording rejects model-substituted legal writes before execution`() {
        val substitutedWrite = intent(
            "set_audio_volume",
            arguments = mapOf("level" to Value.NumberValue(1.0)),
            rawUtterance = "turn on the interior lights",
        )

        val result = validator.validate(substitutedWrite) as IntentValidationResult.Rejected

        assertEquals(IntentState.REJECTED, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
        assertTrue("unsupported vehicle domain" in result.internalDetail)
    }

    @Test
    fun `ambiguous wording asks for clarification even when the model picked a legal write`() {
        val substitutedWrite = intent(
            "set_hvac_temperature",
            arguments = mapOf("temperature" to Value.NumberValue(22.0)),
            rawUtterance = "make it comfortable",
        )

        val result = validator.validate(substitutedWrite) as IntentValidationResult.Rejected

        assertEquals(IntentState.AMBIGUOUS, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
        assertTrue("requiring clarification" in result.internalDetail)
    }

    @Test
    fun `clear supported hvac power wording is not caught by the semantic-risk guard`() {
        val result = validator.validate(
            intent(
                "set_hvac_power",
                arguments = mapOf("power" to Value.BooleanValue(true)),
                rawUtterance = "turn on the ac",
            )
        )

        assertTrue(result is IntentValidationResult.Accepted)
    }

    @Test
    fun `model confidence is never consulted by validation (Part 9)`() {
        // An intent with absurdly low confidence still validates — confidence is advisory.
        val lowConfidence = intent("set_fan_speed", mapOf("speed" to Value.NumberValue(3.0)))
            .copy(confidence = 0.01f)
        assertTrue(validator.validate(lowConfidence) is IntentValidationResult.Accepted)
    }

    @Test
    fun `validator is deterministic under injected id and clock`() {
        val first = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted
        val second = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted
        assertEquals(first.intent.intentId, second.intent.intentId)
        assertEquals(t0, second.toolCall.timestamp)
        // Distinct tool calls carry distinct toolCallIds from the injected generator.
        assertNotEquals(first.toolCall.toolCallId, second.toolCall.toolCallId)
    }
}
