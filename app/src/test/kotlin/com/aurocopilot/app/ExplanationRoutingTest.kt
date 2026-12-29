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

    private val vehicleRead = """{"intent":"get_vehicle_state","requestedTool":"get_vehicle_state",""" +
        """"target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{}}"""

    private val temperature = """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
        """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"temperature":22.0}}"""

    private fun graph(parser: Boolean = true, reply: (String) -> String) = AuroCopilotGraph(
        deterministicCommands = parser,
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
     * ADR-149: the clean transcripts of clips ur-q-offline and mix-q-idle (CI 44873110562), each heard almost exactly and
     * each failed after the recognizer — the offline question was not recognised as an explanation, so the model's state
     * read answered it; and "the" (a word with no meaning for relevance) ranked the app overview above trip metrics.
     */
    @Test
    fun `the questions the recognizer heard right are answered from the right section`() {
        val g = graph { vehicleRead }
        listOf(
            Triple("کیا یہ انٹرنٹ کے بغیر کام کرتا ہے؟", Language.UR_SCRIPT, "app/offline-and-privacy"),
            Triple("کیا یہ انٹرنیٹ کے بغیر کام کرتا ہے؟", Language.UR_SCRIPT, "app/offline-and-privacy"),
            Triple("Does it work without internet?", Language.EN, "app/offline-and-privacy"),
            Triple("How is the idle time calculated?", Language.EN, "analytics/trip-metrics"),
            Triple("How is idle time calculated?", Language.EN, "analytics/trip-metrics"),
        ).forEach { (question, language, concept) ->
            val outcome = g.textTurns.process(g.textTurns.openSession(), question, language)
            val knowledge = outcome.knowledge
            assertTrue(knowledge?.grounded == true, "$question: ${outcome.response.text}")
            assertEquals(concept, knowledge!!.sources.first().conceptId.removePrefix("ur/"), question)
            assertNull(outcome.result, "$question: an explanation executes nothing")
        }
    }

    /** ADR-149: the wider phrase list never takes a command — a command word or a number still disqualifies it. */
    @Test
    fun `an offline phrase inside a command is still a command`() {
        listOf("turn off the internet radio", "offline mode on kar do", "volume 20 kar do kaam karta hai").forEach {
            assertFalse(RagKnowledgeTurnLeg.isExplanationQuestion(it), it)
        }
        listOf("does it work offline", "kya yeh internet ke baghair kaam karta hai", "کیا یہ آف لائن کام کرتی ہے").forEach {
            assertTrue(RagKnowledgeTurnLeg.isExplanationQuestion(it), it)
        }
    }

    /**
     * ADR-149 (guardian F3): "does the AC work?" asks about this car's part, not how the app works. It must not be
     * answered from the offline page; the model's state read still answers it, as before ADR-149.
     */
    @Test
    fun `asking whether a part works is not an offline question`() {
        val g = graph { vehicleRead }
        listOf(
            "کیا اے سی کام کرتا ہے؟" to Language.UR_SCRIPT,
            "AC kaam karta hai?" to Language.ROMAN_UR,
            "does the fan work?" to Language.EN,
        ).forEach { (question, language) ->
            val outcome = g.textTurns.process(g.textTurns.openSession(), question, language)
            assertTrue(outcome.knowledge?.grounded != true, "$question was answered from ${outcome.knowledge?.sources}")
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

    /**
     * ADR-122: the clean transcript of clip mix-q-score (CI runs 41183407302 and 41186831297) and the
     * dictionary spelling of the same question. A REGRESSION PIN, not the proof of the change: this
     * passes without ADR-122's glossary entries too ("ڈرائیونگ سکور" alone finds the section). The
     * clip failed in CI on its ANSWER (the model wrote "کلک", click, for "calculate"), which is the
     * validator gap ADR-122 leaves open. `GlossaryFoldTest` proves the new entries themselves.
     */
    @Test
    fun `the recognizer-spelled driving-score question is answered from the bundle`() {
        val g = graph { stateRead }
        for (question in listOf(
            "ڈرائیونگ سکور کیسے کلکیالٹ ہوتا ہے", "ڈرائیونگ اسکور کیسے کیلکولیٹ ہوتا ہے؟",
            "ڈرائیونگ اسکور کیسے calcialate ہوتا ہے", "ڈرائیونگ اسکور کیسے کلکیالیٹ ہوتا ہے", // round 4, runs 52486330538 and 52486349630
        )) {
            val outcome = g.textTurns.process(g.textTurns.openSession(), question, Language.UR_SCRIPT)
            val knowledge = outcome.knowledge
            assertTrue(knowledge?.grounded == true, "$question: ${outcome.response.text}")
            // 2026-12-29: until then this pinned the trip page, whose only words on the score were a link to the score's own page.
            assertEquals("analytics/driving-score", knowledge!!.sources.first().conceptId.removePrefix("ur/"), question)
            assertNull(outcome.result, "$question: an explanation executes nothing")
        }
    }

    /** 2026-12-29: when the colour of a warning light was not understood, the driver hears the red light's advice, not the amber one's. */
    @Test
    fun `a warning light of unknown colour gets the red light's advice, and a named colour its own`() {
        val g = graph { stateRead }
        fun titleFor(question: String, language: Language): String? =
            g.textTurns.process(g.textTurns.openSession(), question, language).knowledge?.sources?.firstOrNull()?.title
        for (question in listOf("صرخوارنگ لائٹ آئے تو کیا کروں؟", "وارننگ لائٹ آئے تو کیا کروں؟", "سرخ وارننگ لائٹ آئے تو کیا کروں؟")) {
            assertTrue(titleFor(question, Language.UR_SCRIPT).orEmpty().contains("سرخ"), "$question -> ${titleFor(question, Language.UR_SCRIPT)}")
        }
        assertTrue(titleFor("What should I do about a warning light?", Language.EN).orEmpty().contains("red"))
        assertTrue(titleFor("What should I do about an amber warning light?", Language.EN).orEmpty().contains("amber"))
        assertTrue(titleFor("پیلی وارننگ لائٹ آئے تو کیا کروں؟", Language.UR_SCRIPT).orEmpty().contains("پیلی"))
    }

    /**
     * ADR-122: the clean transcript of clip mix-cmd-fan. The model now reads "fan speed 3" — the English
     * words the driver said — and the command executes; before, the Urdu-script spelling reached the
     * model as written and was answered with a state read.
     */
    @Test
    fun `fan speed written in Urdu script reaches the model as fan speed and executes`() {
        val fan = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
            """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":3.0}}"""
        val g = graph(parser = false) { prompt -> if ("fan speed 3" in prompt) fan else stateRead } // ADR-127
        val outcome = g.textTurns.process(g.textTurns.openSession(), "فن سپیٹ 3 کردو", Language.MIXED)
        assertIs<CommandResult.Verified>(outcome.result, outcome.response.text)
        assertEquals("set_fan_speed", outcome.toolName)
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
        val g = graph(parser = false) { prompt -> if ("set the temperature" in prompt) temperature else stateRead } // ADR-127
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
