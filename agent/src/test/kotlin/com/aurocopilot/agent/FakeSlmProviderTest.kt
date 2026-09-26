package com.aurocopilot.agent

import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.SlmOutputDecoder
import com.aurocopilot.agent.slm.SlmProviderException
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.ToolRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * FakeSlmProvider tests (roadmap §22 "local SLM provider" — the deterministic fixture
 * rung, Part 26 "Agent Tests"): the port contract itself (generate / generateStructured /
 * streamGenerate) against a scripted, fixture-backed provider.
 */
class FakeSlmProviderTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun provider(script: Map<String, String> = FakeSlmProvider.defaultScript()): FakeSlmProvider =
        FakeSlmProvider(script = script, idGenerator = { ids.next() }, clock = { clock.tick() })

    @Test
    fun `streamGenerate final token carries the decoded envelope`() = runBlocking {
        // P4 (ADR-051): the provider contract runTurn's streamed leg depends on — a final
        // token with `decoded == null` is a provider defect (ADR-042 D3), and the fake
        // honours the same contract the production twin does. Breaking this half (emitting
        // a final token without the envelope) makes exactly this test fail.
        val pack = packFor(ids, "set the temperature to 22")

        val partials = provider().streamGenerate(pack).toList()

        assertTrue(partials.isNotEmpty(), "the stream must terminate with at least the final token")
        val final = partials.last()
        assertTrue(final.isFinal)
        val decoded = final.decoded
        assertEquals(IntentState.PARSED, decoded?.state, "the final token must carry the decoded envelope")
        assertEquals("set_hvac_temperature", decoded?.intent)
        // Intermediate tokens stay envelope-free: partial text can never masquerade as a decision.
        assertTrue(partials.dropLast(1).all { it.decoded == null })
    }

    @Test
    fun `generate returns the decoded PARSED intent for a scripted utterance`() {
        val provider = provider()
        val pack = packFor(ids, "temperature 22 pe set kar do")

        val intent = provider.generate(pack)

        assertEquals(IntentState.PARSED, intent.state)
        assertEquals("set_hvac_temperature", intent.intent)
        assertEquals("set_hvac_temperature", intent.requestedTool)
        assertEquals("temperature 22 pe set kar do", intent.rawUtterance)
        // Still untrusted — validation is the L5 gate, not the provider (spec §1).
        assertEquals(22.0, (intent.arguments.getValue("temperature") as Value.NumberValue).v)
    }

    @Test
    fun `generateStructured keeps the same output contract as generate`() {
        val provider = provider()
        val pack = packFor(ids, "set the temperature to 22")
        val schema = ToolRegistry().lookup("set_hvac_temperature")!!.schema

        val intent = provider.generateStructured(pack, schema)

        assertEquals(IntentState.PARSED, intent.state)
        assertEquals("set_hvac_temperature", intent.requestedTool)
    }

    @Test
    fun `scripted malformed output decodes to REJECTED - the fake exercises the fail-closed path`() {
        val provider = provider(
            script = mapOf("garbage in" to FakeSlmProvider.MALFORMED_OUTPUT),
        )
        val pack = packFor(ids, "garbage in")

        val intent = provider.generate(pack)

        assertEquals(IntentState.REJECTED, intent.state)
        assertNull(intent.requestedTool)
    }

    @Test
    fun `no script for the utterance fails closed with a structured AI_ERROR - the fake never guesses`() {
        val provider = provider(script = emptyMap())
        val pack = packFor(ids, "unscripted utterance")

        val thrown = assertFailsWith<SlmProviderException> { provider.generate(pack) }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
        assertTrue("never guesses" in thrown.error.internalDetail)
    }

    @Test
    fun `streamGenerate emits the scripted text as ordered tokens ending with a final token`() = runBlocking {
        val provider = provider()
        val pack = packFor(ids, "set the temperature to 22")

        val tokens = provider.streamGenerate(pack).toList()

        assertTrue(tokens.isNotEmpty())
        assertTrue(tokens.last().isFinal)
        assertEquals(tokens.size - 1, tokens.last().index)
        assertEquals(
            FakeSlmProvider.defaultScript().getValue("set the temperature to 22"),
            tokens.joinToString(" ") { it.token },
        )
    }
}
