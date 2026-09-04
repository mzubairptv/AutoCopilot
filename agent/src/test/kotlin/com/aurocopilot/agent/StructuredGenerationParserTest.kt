package com.aurocopilot.agent

import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.SlmOutputDecoder
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Structured generation tests (roadmap §22): SLM text -> validated Intent/ToolCall via
 * the existing Sprint 2 validators, with malformed output failing closed (IntentState
 * INVALID / REJECTED per the ADR-018 D6 graph) — never repaired-by-guessing. Register
 * balance is first-class: EN, Roman-Urdu, and code-switched fixtures throughout
 * (Phase 0 Refinement §11: track each register separately).
 */
class StructuredGenerationParserTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun parser(): StructuredGenerationParser = StructuredGenerationParser(
        toolRegistry = ToolRegistry(),
        idGenerator = { ids.next() },
        clock = { clock.tick() },
    )

    @Test
    fun `EN happy path - validated intent and bound tool call`() {
        val pack = packFor(ids, "set the temperature to 22")
        val raw = FakeSlmProvider.defaultScript().getValue("set the temperature to 22")

        val result = parser().parseAndValidate(raw, pack)

        val accepted = assertIs<IntentValidationResult.Accepted>(result)
        assertEquals(IntentState.VALID, accepted.intent.state)
        assertEquals("set_hvac_temperature", accepted.toolCall.toolName)
        assertEquals(Value.NumberValue(22.0), accepted.toolCall.boundArguments.getValue("temperature"))
        assertEquals(pack.turnId, accepted.intent.turnId)
        assertEquals("set the temperature to 22", accepted.intent.rawUtterance)
        assertEquals(Language.EN, accepted.intent.language)
    }

    @Test
    fun `Roman-Urdu utterance decodes to the same intent space with ROMAN_UR language`() {
        val pack = packFor(ids, "temperature 22 pe set kar do")
        val raw = FakeSlmProvider.defaultScript().getValue("temperature 22 pe set kar do")

        val result = parser().parseAndValidate(raw, pack)

        val accepted = assertIs<IntentValidationResult.Accepted>(result)
        assertEquals("set_hvac_temperature", accepted.toolCall.toolName)
        assertEquals(Language.ROMAN_UR, accepted.intent.language)
        assertEquals("temperature 22 pe set kar do", accepted.intent.rawUtterance)
    }

    @Test
    fun `code-switched utterance (Phase 0 §12 canonical example) stays MIXED`() {
        val pack = packFor(ids, "AC 22 pe kar do")
        val raw = FakeSlmProvider.defaultScript().getValue("AC 22 pe kar do")

        val result = parser().parseAndValidate(raw, pack)

        val accepted = assertIs<IntentValidationResult.Accepted>(result)
        assertEquals(Language.MIXED, accepted.intent.language)
        assertEquals("set_hvac_temperature", accepted.toolCall.toolName)
    }

    @Test
    fun `malformed model output fails closed - REJECTED, no repair, AI_ERROR reason preserved`() {
        val pack = packFor(ids, "set the temperature to 22")

        val result = parser().parseAndValidate(FakeSlmProvider.MALFORMED_OUTPUT, pack)

        val rejected = assertIs<IntentValidationResult.Rejected>(result)
        assertEquals(IntentState.REJECTED, rejected.intent.state)
        assertNull(rejected.intent.requestedTool)
        assertEquals(SlmOutputDecoder.UNPARSED_SENTINEL, rejected.intent.intent)
        assertEquals("set the temperature to 22", rejected.intent.rawUtterance)
        assertTrue("malformed" in rejected.internalDetail)
    }

    @Test
    fun `missing required confidence fails closed - REJECTED`() {
        val pack = packFor(ids, "set the temperature to 22")
        val raw = """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","language":"EN","arguments":{"temperature":22.0}}"""

        val rejected = assertIs<IntentValidationResult.Rejected>(parser().parseAndValidate(raw, pack))
        assertEquals(IntentState.REJECTED, rejected.intent.state)
    }

    @Test
    fun `unknown language value is rejected - closed enum, never coerced (spec §0)`() {
        val pack = packFor(ids, "set the temperature to 22")
        val raw = """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","confidence":0.9,"language":"FRANCAIS","arguments":{}}"""

        val rejected = assertIs<IntentValidationResult.Rejected>(parser().parseAndValidate(raw, pack))
        assertEquals(IntentState.REJECTED, rejected.intent.state)
        assertTrue("malformed" in rejected.internalDetail)
    }

    @Test
    fun `out-of-range confidence fails closed - no clamping`() {
        val pack = packFor(ids, "set the temperature to 22")
        val raw = """{"intent":"set_hvac_temperature","confidence":1.4,"language":"EN","arguments":{}}"""

        val rejected = assertIs<IntentValidationResult.Rejected>(parser().parseAndValidate(raw, pack))
        assertEquals(IntentState.REJECTED, rejected.intent.state)
    }

    @Test
    fun `tool outside the frozen catalog - REJECTED by the validator (spec §1)`() {
        val pack = packFor(ids, "start the washing machine")

        val result = parser().parseAndValidate(FakeSlmProvider.UNKNOWN_TOOL_OUTPUT, pack)

        val rejected = assertIs<IntentValidationResult.Rejected>(result)
        assertEquals(IntentState.REJECTED, rejected.intent.state)
    }

    @Test
    fun `out-of-range argument - INVALID by the L5 schema gate (Part 8)`() {
        val pack = packFor(ids, "set the temperature to 99")

        val result = parser().parseAndValidate(FakeSlmProvider.OUT_OF_RANGE_OUTPUT, pack)

        val rejected = assertIs<IntentValidationResult.Rejected>(result)
        assertEquals(IntentState.INVALID, rejected.intent.state)
        assertTrue("above the schema maximum" in rejected.internalDetail)
    }

    @Test
    fun `non-scalar argument value fails closed - INVALID, never coerced`() {
        val pack = packFor(ids, "set the temperature")
        val raw = """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","confidence":0.9,"language":"EN","arguments":{"temperature":[22,24]}}"""

        val rejected = assertIs<IntentValidationResult.Rejected>(parser().parseAndValidate(raw, pack))
        assertEquals(IntentState.REJECTED, rejected.intent.state)
        assertTrue("scalar" in rejected.internalDetail)
    }

    @Test
    fun `read-only query with no arguments validates`() {
        val pack = packFor(ids, "what is the hvac state")
        val raw = FakeSlmProvider.defaultScript().getValue("what is the hvac state")

        val result = parser().parseAndValidate(raw, pack)

        val accepted = assertIs<IntentValidationResult.Accepted>(result)
        assertEquals("get_hvac_state", accepted.toolCall.toolName)
        assertTrue(accepted.toolCall.boundArguments.isEmpty())
        assertNotNull(accepted.toolCall.toolCallId)
    }

    @Test
    fun `decoder refuses packs with no conversation context - no fabricated utterance attribution`() {
        val decoder = SlmOutputDecoder(idGenerator = { ids.next() }, clock = { clock.tick() })
        val packNoUtterance = packFor(ids, "x").copy(conversationContext = null)
        val raw = FakeSlmProvider.defaultScript().getValue("set the temperature to 22")

        val thrown = kotlin.test.assertFailsWith<com.aurocopilot.agent.slm.SlmProviderException> {
            decoder.decode(raw, packNoUtterance)
        }
        assertTrue("cannot be attributed" in thrown.error.internalDetail)
    }
}
