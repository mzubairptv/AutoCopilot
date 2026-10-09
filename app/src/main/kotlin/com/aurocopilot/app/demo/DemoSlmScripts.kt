package com.aurocopilot.app.demo

/**
 * The demo's FakeSlmProvider script (ADR-025 D2): utterance (the normalized turn text) ->
 * raw model envelope text, in the same envelope style as `FakeSlmProvider.defaultScript()`
 * (omit `ambiguityState`/`responseMode` -> decoder defaults RESOLVED/CONFIRM_RESULT; the
 * clarify envelope carries NEEDS_CLARIFICATION explicitly so the L5 boundary rule fires).
 *
 * Every envelope text is produced by ONE builder ([envelope]) rather than hand-split
 * literals: a JSON envelope never contains three consecutive quotes, and a single
 * construction point is where a quoting mistake cannot hide.
 *
 * ## Key discipline: keys are POST-NORMALIZATION text
 *
 * `CommandTurnProcessor` normalizes the utterance (TextNormalizer) BEFORE the pack is
 * assembled, and the fake reads the pack's last-turn summary — so a key must be what the
 * normalizer PRODUCES, not what the driver typed. Two consequences this script accounts
 * for (both verified against the rule set):
 *
 *  - the automotive-synonym rule rewrites `ac` -> `AC` (uppercase), so the power keys
 *    spell `AC`, not `ac`;
 *  - the unit rule rewrites `degrees`/`°C` after a number -> `celsius`, so the
 *    "...degrees" phrasings are keyed as `... celsius`.
 *
 * ## Coverage
 *
 * [standard] covers ALL EIGHT frozen catalog tools (spec §3.1) in the three registers the
 * deterministic rung ships (EN / Roman Urdu / Urdu script), with bounded generated numeric
 * coverage (temperatures 16–30, fan speeds 0–7, volume in tens) — the shell's first-run
 * card names exactly these capabilities, so a scripted utterance the card invites MUST
 * resolve instead of answering "didn't understand". This is still a FIXTURE, not a model:
 * an utterance absent from the map raises and answers fail-closed — the fake never
 * guesses (unchanged invariant). Arbitrary phrasings beyond the keyed forms remain the
 * real-SLM rung's job (`aaos.slmBinding`).
 *
 * The fake NEVER guesses: an utterance absent from this map raises `SlmProviderException`
 * and the runner FAILS loudly — a missing script entry is a demo defect, never a silent
 * fallback (same honesty rule as the fixture itself).
 */
object DemoSlmScripts {

    /**
     * The standard script: the hand-authored base (scenario set + boundary cases) plus the
     * generated numeric coverage. Both halves are deterministic data; nothing here decides
     * anything at runtime beyond the map lookup itself.
     */
    fun standard(): Map<String, String> = buildMap {
        putAll(baseScript())
        putAll(numericCoverage())
    }

    /**
     * Hand-authored entries: the §28 scenario set verbatim (these keys are pinned by
     * `DemoRunnerTest`, `TransportWiringTest` and the device proofs — do not reword),
     * register variants for the power/fan/read tools, and the boundary cases
     * (unsupported tool, clarification).
     */
    private fun baseScript(): Map<String, String> = mapOf(
        // 1. EN command
        DemoUtterances.EN_SET_TEMP_24 to
            envelope("set_hvac_temperature", "HVAC", "EN", 0.97, """{"temperature":24.0}"""),
        // 2. ROMAN_UR command
        DemoUtterances.RU_SET_TEMP_22 to
            envelope("set_hvac_temperature", "HVAC", "ROMAN_UR", 0.93, """{"temperature":22.0}"""),
        // 3. UR_SCRIPT command
        DemoUtterances.UR_SET_TEMP_22 to
            envelope("set_hvac_temperature", "HVAC", "UR_SCRIPT", 0.95, """{"temperature":22.0}"""),
        // 4. MIXED code-switch command
        DemoUtterances.MIXED_SET_AC_22 to
            envelope("set_hvac_temperature", "HVAC", "MIXED", 0.9, """{"temperature":22.0}"""),
        // 5. contextual pair
        DemoUtterances.EN_SET_TEMP_22 to
            envelope("set_hvac_temperature", "HVAC", "EN", 0.97, """{"temperature":22.0}"""),
        DemoUtterances.EN_MAKE_IT_24 to
            envelope("set_hvac_temperature", "HVAC", "EN", 0.88, """{"temperature":24.0}"""),
        // 6. read query
        DemoUtterances.EN_READ_HVAC_STATE to
            envelope("get_hvac_state", "HVAC", "EN", 0.98),
        // 7. unsupported feature (tool outside the frozen catalog — validation refuses)
        DemoUtterances.EN_UNSUPPORTED_LIGHTS to
            envelope("set_interior_light", "INTERIOR", "EN", 0.9, """{"color":"blue"}"""),
        // 8. permission-denial target
        DemoUtterances.EN_SET_VOLUME_50 to
            envelope("set_audio_volume", "AUDIO", "EN", 0.96, """{"level":50.0}"""),
        // 11. ambiguous request -> NEEDS_CLARIFICATION (L5 boundary rule; never executes)
        DemoUtterances.EN_AMBIGUOUS_COMFORT to
            """{"intent":"clarify","requestedTool":null,"target":"","confidence":0.6,"language":"EN","ambiguityState":"NEEDS_CLARIFICATION","arguments":{}}""",

        // ---- HVAC power (the first-run card's "turn it on or off") ----
        // Keyed with `AC` (uppercase): the normalizer's synonym rule rewrites `ac` -> `AC`,
        // so the post-normalization text carries the uppercase form whatever was typed.
        "turn on the AC" to
            envelope("set_hvac_power", "HVAC", "EN", 0.94, """{"power":true}"""),
        "turn off the AC" to
            envelope("set_hvac_power", "HVAC", "EN", 0.94, """{"power":false}"""),
        "AC on" to
            envelope("set_hvac_power", "HVAC", "MIXED", 0.92, """{"power":true}"""),
        "AC off" to
            envelope("set_hvac_power", "HVAC", "MIXED", 0.92, """{"power":false}"""),
        "AC on kar do" to
            envelope("set_hvac_power", "HVAC", "MIXED", 0.93, """{"power":true}"""),
        "AC off kar do" to
            envelope("set_hvac_power", "HVAC", "MIXED", 0.93, """{"power":false}"""),
        "AC chalao" to
            envelope("set_hvac_power", "HVAC", "MIXED", 0.91, """{"power":true}"""),
        "AC band kar do" to
            envelope("set_hvac_power", "HVAC", "MIXED", 0.91, """{"power":false}"""),
        "اے سی آن کرو" to
            envelope("set_hvac_power", "HVAC", "UR_SCRIPT", 0.93, """{"power":true}"""),
        "اے سی بند کرو" to
            envelope("set_hvac_power", "HVAC", "UR_SCRIPT", 0.93, """{"power":false}"""),

        // ---- reads the first-run card names ----
        "what is the audio state" to
            envelope("get_audio_state", "AUDIO", "EN", 0.97),
        "what is the vehicle state" to
            envelope("get_vehicle_state", "", "EN", 0.97),
        "what can you control" to
            envelope("get_vehicle_capabilities", "", "EN", 0.96),
        "what are the vehicle capabilities" to
            envelope("get_vehicle_capabilities", "", "EN", 0.96),
        "audio state batao" to
            envelope("get_audio_state", "AUDIO", "ROMAN_UR", 0.94),
        "vehicle state batao" to
            envelope("get_vehicle_state", "", "ROMAN_UR", 0.94),
        "gari kya kar sakti hai" to
            envelope("get_vehicle_capabilities", "", "ROMAN_UR", 0.93),
        "آڈیو کی حالت بتاؤ" to
            envelope("get_audio_state", "AUDIO", "UR_SCRIPT", 0.94),
        "گاڑی کی حالت بتاؤ" to
            envelope("get_vehicle_state", "", "UR_SCRIPT", 0.94),
        "یہ گاڑی کیا کر سکتی ہے" to
            envelope("get_vehicle_capabilities", "", "UR_SCRIPT", 0.93),
    )

    /**
     * Generated numeric coverage — the deterministic rung's answer to "the card invites a
     * number the base script never keyed". Bounded on purpose: full-range EN for the three
     * numeric tools, and the common setpoints in the Urdu registers. Every entry is the
     * same envelope the hand-authored ones produce.
     */
    private fun numericCoverage(): Map<String, String> = buildMap {
        // Temperature: schema range 16–30, EN plain + the degrees->celsius normalized form;
        // Roman-Urdu and Urdu-script variants for the common setpoints.
        for (t in 16..30) {
            this["set the temperature to $t"] =
                envelope("set_hvac_temperature", "HVAC", "EN", 0.96, """{"temperature":$t.0}""")
            this["set the temperature to $t celsius"] =
                envelope("set_hvac_temperature", "HVAC", "EN", 0.96, """{"temperature":$t.0}""")
        }
        for (t in setOf(18, 20, 22, 24, 26, 28)) {
            this["temperature $t pe set kar do"] =
                envelope("set_hvac_temperature", "HVAC", "ROMAN_UR", 0.92, """{"temperature":$t.0}""")
            this["temperature $t kar do"] =
                envelope("set_hvac_temperature", "HVAC", "ROMAN_UR", 0.91, """{"temperature":$t.0}""")
            this["درجہ حرارت $t کر دو"] =
                envelope("set_hvac_temperature", "HVAC", "UR_SCRIPT", 0.94, """{"temperature":$t.0}""")
            this["درجہ حرارت $t ڈگری کر دو"] =
                envelope("set_hvac_temperature", "HVAC", "UR_SCRIPT", 0.94, """{"temperature":$t.0}""")
        }

        // Fan speed: schema range 0–7, all three registers.
        for (s in 0..7) {
            this["set fan speed to $s"] =
                envelope("set_fan_speed", "HVAC", "EN", 0.95, """{"speed":$s.0}""")
            this["fan speed $s kar do"] =
                envelope("set_fan_speed", "HVAC", "ROMAN_UR", 0.92, """{"speed":$s.0}""")
            this["پنکھا $s مقرر کریں"] =
                envelope("set_fan_speed", "HVAC", "UR_SCRIPT", 0.93, """{"speed":$s.0}""")
        }

        // Volume: schema range 0–100; EN in tens, Urdu registers at the common stops.
        for (v in 0..100 step 10) {
            this["set the volume to $v"] =
                envelope("set_audio_volume", "AUDIO", "EN", 0.95, """{"level":$v.0}""")
        }
        for (v in setOf(0, 20, 40, 60, 80, 100)) {
            this["volume $v kar do"] =
                envelope("set_audio_volume", "AUDIO", "ROMAN_UR", 0.92, """{"level":$v.0}""")
            this["آواز $v کر دو"] =
                envelope("set_audio_volume", "AUDIO", "UR_SCRIPT", 0.93, """{"level":$v.0}""")
        }
    }

    /**
     * One envelope shape, constructed once: the exact field set and order the decoder and
     * every existing fixture produce (`requestedTool` mirrors `intent`; `arguments` is
     * pre-rendered JSON so numeric/boolean shapes stay explicit at each call site).
     */
    private fun envelope(
        tool: String,
        target: String,
        language: String,
        confidence: Double,
        argumentsJson: String = "{}",
    ): String =
        """{"intent":"$tool","requestedTool":"$tool","target":"$target","confidence":$confidence,"language":"$language","arguments":$argumentsJson}"""
}