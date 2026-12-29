package com.aurocopilot.app

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.agent.context.ConversationContext
import com.aurocopilot.agent.conversation.ConversationTurnSummary
import com.aurocopilot.agent.slm.SlmPromptRenderer
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.app.eval.RealSlmEvalMain
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.tooling.MvpToolCatalog
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ADR-047 D3's contract drift pin: `tools/notebooks/contract/slm_contract.json` is the ONE
 * artifact the SFT notebooks read, and this test asserts every load-bearing value in it equals
 * the runtime constant it mirrors.
 *
 * Why a test and not a comment: the notebook copy of the preamble/schema is Python-side text a
 * reviewer will not re-read against Kotlin, and a silent divergence means the model is TRAINED
 * under one contract and SERVED under another — the failure shape this repo's whole eval
 * discipline exists to catch, arriving through the one door (a data artifact) no wire guard
 * watches. The pin makes the divergence a red test instead.
 *
 * The artifact is deliberately NOT generated from the constants at build time: a generated file
 * would always agree, which is the same as having no pin. Hand-written on both sides + asserted
 * equal is the point.
 */
class SlmContractArtifactTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent
        }
        dir ?: fail("Could not locate the repository root (no settings.gradle.kts above the working directory)")
    }

    private val contract: JsonObject by lazy {
        val path = repoRoot.resolve("tools/notebooks/contract/slm_contract.json")
        if (!Files.exists(path)) fail("Contract artifact missing at $path")
        Json.parseToJsonElement(Files.readString(path)).jsonObject
    }

    private fun JsonObject.string(key: String): String =
        (this[key] ?: fail("contract artifact has no '$key'")).jsonPrimitive.content

    private fun JsonObject.int(key: String): Int = string(key).toInt()

    @Test
    fun `the artifact's model identity matches the bound runtime constants (ADR-047 D3)`() {
        val model = contract["boundModel"]!!.jsonObject
        assertEquals(LlamaServerInference.MODEL_ID, model.string("modelId"))
        assertEquals(LlamaServerInference.DEFAULT_MAX_TOKENS, contract["sampling"]!!.jsonObject.int("maxTokens"))
    }

    @Test
    fun `the artifact's prompt and decode-shape versions match the runtime (ADR-047 D3)`() {
        assertEquals(LlamaServerInference.PREAMBLE_ITERATION, contract.int("preambleIteration"))
        assertEquals(LlamaServerInference.GRAMMAR_ITERATION, contract.int("grammarIteration"))
    }

    @Test
    fun `the artifact's preamble is byte-identical to the runtime preamble (ADR-047 D3)`() {
        // Byte-identical, not "equivalent": the notebooks feed this exact string to the chat
        // template, and the runtime feeds its exact string to the same template. One character
        // of drift is one contract with two copies.
        assertEquals(LlamaServerInference.ENVELOPE_PREAMBLE, contract.string("envelopePreamble"))
    }

    @Test
    fun `the artifact's decode schemas are byte-identical to the runtime schemas (ADR-047 D3)`() {
        assertEquals(LlamaServerInference.REQUESTED_TOOL_SCHEMA, contract.string("requestedToolSchema"))
        assertEquals(LlamaServerInference.RESPONSE_JSON_SCHEMA, contract.string("responseJsonSchema"))
    }

    @Test
    fun `the artifact's tool catalog equals the frozen 8-tool catalog, in order (ADR-047 D3)`() {
        val listed = contract["toolCatalog"]!!.jsonArray.map { it.jsonPrimitive.content }
        val frozen = MvpToolCatalog.ALL.map { it.name }
        assertEquals(frozen, listed)
    }

    @Test
    fun `the artifact's sampling is greedy, as the ship rule pre-states (ADR-047 D3)`() {
        // ADR-047 D1's comparison pre-states greedy sampling. The runtime now reads a named
        // constant in its request body rather than a literal, so this asserts the two sides
        // cannot silently disagree about the one axis the rule depends on (tester finding, rung 28).
        val sampling = contract["sampling"]!!.jsonObject
        assertEquals(LlamaServerInference.SAMPLING_TEMPERATURE, sampling["temperature"]!!.jsonPrimitive.content.toDouble())
        assertEquals(LlamaServerInference.DEFAULT_MAX_TOKENS, sampling.int("maxTokens"))
    }

    @Test
    fun `the artifact's harness main class names the real harness class (ADR-047 D3)`() {
        // 03-eval.ipynb prints this command for the user to run. If the harness moves, the
        // notebook's printed command would be wrong while everything else stayed green.
        val expected = RealSlmEvalMain::class.qualifiedName + "Kt" // top-level main -> <Class>Kt
        assertEquals(expected, contract["harness"]!!.jsonObject.string("mainClass"))
    }

    @Test
    fun `the artifact's eval-set version matches the harness (ADR-047 D3)`() {
        assertEquals(RealSlmEvalMain.EVAL_SET_VERSION, contract.int("evalSetVersion"))
    }

    @Test
    fun `the artifact's prompt template renders to the exact served prompt (ADR-047 D3)`() {
        // The strongest form of the pin: not "the strings look equal" but "the RENDERER's
        // output, for a minimal pack, equals the template the notebook will reproduce".
        // The eval harness renders with no tool-schema hint (generate → schemaHint = null),
        // so a one-turn pack IS the served prompt shape.
        val utterance = "set the temperature to 22"
        val pack = ContextPack(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = UUID.randomUUID(),
            coarseDomains = emptyList(),
            conversationContext = ConversationContext(
                turns = listOf(
                    ConversationTurnSummary(
                        turnId = UUID.randomUUID(),
                        utteranceSummary = utterance,
                        outcome = "IN_PROGRESS",
                    )
                ),
                sessionId = UUID.randomUUID(),
            ),
            vehicleContext = null,
            userContext = null,
            knowledgeContext = null,
            temporalContext = null,
            drivingContext = null,
            tokenBudget = 512,
            assembledAt = Instant.now(),
        )
        val rendered = SlmPromptRenderer().render(pack, outputSchemaHint = null)
        val template = contract["promptFormat"]!!.jsonObject.string("renderedTemplate")
        assertEquals(template.replace("{utterance}", utterance), rendered)
    }

    @Test
    fun `the compact envelope round 3 is trained on is the one the app serves (ADR-164)`() {
        val compact = contract["compactEnvelope"]!!.jsonObject
        assertEquals(LlamaServerInference.COMPACT_PREAMBLE, compact.string("envelopePreamble"))
        assertEquals(LlamaServerInference.COMPACT_RESPONSE_JSON_SCHEMA, compact.string("responseJsonSchema"))
        assertEquals(LlamaServerInference.COMPACT_PREAMBLE_ITERATION, compact.int("preambleIteration"))
        assertEquals(LlamaServerInference.COMPACT_GRAMMAR_ITERATION, compact.int("grammarIteration"))
    }
}
