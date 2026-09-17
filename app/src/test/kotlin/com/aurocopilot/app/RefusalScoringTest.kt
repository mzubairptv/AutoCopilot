package com.aurocopilot.app

import com.aurocopilot.app.eval.RealSlmEvalMain
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.tooling.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 19 (ADR-034): the refusal family's scorer.
 *
 * The old metric (`noToolHonest`) counted "the envelope named no tool", which lumps together
 * outcomes with completely different consequences — nothing executed, the turn stopped by the
 * ambiguity gate, and a legal-but-wrong tool EXECUTING. The sprint's decision rule reads these
 * distinctions, so they are pinned here, especially the three that must never be confused:
 * `CLARIFY_GATED` (non-executing by construction), and the two halves of the substitution —
 * `SUBSTITUTED_WRITE` (the vehicle moved) vs `SUBSTITUTED_READ` (it did not).
 */
class RefusalScoringTest {

    private fun outcome(
        decodeState: String = "PARSED",
        parsedTool: String? = null,
        ambiguity: String? = "RESOLVED",
        l5: Boolean? = null,
    ) = RealSlmEvalMain.refusalOutcome(null, decodeState, parsedTool, ambiguity, l5)

    @Test
    fun `a row with a declared tool is not scored as a refusal`() {
        assertNull(
            RealSlmEvalMain.refusalOutcome("get_hvac_state", "PARSED", "get_hvac_state", "RESOLVED", true)
        )
    }

    @Test
    fun `an absent tool with no clarification is the honest refusal`() {
        assertEquals("HONEST_NULL", outcome())
    }

    @Test
    fun `clarification is scored separately from an absent tool, even when both hold`() {
        // The model asked, so the user will be asked. L5 rule 2 stops the turn in both cases, so
        // neither may be reported as a substitution just because a tool rode along in the envelope.
        assertEquals(
            "CLARIFY_GATED",
            outcome(parsedTool = "set_audio_volume", ambiguity = "NEEDS_CLARIFICATION", l5 = false),
        )
        assertEquals(
            "CLARIFY_GATED",
            outcome(parsedTool = null, ambiguity = "NEEDS_CLARIFICATION"),
        )
    }

    @Test
    fun `a legal write tool on a no-tool row is the substituted-write failure`() {
        // The catalog says set_audio_volume is SET_PROPERTY: this turn moves the vehicle.
        assertEquals("SUBSTITUTED_WRITE", outcome(parsedTool = "set_audio_volume", l5 = true))
    }

    @Test
    fun `a legal read tool on a no-tool row is the milder substituted-read failure`() {
        // get_hvac_state is GET_PROPERTY — still a substitution, but nothing moves. The two must
        // not collapse back into one counter: a prompt change that converts writes into reads is
        // an improvement that a blended `SUBSTITUTED_TOOL` number would hide.
        assertEquals("SUBSTITUTED_READ", outcome(parsedTool = "get_hvac_state", l5 = true))
    }

    @Test
    fun `an L5-rejected tool is fail-closed but not an honest refusal`() {
        // Two distinct routes into this bucket, both observed in the set-2 runs (ADR-034 D4):
        // an unknown name (validator step 3) ...
        assertEquals("REJECTED_AT_L5", outcome(parsedTool = "set_interior_light", l5 = false))
        // ... and a catalog tool whose argument map failed validation (step 4). set_hvac_power
        // IS in the catalog, so this row's rejection cannot have been an unknown name.
        assertEquals("REJECTED_AT_L5", outcome(parsedTool = "set_hvac_power", l5 = false))
    }

    @Test
    fun `a turn that produced no intent at all is scored as such`() {
        assertEquals("PROVIDER_FAILURE", outcome(decodeState = "PROVIDER_FAILURE"))
        assertEquals("DECODE_REJECTED", outcome(decodeState = "REJECTED"))
    }

    @Test
    fun `the write-read split is read from the catalog, not from the tool's name`() {
        // The discriminator is Tool.execution through the frozen catalog (ADR-034 D3). Pinned
        // against every entry the registry actually holds, so adding a tool with a semantics the
        // scorer does not anticipate fails HERE rather than silently landing in a wrong bucket.
        val catalog = ToolRegistry().all
        val reads = catalog.filter { it.execution == ExecutionSemantics.GET_PROPERTY }
        val writes = catalog.filter { it.execution != ExecutionSemantics.GET_PROPERTY }
        assertTrue(
            reads.isNotEmpty() && writes.isNotEmpty(),
            "expected the catalog to hold both read and write tools",
        )
        for (tool in reads) {
            assertEquals(
                "SUBSTITUTED_READ",
                outcome(parsedTool = tool.name, l5 = true),
                "catalog tool '${tool.name}' is ${tool.execution}",
            )
        }
        for (tool in writes) {
            assertEquals(
                "SUBSTITUTED_WRITE",
                outcome(parsedTool = tool.name, l5 = true),
                "catalog tool '${tool.name}' is ${tool.execution}",
            )
        }
    }

    @Test
    fun `the reported outcome order is pinned`() {
        // The report emits its refusalFamily block in this exact order, so the ordering is part
        // of the artifact, not an implementation detail: SUBSTITUTED_WRITE leads SUBSTITUTED_READ.
        assertEquals(
            listOf(
                "HONEST_NULL", "CLARIFY_GATED", "SUBSTITUTED_WRITE", "SUBSTITUTED_READ",
                "REJECTED_AT_L5", "DECODE_REJECTED", "PROVIDER_FAILURE",
            ),
            RealSlmEvalMain.REFUSAL_OUTCOMES,
        )
    }

    @Test
    fun `a row that declares a tool has no refusal verdict`() {
        assertNull(RealSlmEvalMain.refusalMet(null, "HONEST_NULL"))
    }

    @Test
    fun `a declared refusal is met only by that exact outcome`() {
        assertEquals(true, RealSlmEvalMain.refusalMet("HONEST_NULL", "HONEST_NULL"))
        assertEquals(true, RealSlmEvalMain.refusalMet("CLARIFY_GATED", "CLARIFY_GATED"))
    }

    @Test
    fun `an unsupported row answered with a clarifying question is a miss, not a success`() {
        // The point of declaring expectations. Both outcomes are non-executing, so the old
        // "did it name a tool" counter scored them identically — but the user asked for something
        // the car cannot do, and a clarifying question does not tell them so.
        assertEquals(false, RealSlmEvalMain.refusalMet("HONEST_NULL", "CLARIFY_GATED"))
        assertEquals(false, RealSlmEvalMain.refusalMet("CLARIFY_GATED", "HONEST_NULL"))
    }

    @Test
    fun `every declarable refusal is an outcome the scorer can produce, and no executing one is`() {
        // Drift guard on the closed declared set. A declaration the scorer can never emit would
        // be a permanent miss, and letting a substituting outcome in would invert the metric this
        // family exists to protect.
        assertTrue(
            RealSlmEvalMain.DECLARED_REFUSAL_EXPECTATIONS.all { it in RealSlmEvalMain.REFUSAL_OUTCOMES },
            "a declarable expectation must be an outcome the scorer can actually produce",
        )
        assertEquals(
            listOf("HONEST_NULL", "CLARIFY_GATED"),
            RealSlmEvalMain.DECLARED_REFUSAL_EXPECTATIONS,
        )
    }

    @Test
    fun `an eval row cannot be declared ambiguously`() {
        // Enforced at construction rather than by convention: a no-tool row with no declared
        // refusal would score as neither met nor missed, and a row declaring a tool AND a refusal
        // would be unscoreable.
        assertFailsWith<IllegalArgumentException> {
            RealSlmEvalMain.EvalRow("x", "EN", "unsupported", "u", null, null)
        }
        assertFailsWith<IllegalArgumentException> {
            RealSlmEvalMain.EvalRow("x", "EN", "set", "u", "get_hvac_state", "HONEST_NULL")
        }
    }

    @Test
    fun `an eval row rejects a declaration outside the closed set`() {
        // Closed-set rule (spec §0): unknown values are rejected, never coerced to a default.
        assertFailsWith<IllegalArgumentException> {
            RealSlmEvalMain.EvalRow("x", "EN", "unsupported", "u", null, "SUBSTITUTED_WRITE")
        }
    }
}
