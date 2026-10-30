package com.aurocopilot.app.demo

/**
 * Roadmap §28 Final Demo Scenario Set — the 16 scenarios, as repo-carried definitions
 * (ADR-025 D3). Each row names the scenario, the driving utterance (the "intent" column
 * of the transcript), and the expected outcome at the COMPOSED rung.
 *
 * Rung note (why this is not a copy of `Sprint10ScenarioSuiteTest`): that suite proves the
 * executor-only chain at the :tooling test rung (Part 27 forbids :tooling from depending on
 * :app, so the definitions cannot be literally shared without a new shared module). This
 * demo drives the FULL composed graph — text turn pipeline + voice session + multi-source
 * context graph — and asserts at that rung; the suite's per-step transcripts are not
 * duplicated here.
 */
data class DemoScenarioSpec(
    val id: Int,
    val title: String,
    val intent: String,
    val expected: String,
)

val DEMO_SCENARIOS: List<DemoScenarioSpec> = listOf(
    DemoScenarioSpec(1, "English command", DemoUtterances.EN_SET_TEMP_24,
        "Verified SET through the full chain; verification-gated success wording (EN)"),
    DemoScenarioSpec(2, "Roman Urdu command", DemoUtterances.RU_SET_TEMP_22,
        "Verified SET; register-adaptive success wording (ROMAN_UR)"),
    DemoScenarioSpec(3, "Urdu command", DemoUtterances.UR_SET_TEMP_22,
        "Verified SET; register-adaptive success wording (UR_SCRIPT)"),
    DemoScenarioSpec(4, "Mixed command", DemoUtterances.MIXED_SET_AC_22,
        "Verified SET; code-switch register resolves to ROMAN_UR (§29.1)"),
    DemoScenarioSpec(5, "Relative/contextual command", "set the temperature to 22 → make it 24",
        "Two verified turns in one session; the follow-up lands at 24.0"),
    DemoScenarioSpec(6, "Capability/property query", DemoUtterances.EN_READ_HVAC_STATE,
        "GET read branch: no command minted, observed value reported (read family)"),
    DemoScenarioSpec(7, "Unsupported feature", DemoUtterances.EN_UNSUPPORTED_LIGHTS,
        "Refused before L5; unsupported family; vehicle untouched"),
    DemoScenarioSpec(8, "Permission denial", DemoUtterances.EN_SET_VOLUME_50,
        "DENY (PERMISSION_ERROR); no command minted; PERMISSION_DENIAL audited"),
    DemoScenarioSpec(9, "Verification failure", "set the temperature to 24 (vehicle misapplies)",
        "ExecutedUnverified / MISMATCH; NO success claim possible"),
    DemoScenarioSpec(10, "TTS interruption", "voice: set the temperature to 22 → yes",
        "Spoken SET asks first, stating the value (ADR-112); \"yes\" over the question barges in (USER_INTERRUPT → TTS_CANCELLED) and executes a VERIFIED SET (ADR-026 delegation)"),
    DemoScenarioSpec(11, "Ambiguous request", DemoUtterances.EN_AMBIGUOUS_COMFORT,
        "NEEDS_CLARIFICATION loops back; clarification family; never reaches L5"),
    DemoScenarioSpec(12, "Multi-turn interaction", "EN → ROMAN_UR → MIXED in one session",
        "Three verified turns; register-adaptive replies in session order"),
    DemoScenarioSpec(13, "RAG knowledge query", DemoUtterances.EN_KNOWLEDGE_TIRE_PRESSURE,
        "Multi-source graph SUCCESS with knowledge evidence (retrieved, not invented)"),
    DemoScenarioSpec(14, "Preference query", DemoUtterances.EN_PREFERENCE_TEMPERATURE,
        "Multi-source graph SUCCESS with preference context (explicit store entry)"),
    DemoScenarioSpec(15, "Offline operation", "set the temperature to 22 (no network)",
        "Full verified chain with zero network dependency (structural)"),
    DemoScenarioSpec(16, "LangGraph multi-source context flow", DemoUtterances.EN_KNOWLEDGE_TEMP_DRIVING,
        "MIXED route: vehicle context + knowledge evidence in one SUCCESS run"),
)