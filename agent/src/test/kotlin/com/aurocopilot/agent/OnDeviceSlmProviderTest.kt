package com.aurocopilot.agent

import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.SlmProviderException
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.IntentState
import com.aurocopilot.tooling.ToolRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * On-device provider shell tests (roadmap §22; ADR-005): the real provider code path
 * compiles and runs WITHOUT any native runtime — the engine seam is a scripted double —
 * and every "model not present / engine failed" condition fails CLOSED with a structured
 * AI_ERROR. There is no remote fallback anywhere (freeze principle 9).
 */
class OnDeviceSlmProviderTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun provider(handle: OnDeviceLlmInference?): OnDeviceSlmProvider =
        OnDeviceSlmProvider(
            modelHandle = handle,
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )

    @Test
    fun `model not present fails closed with a structured AI_ERROR`() {
        val provider = provider(handle = null)
        val pack = packFor(ids, "set the temperature to 22")

        val thrown = assertFailsWith<SlmProviderException> { provider.generate(pack) }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
        assertEquals("L3", thrown.error.layer)
        assertTrue("no on-device model is present" in thrown.error.internalDetail)
        assertTrue("no remote fallback" in thrown.error.internalDetail)
    }

    @Test
    fun `model not present fails closed on the structured variant too - no schema path bypasses the guard`() {
        val provider = provider(handle = null)
        val pack = packFor(ids, "set the temperature to 22")
        val schema = ToolRegistry().lookup("set_hvac_temperature")!!.schema

        val thrown = assertFailsWith<SlmProviderException> {
            provider.generateStructured(pack, schema)
        }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
        assertEquals("L3", thrown.error.layer)
        assertTrue("no on-device model is present" in thrown.error.internalDetail)
        // The structured error carries correlationId null by design (unsolicited provider
        // failure — spec §6 pins correlationId as UUID?); internalDetail is log-only.
        assertNull(thrown.error.correlationId)
    }

    @Test
    fun `bound engine - raw output flows through the same fail-closed decode path`() {
        val rawOutput = FakeSlmProvider.defaultScript().getValue("temperature 22 pe set kar do")
        val promptsSeen = mutableListOf<String>()
        val provider = provider(handle = OnDeviceLlmInference { prompt ->
            promptsSeen += prompt
            rawOutput
        })
        val pack = packFor(ids, "temperature 22 pe set kar do")

        val intent = provider.generate(pack)

        assertEquals(IntentState.PARSED, intent.state)
        assertEquals("set_hvac_temperature", intent.requestedTool)
        assertEquals(1, promptsSeen.size)
        // The labeled sections of Phase 0.4 §16 are present in the rendered prompt.
        assertTrue("[USER REQUEST]" in promptsSeen.single())
        // ADR-159: the format is stated once, in the system preamble, never again after the driver's words.
        assertTrue("[OUTPUT FORMAT]" !in promptsSeen.single())
        assertTrue("temperature 22 pe set kar do" in promptsSeen.single())
    }

    @Test
    fun `malformed engine output decodes to REJECTED - never repaired`() {
        val provider = provider(handle = OnDeviceLlmInference { FakeSlmProvider.MALFORMED_OUTPUT })
        val pack = packFor(ids, "set the temperature to 22")

        val intent = provider.generate(pack)

        assertEquals(IntentState.REJECTED, intent.state)
    }

    @Test
    fun `engine failure maps onto a structured AI_ERROR - no bare exception leakage`() {
        val provider = provider(handle = OnDeviceLlmInference { _ ->
            throw IllegalStateException("native runtime crashed")
        })
        val pack = packFor(ids, "set the temperature to 22")

        val thrown = assertFailsWith<SlmProviderException> { provider.generate(pack) }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
        assertTrue("on-device inference failed" in thrown.error.internalDetail)
        // internalDetail carries the diagnosis for logs; the structured VehicleError shape
        // is preserved (Part 21: never a bare exception string across the boundary).
        assertTrue("native runtime crashed" in thrown.error.internalDetail)
    }

    @Test
    fun `generateStructured renders the schema hint into the prompt`() {
        val promptsSeen = mutableListOf<String>()
        val provider = provider(handle = OnDeviceLlmInference { prompt ->
            promptsSeen += prompt
            FakeSlmProvider.defaultScript().getValue("set the temperature to 22")
        })
        val pack = packFor(ids, "set the temperature to 22")
        val schema = ToolRegistry().lookup("set_hvac_temperature")!!.schema

        val intent = provider.generateStructured(pack, schema)

        assertEquals("set_hvac_temperature", intent.requestedTool)
        assertTrue("temperature(number, required)" in promptsSeen.single())
    }

    @Test
    fun `streamGenerate fails closed until the engine seam is verified on device`() = runBlocking {
        val provider = provider(handle = OnDeviceLlmInference { "would-be stream" })
        val pack = packFor(ids, "set the temperature to 22")

        val thrown = assertFailsWith<SlmProviderException> {
            provider.streamGenerate(pack).toList()
        }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
        assertTrue("failing closed" in thrown.error.internalDetail)
    }
}
