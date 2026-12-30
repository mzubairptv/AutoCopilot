package com.aurocopilot.agent

import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.agent.slm.EnvelopeShape
import com.aurocopilot.agent.slm.SlmOutputDecoder
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fail-closed contract tests for the SLM structured-output envelope (roadmap §22;
 * Part 26 "Agent Tests" rung — the SLM is a fixed-text fixture, everything here is
 * deterministic). Each malformed-envelope variant below must terminate in REJECTED /
 * INVALID through the real decode path — never a repaired or guessed ToolCall — and the
 * closed enums the envelope carries (Language, AmbiguityState, ResponseMode, spec §11/§1)
 * must REJECT unknown values, never coerce (spec §0).
 *
 * Envelope tolerance note (pinned here as the documented behavior): unknown TOP-LEVEL
 * keys are tolerated as model verbosity (see SlmOutputDecoder's Envelope) — tolerance of
 * an unknown KEY is not coercion of a known enum VALUE, and the decoded proposal still
 * passes through the L5 IntentValidator gate, so no unknown field can smuggle a ToolCall
 * through. If a stricter envelope is wanted, that is a contract decision, not a test change.
 */
class SlmOutputDecoderContractTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun parser(): StructuredGenerationParser = StructuredGenerationParser(
        toolRegistry = ToolRegistry(),
        idGenerator = { ids.next() },
        clock = { clock.tick() },
    )

    private fun decoder(): SlmOutputDecoder =
        SlmOutputDecoder(idGenerator = { ids.next() }, clock = { clock.tick() })

    private fun assertRejected(raw: String, utterance: String = "set the temperature to 22") {
        val pack = packFor(ids, utterance)
        val rejected = assertIs<IntentValidationResult.Rejected>(parser().parseAndValidate(raw, pack))
        assertEquals(IntentState.REJECTED, rejected.intent.state)
        assertNull(rejected.intent.requestedTool, "a rejected decode must never carry a tool")
    }

    // ---- non-JSON and structurally-wrong envelopes ----

    @Test
    fun `plain-text output is not JSON - REJECTED, never guessed`() {
        assertRejected("make it warmer please")
    }

    @Test
    fun `empty output - REJECTED`() {
        assertRejected("")
    }

    @Test
    fun `JSON array at top level is not an envelope - REJECTED`() {
        assertRejected("""[{"intent":"set_hvac_temperature"}]""")
    }

    @Test
    fun `JSON string at top level is not an envelope - REJECTED`() {
        assertRejected(""""set_hvac_temperature"""")
    }

    // ---- closed enums on the envelope (spec §0 reject-never-coerce) ----

    @Test
    fun `unknown ambiguityState value is REJECTED - closed enum, never coerced to RESOLVED`() {
        assertRejected(
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"confidence":0.9,"language":"EN","ambiguityState":"SORT_OF_SURE","arguments":{}}""",
        )
    }

    @Test
    fun `unknown responseMode value is REJECTED - closed enum, never coerced to CONFIRM_RESULT`() {
        assertRejected(
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"confidence":0.9,"language":"EN","responseMode":"WING_IT","arguments":{}}""",
        )
    }

    @Test
    fun `null language is REJECTED - language is required, not defaulted`() {
        assertRejected(
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"confidence":0.9,"language":null,"arguments":{}}""",
        )
    }

    @Test
    fun `negative confidence is REJECTED - no clamping into range`() {
        assertRejected(
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"confidence":-0.1,"language":"EN","arguments":{}}""",
        )
    }

    /**
     * Observed kotlinx.serialization behavior, pinned: a QUOTED number ("0.9") is coerced
     * into a Double by the JSON layer before the decoder's range check runs. This is
     * scalar-value leniency on a NON-enum field (spec §0's reject-never-coerce rule binds
     * closed enums, not scalars), and the value is still range-checked — pinned below.
     * FLAGGED in the Sprint 4 test report: if quoted-number tolerance is unwanted, that is
     * a production decoder decision (e.g. pre-validating JsonPrimitive content), not a
     * test-only fix.
     */
    @Test
    fun `string-typed confidence is coerced by the JSON layer but the range gate still applies`() {
        val pack = packFor(ids, "set the temperature to 22")
        val inRange =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":"0.9","language":"EN","arguments":{"temperature":22.0}}"""
        val accepted = assertIs<IntentValidationResult.Accepted>(parser().parseAndValidate(inRange, pack))
        assertEquals(0.9f, accepted.intent.confidence)

        val outOfRange =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":"1.4","language":"EN","arguments":{"temperature":22.0}}"""
        assertRejected(outOfRange)
    }

    @Test
    fun `blank intent name is REJECTED - no empty tool proposals`() {
        assertRejected(
            """{"intent":"  ","requestedTool":"set_hvac_temperature",""" +
                """"confidence":0.9,"language":"EN","arguments":{}}""",
        )
    }

    // ---- tolerated unknown fields can never smuggle a ToolCall past L5 ----

    @Test
    fun `unknown top-level fields are tolerated as model verbosity but the L5 gate still applies`() {
        val pack = packFor(ids, "set the temperature to 22")
        val raw =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.97,"language":"EN",""" +
                """"arguments":{"temperature":22.0},"chain_of_thought":"let me think","model":"test"}"""

        val result = parser().parseAndValidate(raw, pack)

        // The unknown keys do not corrupt the proposal...
        val accepted = assertIs<IntentValidationResult.Accepted>(result)
        assertEquals("set_hvac_temperature", accepted.toolCall.toolName)
        // ...and the intent that reached L5 is the validator's VALID output, not a bypass.
        assertEquals(IntentState.VALID, accepted.intent.state)
    }

    @Test
    fun `a mistyped argument (string where number is required) is INVALID via the L5 schema gate - never coerced`() {
        val pack = packFor(ids, "set the temperature to warm")
        val raw =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.9,"language":"EN",""" +
                """"arguments":{"temperature":"warm"}}"""

        val rejected = assertIs<IntentValidationResult.Rejected>(parser().parseAndValidate(raw, pack))
        // The decoder legitimately produced a PARSED proposal (a StringValue IS a scalar);
        // the L5 validator is the gate that rejects the type mismatch — the no-bypass split.
        assertEquals(IntentState.INVALID, rejected.intent.state)
    }

    // ---- the decode output rides the pinned ADR-018 D6 graph, legally ----

    @Test
    fun `a PARSED decode sits at PARSED and can still be walked forward through legal edges only`() {
        val pack = packFor(ids, "set the temperature to 22")
        val raw =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.97,"language":"EN","arguments":{"temperature":22.0}}"""

        val decoded = decoder().decode(raw, pack)

        assertEquals(IntentState.PARSED, decoded.intent.state)
        assertNull(decoded.decodeFailureDetail)
        // Backward transition is illegal (ADR-018 D6: no backward transitions).
        assertFailsWith<IllegalStateException> { decoded.intent.transitionTo(IntentState.UNPARSED) }
    }

    @Test
    fun `a REJECTED decode is terminal - no outgoing transitions exist (ADR-018 D6)`() {
        val pack = packFor(ids, "set the temperature to 22")

        val decoded = decoder().decode("not json at all", pack)

        assertEquals(IntentState.REJECTED, decoded.intent.state)
        assertTrue(decoded.decodeFailureDetail != null)
        // REJECTED is terminal: UNPARSED -> PARSED -> REJECTED happened inside the decoder,
        // and no further transition is legal in either direction.
        assertFailsWith<IllegalStateException> { decoded.intent.transitionTo(IntentState.PARSED) }
        assertFailsWith<IllegalStateException> { decoded.intent.transitionTo(IntentState.VALID) }
        assertFailsWith<IllegalStateException> { decoded.intent.transitionTo(IntentState.UNPARSED) }
    }

    // ---- wire-shape discipline on the decoder's outputs ----

    @Test
    fun `decoded intents carry the pinned schemaVersion on both PARSED and REJECTED paths`() {
        val pack = packFor(ids, "set the temperature to 22")

        val parsed = decoder().decode(
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.97,"language":"EN","arguments":{"temperature":22.0}}""",
            pack,
        ).intent
        assertEquals(CURRENT_SCHEMA_VERSION, parsed.schemaVersion)

        val rejected = decoder().decode("garbage", pack).intent
        assertEquals(CURRENT_SCHEMA_VERSION, rejected.schemaVersion)
    }

    @Test
    fun `decoded language is the closed-enum value from model output, carried verbatim`() {
        val pack = packFor(ids, "AC 22 pe kar do")
        val raw =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.9,"language":"MIXED","arguments":{"temperature":22.0}}"""

        val decoded = decoder().decode(raw, pack)

        assertEquals(Language.MIXED, decoded.intent.language)
        assertEquals("AC 22 pe kar do", decoded.intent.rawUtterance)
    }

    // ---- ADR-164: the compact envelope of round 3 ----

    private fun compact(raw: String) =
        SlmOutputDecoder(idGenerator = { ids.next() }, clock = { clock.tick() }, shape = EnvelopeShape.COMPACT).decode(raw, packFor(ids, "set the fan to 3")).intent

    @Test
    fun `the compact envelope decodes to the intent the full one gives`() {
        val short = compact("""{"requestedTool":"set_fan_speed","arguments":{"speed":3},"ambiguityState":"RESOLVED","confidence":0.9,"language":"EN"}""")
        val long = decoder().decode(
            """{"intent":"set_fan_speed","requestedTool":"set_fan_speed","target":"","confidence":0.9,"language":"EN",""" +
                """"ambiguityState":"RESOLVED","responseMode":"CONFIRM_RESULT","arguments":{"speed":3}}""",
            packFor(ids, "set the fan to 3"),
        ).intent
        assertEquals(long.copy(intentId = short.intentId, turnId = short.turnId, userRequestId = short.userRequestId, timestamp = short.timestamp), short)
    }

    @Test
    fun `a compact refusal keeps asking and declining apart`() {
        val ask = compact("""{"requestedTool":null,"arguments":{},"ambiguityState":"NEEDS_CLARIFICATION","confidence":0.9,"language":"EN"}""")
        assertEquals(listOf("ambiguous_request", ResponseMode.ASK_CLARIFICATION, null), listOf(ask.intent, ask.responseMode, ask.requestedTool))
        val no = compact("""{"requestedTool":null,"arguments":{},"ambiguityState":"UNRESOLVED","confidence":0.9,"language":"EN"}""")
        assertEquals(listOf("unsupported_request", ResponseMode.SILENT, null), listOf(no.intent, no.responseMode, no.requestedTool))
    }

    @Test
    fun `a compact answer without its state or its confidence is REJECTED, and the full shape still needs its intent`() {
        val noState = """{"requestedTool":"set_fan_speed","arguments":{"speed":3},"confidence":0.9,"language":"EN"}"""
        assertEquals(IntentState.REJECTED, compact(noState).state)
        assertEquals(IntentState.REJECTED, compact("""{"requestedTool":"set_fan_speed","arguments":{"speed":3},"ambiguityState":"RESOLVED","language":"EN"}""").state)
        assertRejected(noState)
    }

    @Test
    fun `the shape follows the model's name, and only rounds 3 and 4 are compact`() {
        for (name in listOf("granite-4.0-h-1b-vhal-round3-Q4_K_M.gguf", "granite-4.0-h-1b-vhal-r3", "granite-4.0-h-1b-vhal-round4-Q4_K_M.gguf", "granite-4.0-h-1b-vhal-r4")) assertEquals(EnvelopeShape.COMPACT, EnvelopeShape.forModel(name), name)
        for (name in listOf(null, "gemma-2-2b-it", "granite-4.0-h-1b-Q4_K_M.gguf", "granite-4.0-h-1b-vhal-round2-Q4_K_M.gguf", "granite-4.0-h-1b-vhal-r2", "x-r30", "x-r40")) {
            assertEquals(EnvelopeShape.FULL, EnvelopeShape.forModel(name), name)
        }
    }
}
