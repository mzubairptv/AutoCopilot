package com.aurocopilot.agent.command

import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.tooling.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-F2 (ADR-134): the parser's own contract. Utterances go through the real TextNormalizer first, as the turn spine
 * hands them over. A wrong claim here reads the wrong state, so the declines matter more than the claims.
 */
class StateQuestionParserTest {

    private val rules = StateQuestionParser()
    private val normalizer = TextNormalizer()

    private fun decide(said: String) = rules.decide(normalizer.normalize(said).text)

    @Test
    fun `the closed climate questions read the climate in three registers`() {
        for (said in listOf(
            "what is the hvac state",
            "what's the hvac state",
            "whats the fan speed",
            "what is the temperature",
            "what is the current temperature",
            "what is the fan speed right now",
            "show me the fan speed",
            "tell me the temperature",
            "is the ac on",
            "is the AC off?",
            "ac status?",
            "check the climate",
            "hvac ka state batao",
            "fan speed kitni hai",
            "temperature kya hai",
            "AC chal raha hai?",
            "kya AC band hai",
            "pankhe ki raftar kitni hai",
            "hvac کی حالت بتاؤ",
            "درجہ حرارت کتنا ہے",
            "پنکھے کی رفتار کیا ہے",
            "کیا اے سی چل رہا ہے",
            "کیا اے سی بند ہے",
        )) {
            assertEquals(StateQuestionParser.GET_HVAC_STATE, decide(said), said)
        }
    }

    @Test
    fun `the closed audio questions read the audio in three registers`() {
        for (said in listOf(
            "what is the volume",
            "how much is the volume",
            "what is the audio state",
            "audio volume check karo",
            "volume check kar",
            "volume kitni hai",
            "awaz kitni hai",
            "آواز کتنی ہے",
            "والیوم کیا ہے",
            "آواز چیک کریں",
        )) {
            assertEquals(StateQuestionParser.GET_AUDIO_STATE, decide(said), said)
        }
    }

    @Test
    fun `the car needs its own state word, because any other question about it means something else`() {
        for (said in listOf("what is the vehicle state", "car ka status batao", "gaari ki halat batao", "گاڑی کی حالت بتاؤ")) {
            assertEquals(StateQuestionParser.GET_VEHICLE_STATE, decide(said), said)
        }
        for (said in listOf("how is the car", "show me the car", "gaari kaisi hai", "car kya hai")) {
            assertNull(decide(said), said)
        }
    }

    @Test
    fun `a command never reads as a question`() {
        for (said in listOf(
            "AC band kar do",
            "AC band karo",
            "AC on",
            "AC band",
            "fan 3",
            "fan speed 3 kar do",
            "volume 30 pe kar do",
            "set the temperature to 24",
            "turn on the ac",
            "turn the volume up",
            "پنکھے کی رفتار 3 کر دے",
            "آواز 50 کر دو",
            "اے سی بند کر دو",
            "karo AC check",
            "AC band kar check",
            "can you check and turn off the ac",
        )) {
            assertNull(decide(said), said)
        }
    }

    @Test
    fun `a number declines even with question words, in digits or in words`() {
        for (said in listOf("fan 3 kya hai", "is the fan 3", "temperature 22 hai kya", "fan teen hai kya", "volume das kya hai")) {
            assertNull(decide(said), said)
        }
    }

    @Test
    fun `any word off the tables declines, so what a state read cannot answer reaches the model`() {
        for (said in listOf(
            "what is the outside temperature",
            "what is the engine temperature",
            "what is the coolant temperature",
            "bahar ka temperature kya hai",
            "باہر کا درجہ حرارت کتنا ہے",
            "why is the ac on",
            "when was the fan on",
            "did the ac turn off",
            "ac kyun band hai",
            "is the ac not on",
            "AC nahi chal raha hai",
            "what does the fan do",
            "what can the volume do",
            "is the driver temperature ok",
            "what is the right temperature",
            "what is the left temperature",
            "what is my temperature",
            "meri side ka temperature kya hai",
            "rear fan speed kitni hai",
            "what is the fan and what is the car state",
            "tell me a joke about the fan",
            "make it comfortable",
            "turn on the interior lights",
        )) {
            assertNull(decide(said), said)
        }
    }

    @Test
    fun `without question evidence a state word is a statement`() {
        for (said in listOf("hvac", "the fan speed", "ac on hai", "temperature", "audio volume", "volume", "AC band hai")) {
            assertNull(decide(said), said)
        }
    }

    @Test
    fun `two things asked at once decline`() {
        for (said in listOf("what is the fan and volume", "volume aur fan kya hai", "ac temperature volume kya hai", "what is the car state and the volume")) {
            assertNull(decide(said), said)
        }
    }

    @Test
    fun `a sign or an arithmetic symbol declines`() {
        for (said in listOf("volume -", "what is the fan + the volume", "is the volume > the fan", "temperature = kya hai")) {
            assertNull(decide(said), said)
        }
    }

    @Test
    fun `it can only name read tools from the catalog`() {
        val registry = ToolRegistry()
        for (tool in listOf(StateQuestionParser.GET_HVAC_STATE, StateQuestionParser.GET_AUDIO_STATE, StateQuestionParser.GET_VEHICLE_STATE)) {
            assertEquals(ExecutionSemantics.GET_PROPERTY, assertNotNull(registry.lookup(tool), tool).execution, tool)
        }
    }

    @Test
    fun `no sentence both parsers would claim`() {
        val commands = CommandPatternParser()
        // The command tables hold no question word, so a claim by one is a decline by the other.
        for (said in listOf("what is the hvac state", "volume kitni hai", "is the ac on", "fan 3", "AC band kar do", "AC on", "volume 30")) {
            val normalized = normalizer.normalize(said).text
            val command = commands.decide(normalized) is CommandPatternParser.Decision.Claim
            val question = rules.decide(normalized) != null
            assertTrue(!(command && question), said)
        }
        val shared = StateQuestionParser.TABLE_WORDS.intersect(CommandPatternParser.FILLERS)
        assertTrue(shared.none { it in setOf("what", "kya", "کیا", "is", "batao", "kitni") }, "question words on the command tables: $shared")
    }

    @Test
    fun `the reply follows what the driver wrote`() {
        assertEquals(Language.UR_SCRIPT, rules.registerOf("hvac کی حالت بتاؤ"))
        assertEquals(Language.ROMAN_UR, rules.registerOf("hvac ka state batao"))
        assertEquals(Language.ROMAN_UR, rules.registerOf("audio volume check karo"))
        assertEquals(Language.EN, rules.registerOf("what is the hvac state"))
    }

    @Test
    fun `the tables hold no write verb, relative word, negation or zone`() {
        val words = StateQuestionParser.TABLE_WORDS
        for (forbidden in listOf(
            "set", "turn", "switch", "increase", "decrease", "up", "down", "barha", "kam", "tez", "not", "nahi", "mat", "نہیں",
            "driver", "passenger", "left", "right", "front", "rear", "back", "my", "meri", "mera", "میری", "میرا", "why", "when", "where", "who", "was", "did", "kyun", "kab", "کیوں", "کب",
        )) {
            assertTrue(forbidden !in words, forbidden)
        }
    }
}
