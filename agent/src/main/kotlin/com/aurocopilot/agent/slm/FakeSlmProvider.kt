package com.aurocopilot.agent.slm

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.ToolSchema
import com.aurocopilot.safety.SecurityAuditLog
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Deterministic scripted SLM (roadmap §22 "local SLM provider"; Phase 0.2 Part 26 "Agent
 * Tests — L3 logic with the SLM mocked/stubbed to fixed outputs"): a fixture-backed
 * [LocalModelProvider] whose "model output" is a scripted RAW TEXT string per utterance,
 * routed through the SAME [SlmOutputDecoder] the real provider shell uses — so the fake
 * exercises the real text -> Intent extraction path, including its fail-closed rejection
 * behavior (scripted malformed output decodes to REJECTED exactly as a real model's
 * malformed output would).
 *
 * Relationship to Sprint 2's [com.aurocopilot.tooling.mock.MockSlmOutput] (an honest
 * accounting, as required by the Sprint 4 constraints):
 *  - MockSlmOutput (:tooling) predates the port (ContextPack did not exist in Sprint 2)
 *    and emits Intent FIXTURES directly — it models "what the SLM would have produced"
 *    for deterministic L5/L6 testing and deliberately does not implement
 *    [LocalModelProvider];
 *  - FakeSlmProvider (:agent) implements the pinned port and models the PROVIDER PATH
 *    (ContextPack in -> raw text -> decode -> Intent out), which is the layer a real
 *    on-device engine replaces. It is a provider-shaped fixture, not a fixture generator.
 *  - The two coexist on different test rungs (Part 26); neither is "the other, renamed".
 *
 * Streaming: tokenizes the scripted raw text (whitespace split) — the shape of the
 * [PartialToken] stream, none of the latency or engine behavior of a real model.
 *
 * @param script utterance (the current turn's verbatim trimmed utterance — the pack's
 *   last ConversationTurnSummary) -> raw model text. Deterministic tests own their scripts;
 *   [DefaultScripts] ships EN / Roman-Urdu / code-switched fixtures per the Phase 0
 *   Refinement §11-§12 register plan (the seam never assumes English-only).
 * @param idGenerator injectable UUID source (deterministic tests)
 * @param clock injectable time source (deterministic tests)
 * @param audit Sprint 8 (roadmap §26, ADR-021 D2): forwarded to the [SlmOutputDecoder]
 *   this provider constructs, so a scripted MALFORMED output exercises the SAME
 *   decode-rejection audit path a real model's malformed output would — the fixture never
 *   bypasses the audit seam (mirrors the Sprint 4 rule: fixtures exercise the real decode
 *   path).
 */
class FakeSlmProvider(
    private val script: Map<String, String> = emptyMap(),
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
    private val audit: SecurityAuditLog? = null,
) : LocalModelProvider {

    private val decoder = SlmOutputDecoder(idGenerator, clock, audit)

    override fun generate(prompt: ContextPack): Intent = scriptedDecode(prompt) { text, pack ->
        decoder.decode(text, pack).intent
    }

    /**
     * Same path as [generate]: the fake's scripted output is already "constrained" by
     * construction; the [schema] parameter changes nothing observable. Documented
     * limitation — constrained-decoding differences need the real engine (on-device
     * verification item).
     */
    override fun generateStructured(prompt: ContextPack, schema: ToolSchema): Intent =
        scriptedDecode(prompt) { text, pack -> decoder.decode(text, pack).intent }

    override fun streamGenerate(prompt: ContextPack): Flow<PartialToken> = flow {
        val rawText = scriptedRawText(prompt)
        val tokens = rawText.split(WHITESPACE).filter { it.isNotBlank() }
        tokens.forEachIndexed { index, token ->
            if (index == tokens.lastIndex) {
                // P4 (ADR-051): the FINAL token carries the decoded envelope — the same
                // provider contract the production twin honours (OnDeviceSlmProvider emits
                // `decoded` on its final token, ADR-042 D3). Before this fix the fake's
                // last token carried no envelope, so binding the runTurn decodeProgress
                // listener (whose streamed leg requires a non-null final envelope) turned
                // every streamed turn into a provider-defect failure: the mirror seam was
                // only ever exercised by test doubles that DID honour the contract.
                emit(
                    PartialToken(
                        token = token,
                        index = index,
                        isFinal = true,
                        decoded = decoder.decode(rawText, prompt).intent,
                    ),
                )
            } else {
                emit(PartialToken(token = token, index = index, isFinal = false))
            }
        }
    }

    private fun <T> scriptedDecode(prompt: ContextPack, decode: (String, ContextPack) -> T): T =
        decode(scriptedRawText(prompt), prompt)

    private fun scriptedRawText(prompt: ContextPack): String {
        val utterance = prompt.conversationContext?.turns?.lastOrNull()?.utteranceSummary
        return script[utterance]
            ?: SlmProviderException.raise(
                "FakeSlmProvider: no scripted response for utterance " +
                    "'${utterance ?: "<none>"}' (turn ${prompt.turnId}) — the fake never " +
                    "guesses; extend the script or use DefaultScripts",
                idGenerator,
                clock,
            )
    }

    companion object {

        private val WHITESPACE = Regex("\\s+")

        /**
         * Register-balanced fixtures (Phase 0 Refinement §11: track each register
         * separately; §12: "AC 22 pe kar do" is the canonical code-switched example).
         * Every envelope requires `language` + `confidence` (see [SlmOutputDecoder]).
         */
        fun defaultScript(): Map<String, String> = mapOf(
            // EN
            "set the temperature to 22" to
                """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.97,"language":"EN",""" +
                """"arguments":{"temperature":22.0}}""",
            // ROMAN_UR (register kept first-class end to end)
            "temperature 22 pe set kar do" to
                """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.93,"language":"ROMAN_UR",""" +
                """"arguments":{"temperature":22.0}}""",
            // MIXED code-switch (Phase 0 Refinement §12 dataset example)
            "AC 22 pe kar do" to
                """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.9,"language":"MIXED",""" +
                """"arguments":{"temperature":22.0}}""",
            // EN read-only query
            "what is the hvac state" to
                """{"intent":"get_hvac_state","requestedTool":"get_hvac_state",""" +
                """"target":"HVAC","confidence":0.98,"language":"EN","arguments":{}}""",
        )

        /** Truncated JSON — scripted malformed output (decodes to REJECTED, fail-closed). */
        const val MALFORMED_OUTPUT: String = """{"intent": "set_hvac_temperature", """

        /** Well-formed envelope naming a tool outside the frozen catalog. */
        const val UNKNOWN_TOOL_OUTPUT: String =
            """{"intent":"set_washing_machine_cycle","requestedTool":"set_washing_machine_cycle",""" +
                """"target":"LAUNDRY","confidence":0.9,"language":"EN","arguments":{}}"""

        /** Well-formed envelope with an out-of-range argument (L5 validation must reject). */
        const val OUT_OF_RANGE_OUTPUT: String =
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"target":"HVAC","confidence":0.95,"language":"EN",""" +
                """"arguments":{"temperature":99.0}}"""
    }
}
