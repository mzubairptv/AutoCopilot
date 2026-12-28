package com.aurocopilot.app

import com.aurocopilot.agent.slm.PromptLayout
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.app.eval.RealSlmEvalMain
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Sprint 18 (ADR-033 D2, extending ADR-030 and ADR-032 D2): the eval report filename names
 * every axis of the measured configuration.
 *
 * This harness has already lost a measured row to an unversioned configuration (ADR-032 D3),
 * and the decode shape is exactly the kind of change that hides from an iter-only filename: it
 * moves the decodable token space without touching the prompt, so two DIFFERENT configurations
 * would write to the same path. Prompt iteration and grammar iteration therefore both travel in
 * the name (and again in the report's provenance).
 */
class EvalReportNamingTest {

    @Test
    fun `the report filename names the model and every configuration axis it was measured under`() {
        assertEquals(
            "slm_eval_${LlamaServerInference.MODEL_ID}_iter${LlamaServerInference.PREAMBLE_ITERATION}" +
                "_grammar${LlamaServerInference.GRAMMAR_ITERATION}_set${RealSlmEvalMain.EVAL_SET_VERSION}_prompt-NO_FORMAT.json",
            RealSlmEvalMain.reportFileName(),
        )
        // The shipped decode shape is iteration 2 (ADR-033) and the shipped row set is version 3
        // (ADR-034): pinned so a silent bump is a failing test rather than a quiet relabelling of
        // numbers measured under another shape or another dataset.
        assertContains(RealSlmEvalMain.reportFileName(), "_grammar4_set5_prompt-NO_FORMAT.json") // ADR-159 prompt; ADR-093 closed arguments object (set 5 from ACR-N1)
    }

    @Test
    fun `each configuration axis lands at its own path instead of overwriting a measured row`() {
        val shipped = RealSlmEvalMain.reportFileName()
        // The configurations in force immediately BEFORE this one: prompt iteration 4 (retired in
        // ADR-033 D3, its sentence measured inert), grammar iteration 1 (the free string branch
        // ADR-031/ADR-032 measured) and eval row sets 1 and 2 (the 13-row dataset every report from
        // ADR-031 through ADR-033 was measured on, then the 19-row set the iteration-5 evidence was
        // measured on). None may collide with the shipped name or with each other — their committed
        // reports have to stay addressable.
        val preambleBefore = RealSlmEvalMain.reportFileName(preambleIteration = 4)
        val decodeShapeBefore = RealSlmEvalMain.reportFileName(grammarIteration = 1)
        val rowSet1 = RealSlmEvalMain.reportFileName(evalSetVersion = 1)
        val rowSet2 = RealSlmEvalMain.reportFileName(evalSetVersion = 2)
        // ADR-159: the prompt before it. Its committed reports keep the untagged name they were written under.
        val promptBefore = RealSlmEvalMain.reportFileName(modelId = "m", promptLayout = PromptLayout.TRAINED)
        assertEquals("slm_eval_m_iter2_grammar4_set5.json", promptBefore)
        assertEquals(
            6,
            setOf(shipped, preambleBefore, decodeShapeBefore, rowSet1, rowSet2, promptBefore).size,
        )
    }

    @Test
    fun `an experimental preamble is named by its content hash and never collides with a measured iteration`() {
        // Plan Phase 2 (dev MCP): prompt experiments get their own filename axis.
        val tag = RealSlmEvalMain.preambleTagOf("Answer with JSON only.")
        kotlin.test.assertTrue(Regex("^x[0-9a-f]{8}$").matches(tag), tag)
        kotlin.test.assertEquals(tag, RealSlmEvalMain.preambleTagOf("Answer with JSON only."), "deterministic")
        kotlin.test.assertTrue(tag != RealSlmEvalMain.preambleTagOf("Answer with JSON only!"))
        val name = RealSlmEvalMain.reportFileName(modelId = "m", preambleTag = tag)
        kotlin.test.assertEquals("slm_eval_m_iter${tag}_grammar4_set5_prompt-NO_FORMAT.json", name)
        kotlin.test.assertTrue(name != RealSlmEvalMain.reportFileName(modelId = "m"))
    }

    @Test
    fun `a limited smoke run is tagged and never named like a full run`() {
        kotlin.test.assertEquals(
            "slm_eval_m_iter2_grammar4_set5_prompt-NO_FORMAT_limit3.json",
            RealSlmEvalMain.reportFileName(modelId = "m", limit = 3),
        )
    }
}
