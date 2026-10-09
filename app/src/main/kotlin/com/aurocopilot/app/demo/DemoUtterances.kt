package com.aurocopilot.app.demo

/**
 * The §28 demo utterances, single-sourced (review plan 2026-10-04, R1).
 *
 * The same utterance used to be written out in up to three places — as the transcript column of
 * a [DemoScenarioSpec], as the text [DemoRunner] actually drives, as the post-normalization key
 * in [DemoSlmScripts] — so rewording one scenario meant hunting its copies in two other files,
 * and a copy MISSED in [DemoSlmScripts] was a demo-time failure (the fake raises on an unkeyed
 * utterance) rather than a review-time finding.
 *
 * ## Contract of a constant here
 *
 *  - **Byte-identical text.** Extracting them changed no byte, only who owns it. `DemoRunnerTest`
 *    pins scenario OUTCOMES, not these strings; the text itself is pinned only where a test repeats
 *    it (`TransportWiringTest`: [EN_SET_TEMP_24]; `FullAgentTurnIntegrationTest`: [EN_SET_TEMP_22],
 *    [RU_SET_TEMP_22], [MIXED_SET_AC_22]) — a reword here is caught by the demo, not by a pin.
 *  - **A key in [DemoSlmScripts] is POST-NORMALIZATION text** (see that file's KDoc): for
 *    every utterance here, the typed form and the normalized form coincide — if a normalization
 *    rule ever changes that (as `ac` → `AC` already does for the power phrasings), the constant
 *    must NOT be used as a script key without re-checking, and the demo fails loudly rather
 *    than silently guessing.
 *  - **Eval rows do NOT use these constants.** `RealSlmEvalMain` keeps its own literal rows even
 *    where a row repeats a §28 utterance: ADR-034 D2 versions the row set (`EVAL_SET_VERSION`),
 *    so a demo reword must never silently change the measured instrument (guardian review
 *    2026-10-09).
 *
 * Scenario-specific utterances used once (or composed, like scenario 5's two-turn pair) stay
 * inline at their site: a constant with one reader is indirection, not deduplication.
 */
object DemoUtterances {

    // -- EN, supported SET (scenarios 1, 5-first-turn, 9, 10, 12, 15) --
    const val EN_SET_TEMP_24 = "set the temperature to 24"
    const val EN_SET_TEMP_22 = "set the temperature to 22"

    // -- Roman Urdu SET (scenarios 2, 10 (barge-in turn), 12) --
    const val RU_SET_TEMP_22 = "temperature 22 pe set kar do"

    // -- Urdu-script SET (scenario 3) --
    const val UR_SET_TEMP_22 = "درجہ حرارت 22 ڈگری کر دو"

    // -- Code-switched SET (scenarios 4, 12) --
    const val MIXED_SET_AC_22 = "AC 22 pe kar do"

    // -- Scenario 5's contextual follow-up (the second turn of the pair) --
    const val EN_MAKE_IT_24 = "make it 24"

    // -- Read family (scenario 6) --
    const val EN_READ_HVAC_STATE = "what is the hvac state"

    // -- Scenario 7: outside the frozen catalog, refused --
    const val EN_UNSUPPORTED_LIGHTS = "turn on the interior lights"

    // -- Scenario 8: the permission-denial target --
    const val EN_SET_VOLUME_50 = "set the volume to 50"

    // -- Scenario 11: the clarification boundary case --
    const val EN_AMBIGUOUS_COMFORT = "make it comfortable"

    // -- The three graph-routed questions (scenarios 13, 14, 16): the spec's transcript --
    //    column and the utterance the runner drives must not drift apart.
    const val EN_KNOWLEDGE_TIRE_PRESSURE = "what is the recommended tire pressure"
    const val EN_PREFERENCE_TEMPERATURE = "my temperature preference"
    const val EN_KNOWLEDGE_TEMP_DRIVING = "what is the recommended temperature while driving"
}
