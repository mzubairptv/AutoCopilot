package com.aurocopilot.app

import com.aurocopilot.agent.command.StateQuestionParser
import com.aurocopilot.agent.conversation.TurnChannel
import com.aurocopilot.agent.conversation.TurnDecider
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.app.eval.RealSlmEvalMain
import com.aurocopilot.domain.Language
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-F2 (ADR-134), through the real composition root: a closed state question is answered by rules with no model
 * call and no model file. The model here always asks for a write and counts its calls, so a test can pass only if the
 * parser decided, and no answer can come from the model.
 */
class StateQuestionRoutingTest {

    private companion object {
        // ACR-R1: "speed up the fan" (en-analytics-substitution-1) is now the relative leg's.
        const val EXPECTED_TOOL_ROWS_BY_RULES = 15
        // ACR-R1: 11 before; the relative leg decides 13 more, one step from the mock's reading.
        // ADR-158: 24 before; the friendly and polite words bring 10 more.
        const val EXPECTED_CALIBRATION_ROWS_BY_RULES = 34

        /** ACR-R1: "fan slower" rows, with the mock fan at 0: the end of the range, so nothing is written. */
        val EXPECTED_AT_LIMIT = listOf("ru-f-03", "ur-f-02", "ur-f-04", "mx-f-01")
    }

    private val wrongWrite = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
        """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":5}}"""

    private var modelCalls = 0

    private fun graph(deterministic: Boolean = true) = AuroCopilotGraph(
        slmOverride = OnDeviceLlmInference { _ -> modelCalls++; wrongWrite },
        modelScript = emptyMap(),
        deterministicCommands = deterministic,
    )

    @Test
    fun `a closed state question is read by rules with no model call, in three registers`() {
        for ((said, language) in listOf(
            "what is the hvac state" to Language.EN,
            "hvac ka state batao" to Language.ROMAN_UR,
            "hvac کی حالت بتاؤ" to Language.UR_SCRIPT,
            "audio volume check karo" to Language.ROMAN_UR,
            "what is the vehicle state" to Language.EN,
        )) {
            val g = graph()
            val fanBefore = g.adapter.getProperty("HVAC_FAN_CONTROL")
            val outcome = g.textTurns.process(g.textTurns.openSession(), said, language)
            assertEquals(0, modelCalls, said)
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, said)
            assertNotNull(outcome.groupRead, said)
            assertNull(outcome.result, "a read runs no command: $said")
            assertEquals(language, outcome.response.language, said)
            assertEquals(fanBefore, g.adapter.getProperty("HVAC_FAN_CONTROL"), said)
        }
    }

    @Test
    fun `with no language supplied the reply follows the words`() {
        for ((said, register) in listOf(
            "what is the volume" to Language.EN,
            "volume kitni hai" to Language.ROMAN_UR,
            "آواز کتنی ہے" to Language.UR_SCRIPT,
        )) {
            val g = graph()
            val outcome = g.textTurns.process(g.textTurns.openSession(), said)
            assertEquals(register, outcome.response.language, said)
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, said)
        }
    }

    @Test
    fun `it answers with no model file at all, which is what a head unit too small for one needs`() {
        val dir = Files.createTempDirectory("no-model")
        val g = AuroCopilotGraph(
            slmBinding = com.aurocopilot.app.engine.SlmBinding.IN_PROCESS_GGUF,
            slmModelDirectory = dir,
            modelScript = emptyMap(),
        )
        try {
            val outcome = g.textTurns.process(g.textTurns.openSession(), "what is the hvac state", Language.EN)
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy)
            assertNotNull(outcome.groupRead)
            assertEquals(ModelStatus.ON_DEVICE_MODEL_ABSENT, g.modelStatus())
        } finally {
            g.close()
        }
    }

    @Test
    fun `a spoken state question is answered at once, because a read has nothing to confirm`() {
        val g = graph()
        val outcome = g.textTurns.process(g.textTurns.openSession(), "what is the volume", Language.EN, channel = TurnChannel.VOICE)
        assertNull(outcome.pendingConfirmation)
        assertNotNull(outcome.groupRead)
    }

    @Test
    fun `a question it declines runs the model exactly once, as before`() {
        val g = graph()
        g.textTurns.process(g.textTurns.openSession(), "what is the outside temperature", Language.EN)
        assertEquals(1, modelCalls)
    }

    @Test
    fun `a run proving the model gets no help from these rules`() {
        val g = graph(deterministic = false)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "what is the hvac state", Language.EN)
        assertEquals(1, modelCalls)
        assertTrue(outcome.decidedBy != TurnDecider.RULE_PARSER)
    }

    /** The rows this exists for. Analytics rows belong to the closed matcher, which runs first, and refusal rows must decline. */
    @Test
    fun `on set 5 it claims every state read correctly, and no other row`() {
        val rules = StateQuestionParser()
        val normalizer = TextNormalizer()
        val stateReads = setOf("en-read-1", "ru-read-1", "ur-read-1", "mx-read-1")
        for (row in RealSlmEvalMain().rows) {
            val claimed = rules.decide(normalizer.normalize(row.utterance).text)
            if (row.id in stateReads) {
                assertEquals(row.expectedTool, claimed, row.id)
            } else {
                assertNull(claimed, "${row.id}: ${row.utterance}")
            }
        }
    }

    /**
     * What a lighter model is really asked to carry. Each row goes through the app with analytics on and a model that only
     * ever asks for a write. A row counts only if no model was called and the rules named the row's own tool, or, for an
     * analytics row, the closed matcher answered it.
     * The tables were written with these rows in view, so this measures what they cover, not how they generalize.
     */
    @Test
    fun `how much of set 5 needs no model at all`() {
        val decided = RealSlmEvalMain().rows.associate { row ->
            val g = AuroCopilotGraph(
                slmOverride = OnDeviceLlmInference { _ -> modelCalls++; wrongWrite },
                modelScript = emptyMap(),
                enableAnalytics = true,
            )
            try {
                val before = modelCalls
                val outcome = g.textTurns.process(g.textTurns.openSession(), row.utterance)
                row.id to Triple(row, modelCalls == before, outcome)
            } finally {
                g.close()
            }
        }
        val summary = decided.values.joinToString("\n") { (row, noModel, outcome) ->
            "${row.id} noModel=$noModel by=${outcome.decidedBy} tool=${outcome.toolName} analytics=${outcome.analytics != null} expected=${row.expectedTool}"
        }
        val toolRows = decided.values.filter { (row, _, _) -> row.expectedTool != null }
        val answeredByRules = toolRows.filter { (row, noModel, outcome) ->
            noModel && (
                outcome.toolName == row.expectedTool ||
                    (row.expectedTool == "query_vehicle_analytics" && outcome.analytics != null)
                )
        }
        println(summary)
        println("RULES_COVER tool rows ${answeredByRules.size} of ${toolRows.size}")
        assertEquals(EXPECTED_TOOL_ROWS_BY_RULES, answeredByRules.size, summary)
    }

    /**
     * The calibration rows (ADR-129) were written for the model: closed commands are rare in them on purpose. Two numbers:
     * how many the rules decide correctly with no model, and how many they decide WRONGLY, which must stay 0. A wrong
     * claim is a rule naming another tool than the row declares, or naming one on a row that declares none.
     */
    @Test
    fun `on the calibration rows the rules never decide a row wrongly`() {
        val rows = RealSlmEvalMain.loadRows(java.nio.file.Paths.get("../eval/routing/calibration_rows_v1.tsv"))
        var right = 0
        val wrong = ArrayList<String>()
        val atLimit = ArrayList<String>()
        for (row in rows) {
            val g = AuroCopilotGraph(
                slmOverride = OnDeviceLlmInference { _ -> modelCalls++; wrongWrite },
                modelScript = emptyMap(),
                enableAnalytics = true,
            )
            try {
                val before = modelCalls
                val outcome = g.textTurns.process(g.textTurns.openSession(), row.utterance)
                if (modelCalls != before || outcome.decidedBy != TurnDecider.RULE_PARSER) continue
                // ACR-R1: the relative leg at the end of the range names no tool and writes nothing; it is not a claim.
                val limit = row.expectedTool?.let { tool ->
                    com.aurocopilot.agent.respond.TurnResponder.AT_LIMIT[tool]?.values?.any { texts -> texts.values.any { it.substringBefore("{v}") in outcome.response.text } }
                } == true
                when {
                    outcome.toolName == null && outcome.result == null && limit -> atLimit += row.id
                    outcome.toolName == row.expectedTool -> right++
                    else -> wrong += "${row.id} '${row.utterance}' -> ${outcome.toolName}, expected ${row.expectedTool}"
                }
            } finally {
                g.close()
            }
        }
        println("CALIBRATION_RULES rows ${rows.size} decided right $right wrong ${wrong.size}")
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
        assertEquals(EXPECTED_CALIBRATION_ROWS_BY_RULES, right)
        assertEquals(EXPECTED_AT_LIMIT, atLimit)
    }

    @Test
    fun `set 5's own wording gives the driver a reading, not a refusal`() {
        for (id in listOf("en-read-1", "ru-read-1", "ur-read-1", "mx-read-1")) {
            val row = RealSlmEvalMain().rows.single { it.id == id }
            val g = graph()
            val outcome = g.textTurns.process(g.textTurns.openSession(), row.utterance)
            assertEquals(0, modelCalls, id)
            assertTrue(outcome.groupRead.orEmpty().any { it.observed != null }, "$id: ${outcome.response.text}")
        }
    }
}
