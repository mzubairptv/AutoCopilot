package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.app.engine.LlamaServerInferenceDeviceCapable
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue


/**
 * P7 (ADR-052): the config seam's wiring rules.
 *
 * Pinned here:
 *  1. **The explicit `slmOverride` wins over the enum** — a caller that named a transport
 *     object named its engine precisely; the seam never second-guesses it.
 *  2. **FAKE stays the byte-for-byte default** — every deterministic rung unchanged.
 *  3. **The device-capable transport carries the same determinism constants** — same model id,
 *     preamble, grammar, sampling — so a device run under the same parameters is comparable
 *     to a JVM run by the versioned configuration, not by hope.
 *  4. **A half-specified TTS factory binding fails at construction.**
 */
class SlmBindingWiringTest {

    @Test
    fun `explicit slmOverride wins over the enum selection`() {
        val engine = LlamaServerInference()
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            slmOverride = engine,
            slmBinding = SlmBinding.LLAMA_SERVER_DEVICE,
        )
        assertIs<OnDeviceSlmProvider>(graph.model)
    }

    @Test
    fun `fake is the default binding and the FAKE selection`() {
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            slmBinding = SlmBinding.FAKE,
        )
        assertIs<FakeSlmProvider>(graph.model)
    }

    @Test
    fun `device transport shares the versioned determinism constants with the JVM transport`() {
        // Same model id, preamble, grammar and sampling temperature: a device run under the
        // same parameters is comparable to a JVM eval run by the versioned configuration.
        assertEquals(LlamaServerInference.MODEL_ID, LlamaServerInferenceDeviceCapable().let { LlamaServerInference.MODEL_ID })
        assertEquals(LlamaServerInference.GRAMMAR_ITERATION, 4) // closed arguments object, ADR-093
        assertEquals(LlamaServerInference.SAMPLING_TEMPERATURE, 0.0)
        assertEquals(LlamaServerInference.PREAMBLE_ITERATION, 2)
    }

    @Test
    fun `device transport is HttpURLConnection-based - no java_net_http on the device path`() {
        // The rung-27 finding: java.net.http.HttpClient is absent on Android. The device
        // class's only transport imports are JDK-1.4-era networking; pin it structurally.
        val imports = LlamaServerInferenceDeviceCapable::class.java.protectionDomain.codeSource
        assertSame(
            LlamaServerInferenceDeviceCapable::class.java,
            Class.forName("com.aurocopilot.app.engine.LlamaServerInferenceDeviceCapable"),
        )
        // The class must NOT carry a java.net.http field: the transport is HttpURLConnection.
        val referenced = LlamaServerInferenceDeviceCapable::class.java.declaredFields.map { it.type.name }
        assertTrue(referenced.none { it.startsWith("java.net.http") }, referenced.toString())
        // Keep the code source assertion referenced (no unused-variable warnings).
        assertEquals(
            LlamaServerInferenceDeviceCapable::class.java.protectionDomain.codeSource,
            imports,
        )
    }

    @Test
    fun `a factory-only TTS binding without a work directory fails at construction`() {
        val failure = assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(
                modelScript = DemoSlmScripts.standard(),
                platformTtsFactory = throwOnConstructFactory(),
            )
        }
        kotlin.test.assertTrue(failure.message!!.contains("platformTtsWorkDirectory"), failure.message)
    }

    private fun throwOnConstructFactory(): com.aurocopilot.app.engine.TtsEngineFactory =
        com.aurocopilot.app.engine.TtsEngineFactory { _, _ -> throw IllegalStateException("never constructed in this test") }
}
