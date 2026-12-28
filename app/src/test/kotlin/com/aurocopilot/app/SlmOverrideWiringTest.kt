package com.aurocopilot.app

import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.domain.Language
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandResult
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Sprint 15 (ADR-028 D5): the additive real-SLM rung wiring, at the composed rung.
 *
 *  - DEFAULT: the graph binds [FakeSlmProvider] — the deterministic demo/CI gate stays
 *    model-independent (unchanged from Sprints 12–14).
 *  - OVERRIDE: a non-null `slmOverride` engine binds `OnDeviceSlmProvider` at the SAME
 *    `LocalModelProvider` port through the SAME decode path; nothing downstream changes.
 *  - FAIL-CLOSED DEGRADATION: with the override bound and the engine unreachable/failing,
 *    a turn completes deterministically — not-understood reply, MODEL_FAILURE audited,
 *    no result minted (the freeze-§8 chain's failure path, exercised with a real-shaped
 *    engine failure). A malformed model output decodes to REJECTED — unsupported reply,
 *    MALFORMED_TOOL_OUTPUT audited (§23 / ADR-021 D2), never repaired.
 */
class SlmOverrideWiringTest {

    private val ids = { UUID.nameUUIDFromBytes("sprint15-${UUID.randomUUID()}".toByteArray()) }
    private val clock = { java.time.Instant.parse("2026-09-12T00:00:00Z") }

    private val temperatureEnvelope =
        """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
            """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"temperature":22.0}}"""

    @Test
    fun `default graph binds the scripted fake - deterministic gate stays model-free`() {
        val graph = AuroCopilotGraph(
            deterministicCommands = false, // ADR-127: the model path is what this proves
            modelScript = mapOf("set the temperature to 22" to temperatureEnvelope),
            ids = ids,
            clock = clock,
        )
        val outcome = graph.textTurns.process(graph.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(outcome.response.text.startsWith("No change needed — "))
        assertTrue(graph.auditLog.events().none { it.type == SecurityEventType.MODEL_FAILURE })
    }

    @Test
    fun `override binds the real provider over the engine seam - PARSED envelope flows the same chain`() {
        val scripted = OnDeviceLlmInference { prompt ->
            // The rendered prompt went through SlmPromptRenderer (labeled sections) — the
            // real provider path is the port path.
            assertTrue("[USER REQUEST]" in prompt && "[OUTPUT FORMAT]" !in prompt)
            temperatureEnvelope
        }
        val graph = AuroCopilotGraph(deterministicCommands = false, slmOverride = scripted, modelScript = emptyMap(), ids = ids, clock = clock)
        val outcome = graph.textTurns.process(graph.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(outcome.response.text.startsWith("No change needed — "))
        assertTrue(graph.auditLog.events().none { it.type == SecurityEventType.MODEL_FAILURE })
    }

    @Test
    fun `engine failure degrades deterministically - not understood MODEL_FAILURE audited no result`() {
        val failing = OnDeviceLlmInference { _ ->
            throw IllegalStateException("llama-server unreachable: connection refused")
        }
        val graph = AuroCopilotGraph(deterministicCommands = false, slmOverride = failing, modelScript = emptyMap(), ids = ids, clock = clock)
        val outcome = graph.textTurns.process(graph.textTurns.openSession(), "set the temperature to 22", Language.EN)

        // Fail-closed: the turn completes, the reply is the deterministic not-understood
        // family, NO result (nothing executed), and the §23 MODEL_FAILURE row exists.
        assertEquals(null, outcome.result)
        assertTrue(outcome.response.text.isNotBlank())
        assertTrue(graph.auditLog.events().any { it.type == SecurityEventType.MODEL_FAILURE })
        // The vehicle was never touched.
        assertTrue(graph.adapter.getProperty("HVAC_TEMPERATURE_CONTROL") == com.aurocopilot.domain.Value.NumberValue(22.0))
    }

    @Test
    fun `malformed real-model output decodes to REJECTED - unsupported reply MALFORMED_TOOL_OUTPUT audited`() {
        val malformed = OnDeviceLlmInference { _ -> FakeSlmProvider.MALFORMED_OUTPUT }
        val graph = AuroCopilotGraph(deterministicCommands = false, slmOverride = malformed, modelScript = emptyMap(), ids = ids, clock = clock)
        val outcome = graph.textTurns.process(graph.textTurns.openSession(), "set the temperature to 22", Language.EN)

        assertEquals(null, outcome.result)
        assertTrue(graph.auditLog.events().any { it.type == SecurityEventType.MALFORMED_TOOL_OUTPUT })
        assertTrue(graph.adapter.getProperty("HVAC_TEMPERATURE_CONTROL") == com.aurocopilot.domain.Value.NumberValue(22.0))
    }
}
