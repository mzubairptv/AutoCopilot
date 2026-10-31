package com.aurocopilot.app

import com.aurocopilot.agent.conversation.RagKnowledgeTurnLeg
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.domain.Language
import com.aurocopilot.tooling.CommandResult
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-107: an explanation question is answered from the bundle BEFORE the intent model. Measured: with
 * the spoken corpus on gemma, Urdu explanation questions came back as vehicle-state reads (a state
 * dump instead of an answer). Here the model ALWAYS answers "read the climate state" — the measured
 * failure — and the explanation questions are still answered from the bundle in all three registers,
 * while a command still reaches the model and executes.
 */
class ExplanationRoutingTest {

    private val bundle = Files.readString(
        generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
            .first { Files.exists(it.resolve("settings.gradle.kts")) }
            .resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"),
    )

    private val stateRead = """{"intent":"get_climate_state","requestedTool":"get_climate_state",""" +
        """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{}}"""

    private val temperature = """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
        """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"temperature":22.0}}"""

    private fun graph(reply: (String) -> String) = AuroCopilotGraph(
        slmOverride = OnDeviceLlmInference { prompt -> reply(prompt) },
        modelScript = emptyMap(),
        okfBundleJson = bundle,
    )

    @Test
    fun `explanation questions are answered from the bundle even when the model would read the state`() {
        val g = graph { stateRead }
        listOf(
            "how is idle time calculated" to Language.EN,
            "آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟" to Language.UR_SCRIPT,
            "driving score کیسے calculate ہوتا ہے؟" to Language.MIXED,
        ).forEach { (question, language) ->
            val outcome = g.textTurns.process(g.textTurns.openSession(), question, language)
            val knowledge = outcome.knowledge
            assertTrue(knowledge?.grounded == true, "$question: ${outcome.response.text}")
            assertNull(outcome.result, "$question: an explanation executes nothing")
        }
    }

    /**
     * ADR-121: the recognizer spells Urdu by sound (CI 41183407302: "آیدل ٹائم کا حصاب" for
     * "آئیڈل ٹائم کا حساب"). The glossary missed both words, the question abstained, and the model's
     * state read answered it. With sound-alike letters folded for glossary lookup, it is answered.
     */
    @Test
    fun `an explanation question spelled as a recognizer hears it is still answered from the bundle`() {
        val g = graph { stateRead }
        val outcome = g.textTurns.process(g.textTurns.openSession(), "آیدل ٹائم کا حصاب کیسے ہوتا ہے؟", Language.UR_SCRIPT)
        val knowledge = outcome.knowledge
        assertTrue(knowledge?.grounded == true, outcome.response.text)
        assertEquals("analytics/trip-metrics", knowledge!!.sources.first().conceptId.removePrefix("ur/"))
        assertNull(outcome.result, "an explanation executes nothing")
    }

    @Test
    fun `a question mixing Urdu script with English words is answered from the bundle`() {
        // Before the mixed-question rule, retrieval searched only the Urdu sections, which spell the
        // term "آئیڈل ٹائم" and never contain "idle time": the question abstained although both
        // bundles answer it. Now both are searched and the covering section is cited.
        val g = graph { stateRead }
        val outcome = g.textTurns.process(g.textTurns.openSession(), "idle time کا حساب کیسے ہوتا ہے؟", Language.MIXED)
        val knowledge = outcome.knowledge
        assertTrue(knowledge?.grounded == true, outcome.response.text)
        assertEquals("analytics/trip-metrics", knowledge!!.sources.first().conceptId.removePrefix("ur/"))
        assertNull(outcome.result)
    }

    /**
     * ADR-114 (U2): the welcome card's Urdu chip submits its text as a typed turn with NO language
     * (the shell's text path), so it must be answered from the bundle, in Urdu, on that path.
     */
    @Test
    fun `the welcome card's Urdu question chip is answered from the bundle in Urdu`() {
        val g = graph { stateRead }
        val outcome = g.textTurns.process(g.textTurns.openSession(), "آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟")
        val knowledge = outcome.knowledge
        assertTrue(knowledge?.grounded == true, outcome.response.text)
        assertEquals(Language.UR_SCRIPT, outcome.response.language)
        assertNull(outcome.result)
    }

    @Test
    fun `a command still reaches the model and executes`() {
        val g = graph { prompt -> if ("set the temperature" in prompt) temperature else stateRead }
        val outcome = g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertIs<CommandResult.Verified>(outcome.result)
    }

    @Test
    fun `the explanation rule is closed and conservative`() {
        listOf("how is idle time calculated", "what does amber mean", "why is a signal missing", "کیا مطلب ہے", "idle time kaise calculate hota hai")
            .forEach { assertTrue(RagKnowledgeTurnLeg.isExplanationQuestion(it), it) }
        listOf(
            "set the temperature to 22", // a value
            "how do I turn the fan up", // a command word
            "what is my current speed", // live state
            "ٹمپریچر 22 کر دیں", // Urdu command
            "what is the cabin temperature", // a state question, not an explanation
        ).forEach { assertFalse(RagKnowledgeTurnLeg.isExplanationQuestion(it), it) }
        assertEquals(false, RagKnowledgeTurnLeg.isExplanationQuestion(""))
    }
}
