package com.aurocopilot.app.demo

/**
 * The demo's FakeSlmProvider script (ADR-025 D2): utterance (the normalized turn text) ->
 * raw model envelope text, in the same envelope style as `FakeSlmProvider.defaultScript()`
 * (omit `ambiguityState`/`responseMode` -> decoder defaults RESOLVED/CONFIRM_RESULT; the
 * clarify envelope carries NEEDS_CLARIFICATION explicitly so the L5 boundary rule fires).
 *
 * Each envelope is a SINGLE raw string (no concatenation): a JSON envelope never contains
 * three consecutive quotes, so one raw literal is exactly the JSON text the decoder sees —
 * a split literal is where a quote silently lands in the wrong fragment.
 *
 * The fake NEVER guesses: an utterance absent from this map raises `SlmProviderException`
 * and the runner FAILS loudly — a missing script entry is a demo defect, never a silent
 * fallback (same honesty rule as the fixture itself).
 */
object DemoSlmScripts {

    fun standard(): Map<String, String> = mapOf(
        // 1. EN command
        "set the temperature to 24" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.97,"language":"EN","arguments":{"temperature":24.0}}""",
        // 2. ROMAN_UR command
        "temperature 22 pe set kar do" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.93,"language":"ROMAN_UR","arguments":{"temperature":22.0}}""",
        // 3. UR_SCRIPT command
        "درجہ حرارت 22 ڈگری کر دو" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.95,"language":"UR_SCRIPT","arguments":{"temperature":22.0}}""",
        // 4. MIXED code-switch command
        "AC 22 pe kar do" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.9,"language":"MIXED","arguments":{"temperature":22.0}}""",
        // 5. contextual pair
        "set the temperature to 22" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.97,"language":"EN","arguments":{"temperature":22.0}}""",
        "make it 24" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.88,"language":"EN","arguments":{"temperature":24.0}}""",
        // 6. read query
        "what is the hvac state" to
            """{"intent":"get_hvac_state","requestedTool":"get_hvac_state","target":"HVAC","confidence":0.98,"language":"EN","arguments":{}}""",
        // 7. unsupported feature (tool outside the frozen catalog — validation refuses)
        "turn on the interior lights" to
            """{"intent":"set_interior_light","requestedTool":"set_interior_light","target":"INTERIOR","confidence":0.9,"language":"EN","arguments":{"color":"blue"}}""",
        // 8. permission-denial target
        "set the volume to 50" to
            """{"intent":"set_audio_volume","requestedTool":"set_audio_volume","target":"AUDIO","confidence":0.96,"language":"EN","arguments":{"level":50.0}}""",
        // 11. ambiguous request -> NEEDS_CLARIFICATION (L5 boundary rule; never executes)
        "make it comfortable" to
            """{"intent":"clarify","requestedTool":null,"target":"","confidence":0.6,"language":"EN","ambiguityState":"NEEDS_CLARIFICATION","arguments":{}}""",
    )
}