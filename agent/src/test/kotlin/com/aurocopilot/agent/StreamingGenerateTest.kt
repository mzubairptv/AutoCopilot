package com.aurocopilot.agent

import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceStreamingInference
import com.aurocopilot.agent.slm.PartialToken
import com.aurocopilot.agent.slm.SlmProviderException
import com.aurocopilot.domain.ErrorType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/**
 * Rung 26 (ADR-042): the streaming half of the SLM provider. What is pinned here:
 *
 *  - the final token carries the decoded envelope and nothing before it does (D3: the
 *    stream is a transport, never a decision mechanism — a partial cannot masquerade as
 *    a reply);
 *  - an unbound streaming seam still fails closed with the structured provider error
 *    (the rung's predecessor posture, kept for the no-streaming-engine construction);
 *  - a mid-stream engine failure maps to §23 MODEL_FAILURE (AI_ERROR), never partial
 *    output with success wording;
 *  - cancellation abandons the stream (barge-in's mechanism) — no final token is emitted
 *    after the collector is cancelled.
 */
class StreamingGenerateTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()
    private fun pack(text: String) = packFor(ids, text)

    /** A streaming engine that yields the given deltas in order. */
    private class ScriptedStreamingEngine(
        private val deltas: List<String>,
        private val failAfter: Int? = null,
    ) : OnDeviceStreamingInference {
        var collected = 0
            private set

        override fun stream(prompt: String): Flow<String> = flow {
            deltas.forEachIndexed { index, delta ->
                collected += 1
                if (failAfter != null && index >= failAfter) {
                    throw IllegalStateException("engine exploded mid-stream (scripted)")
                }
                emit(delta)
            }
        }
    }

    @Test
    fun `streamGenerate emits deltas then a final token carrying the decoded envelope`() = runBlocking {
        val rawEnvelope =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.97,"language":"EN",""" +
                """"arguments":{"temperature":22.0}}"""
        val engine = ScriptedStreamingEngine(deltas = rawEnvelope.chunked(7))
        val provider = OnDeviceSlmProvider(
            modelHandle = OnDeviceLlmInference { rawEnvelope },
            streamingHandle = engine,
        )
        val pack = pack("set the temperature to 22")

        val tokens = provider.streamGenerate(pack).toList()

        assertTrue(tokens.size >= 2, "at least one delta plus the final token: ${tokens.size}")
        assertTrue(tokens.dropLast(1).all { !it.isFinal }, "no intermediate token claims to be final")
        val final = tokens.last()
        assertTrue(final.isFinal, "the last token is final")
        assertEquals("", final.token, "the final token carries no new text — only the decision")
        assertNotNull(final.decoded, "the final token carries the decoded envelope")
        assertEquals("set_hvac_temperature", final.decoded!!.requestedTool)
    }

    @Test
    fun `a stream that never terminates never yields a decoded envelope`() = runBlocking {
        val rawEnvelope =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.97,"language":"EN",""" +
                """"arguments":{"temperature":22.0}}"""
        val engine = ScriptedStreamingEngine(deltas = rawEnvelope.chunked(7))
        val provider = OnDeviceSlmProvider(
            modelHandle = OnDeviceLlmInference { "unused" },
            streamingHandle = engine,
        )
        val pack = pack("set the temperature to 22")

        // Take only the partials: the collector abandoning the stream is barge-in's exact
        // mechanic, and the assertion is that abandoning costs nothing observable.
        val partials = provider.streamGenerate(pack).take(2).toList()

        assertTrue(partials.all { it.decoded == null }, "no partial carries a decision")
        assertTrue(partials.all { !it.isFinal }, "no partial claims finality")
    }

    @Test
    fun `a mid-stream engine failure surfaces as MODEL_FAILURE not partial success`() = runBlocking {
        val rawEnvelope =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.97,"language":"EN",""" +
                """"arguments":{"temperature":22.0}}"""
        val engine = ScriptedStreamingEngine(deltas = rawEnvelope.chunked(7), failAfter = 2)
        val provider = OnDeviceSlmProvider(
            modelHandle = OnDeviceLlmInference { "unused" },
            streamingHandle = engine,
        )
        val pack = pack("set the temperature to 22")

        val thrown = assertFailsWith<SlmProviderException> {
            provider.streamGenerate(pack).toList()
        }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
    }

    @Test
    fun `no streaming engine bound still fails closed`() = runBlocking {
        val provider = OnDeviceSlmProvider(
            modelHandle = OnDeviceLlmInference { "unused" },
            streamingHandle = null,
        )
        val pack = pack("set the temperature to 22")

        val thrown = assertFailsWith<SlmProviderException> {
            provider.streamGenerate(pack).toList()
        }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
        assertTrue("no streaming engine" in thrown.error.internalDetail)
    }
}
