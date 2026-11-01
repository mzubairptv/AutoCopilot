package com.aurocopilot.tooling.mock

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.EntityValue
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID

/**
 * Deterministic mock SLM output (roadmap §20: "mock SLM output"; roadmap Phase 4: "Initially
 * use a deterministic/mock SLM output fixture").
 *
 * This is NOT a model and must never become one: it is a scripted fixture that emits the
 * same wire shape a real SLM provider would (a [Intent] with still-untrusted [Intent.arguments]),
 * so the deterministic downstream chain (L5 validation -> L6 policy -> command) can be built
 * and tested before any model exists (freeze principle 1: the SLM is not the authority —
 * everything downstream of this fixture treats its output as untrusted input).
 *
 * The real `LocalModelProvider` interface (spec §12) is Sprint 4 scope (needs ContextPack);
 * this fixture deliberately does not implement it.
 *
 * @param idGenerator injectable UUID source (deterministic tests)
 * @param clock injectable time source (deterministic tests)
 */
class MockSlmOutput(
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    /**
     * Builds a PARSED [Intent] proposing [toolName] with [arguments] (raw, untrusted —
     * downstream validation is the Intent Validator's job, never skipped).
     */
    fun intent(
        toolName: String,
        arguments: Map<String, Value> = emptyMap(),
        target: String = "",
        // ADR-125: a sentence that carries a number says it, or the value rule would (rightly) refuse it.
        rawUtterance: String = "mock: $toolName" + arguments.values.filterIsInstance<Value.NumberValue>().joinToString("") { " ${it.v}" },
        language: Language = Language.EN,
        responseMode: ResponseMode = ResponseMode.CONFIRM_RESULT,
    ): Intent = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = idGenerator(),
        turnId = idGenerator(),
        userRequestId = idGenerator(),
        intent = toolName,
        target = target,
        entities = arguments.mapValues { (_, value) -> value.toEntityValue() },
        // Slot values coerced toward the requested tool's schema — STILL UNTRUSTED (spec §1).
        arguments = arguments,
        contextRequirements = emptyList(),
        requestedTool = toolName,
        confidence = MOCK_CONFIDENCE,
        ambiguityState = AmbiguityState.RESOLVED,
        responseMode = responseMode,
        rawUtterance = rawUtterance,
        language = language,
        state = IntentState.PARSED,
        timestamp = clock(),
    )

    /**
     * Scripted English fixtures for the MVP catalog (roadmap §28's demo scenario set seeds
     * the eventual full set; Sprint 2 keeps the deterministic happy-path + no-match cases).
     * Unknown utterances yield `null` — the mock never guesses a tool.
     */
    fun fromUtterance(utterance: String): Intent? {
        val normalized = utterance.trim().lowercase()
        val scripted = SCRIPTED[normalized] ?: return null
        return when (scripted) {
            "set_hvac_temperature" -> intent(
                toolName = scripted,
                arguments = mapOf("temperature" to Value.NumberValue(22.0)),
                target = "HVAC",
                rawUtterance = utterance,
            )

            "set_hvac_power" -> intent(
                toolName = scripted,
                arguments = mapOf("power" to Value.BooleanValue(true)),
                target = "HVAC",
                rawUtterance = utterance,
            )

            "set_fan_speed" -> intent(
                toolName = scripted,
                arguments = mapOf("speed" to Value.NumberValue(5.0)),
                target = "HVAC",
                rawUtterance = utterance,
            )

            "set_audio_volume" -> intent(
                toolName = scripted,
                arguments = mapOf("level" to Value.NumberValue(50.0)),
                target = "AUDIO",
                rawUtterance = utterance,
            )

            else -> intent(toolName = scripted, target = targetFor(scripted), rawUtterance = utterance)
        }
    }

    private fun targetFor(toolName: String): String = when {
        toolName.startsWith("get_hvac") || toolName.startsWith("set_hvac") -> "HVAC"
        toolName.startsWith("get_audio") || toolName.startsWith("set_audio") -> "AUDIO"
        else -> ""
    }

    private fun Value.toEntityValue(): EntityValue = when (this) {
        is Value.StringValue -> EntityValue.StringValue(v)
        is Value.NumberValue -> EntityValue.NumberValue(v)
        is Value.BooleanValue -> EntityValue.BooleanValue(v)
        Value.NullValue -> throw IllegalArgumentException(
            "MockSlmOutput: a raw slot extraction cannot be null (spec §1 EntityValue has no null)"
        )
    }

    companion object {
        /**
         * Fixed self-reported confidence for a deterministic fixture. Advisory only — never
         * a validation or policy input (spec §1 / Phase 0.2 Part 9).
         */
        const val MOCK_CONFIDENCE: Float = 0.99f

        private val SCRIPTED: Map<String, String> = mapOf(
            "set the temperature to 22" to "set_hvac_temperature",
            "turn on the ac" to "set_hvac_power",
            "set fan speed to 5" to "set_fan_speed",
            "set the volume to 50" to "set_audio_volume",
            "what is the hvac state" to "get_hvac_state",
            "what is the audio state" to "get_audio_state",
            "what can you control" to "get_vehicle_capabilities",
            "what is the vehicle state" to "get_vehicle_state",
        )
    }
}
