package com.aurocopilot.agent.command

import com.aurocopilot.agent.command.CommandPatternParser.Decision
import com.aurocopilot.agent.command.CommandPatternParser.DeclineReason
import com.aurocopilot.agent.conversation.CommandTurnProcessor
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.MvpToolCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ACR-F1 (ADR-124): the parser's own contract — every tool in the three registers, every decline
 * reason with at least one row, and the table guards the ACR's Risk section names. The utterances go
 * through the real TextNormalizer first, exactly as the turn spine would hand them over.
 */
class CommandPatternParserTest {

    private val parser = CommandPatternParser()
    private val normalizer = TextNormalizer()

    private fun decide(said: String): Decision = parser.decide(normalizer.normalize(said).text)

    private fun claim(tool: String, argument: String, value: Value) = Decision.Claim(tool, argument, value)

    @Test
    fun `each tool is claimed in English, Roman Urdu and Urdu script`() {
        val fan = claim(CommandPatternParser.SET_FAN, "speed", Value.NumberValue(3.0))
        val temp = claim(CommandPatternParser.SET_TEMPERATURE, "temperature", Value.NumberValue(22.0))
        val volume = claim(CommandPatternParser.SET_VOLUME, "level", Value.NumberValue(40.0))
        val off = claim(CommandPatternParser.SET_POWER, "power", Value.BooleanValue(false))
        val on = claim(CommandPatternParser.SET_POWER, "power", Value.BooleanValue(true))
        mapOf(
            "set the fan speed to 3" to fan, "pankhe ki speed 3 kar do" to fan, "پنکھے کی رفتار تین کر دے" to fan,
            "set the temperature to 22 degrees" to temp, "temperature 22 pe set kar do" to temp, "درجہ حرارت 22 ڈگری کر دو" to temp,
            "set the volume to 40" to volume, "awaz 40 kar do" to volume, "آواز چالیس کر دیں" to volume,
            "turn off the ac" to off, "AC band kar do" to off, "اے سی بند کر دو" to off,
            "turn on the climate" to on, "AC chala do" to on, "اے سی آن کریں" to on,
        ).forEach { (said, expected) -> assertEquals(expected, decide(said), said) }
    }

    @Test
    fun `every decline reason has a row`() {
        mapOf(
            "lights 3 kar do" to DeclineReason.UNKNOWN_WORD,
            "speed 3 kar do" to DeclineReason.NO_DEVICE,
            "fan 3 temperature 22" to DeclineReason.TWO_DEVICES,
            "pankha kar do" to DeclineReason.NO_VALUE,
            "temperature 22 24" to DeclineReason.TWO_VALUES,
            "AC on 22 kar do" to DeclineReason.VALUE_AND_SWITCH,
            "AC on off" to DeclineReason.TWO_SWITCHES,
            "fan 2.5 kar do" to DeclineReason.NOT_A_WHOLE_NUMBER,
            "fan off kar do" to DeclineReason.NO_SUCH_COMMAND,
            "AC band?" to DeclineReason.QUESTION,
            "volume +10" to DeclineReason.RELATIVE_SIGN,
            "AC ki speed 3 kar do" to DeclineReason.AMBIGUOUS_TARGET,
        ).forEach { (said, reason) -> assertEquals(Decision.Decline(reason), decide(said), said) }
        assertEquals(DeclineReason.entries.toSet().size, 12, "a new reason needs a row here")
    }

    @Test
    fun `guardian rows - question marks, signs, seat, AC with a speed word, foreign digits`() {
        for (said in listOf("fan 3?", "اے سی بند؟", "fan -1", "fan +1 kar do", "fan − 2")) {
            assertTrue(decide(said) is Decision.Decline, said)
        }
        // "سیٹ" is the verb only before a form of "کر"; otherwise it is "seat".
        assertTrue(decide("سیٹ کا اے سی آن کر دو") is Decision.Decline)
        assertTrue(decide("سیٹ کا ٹمپریچر 22 کر دو") is Decision.Decline)
        assertEquals(
            claim(CommandPatternParser.SET_TEMPERATURE, "temperature", Value.NumberValue(22.0)),
            decide("تمپریچر کو 22 پر سیٹ کر دو"),
        )
        // AC + a bare number is a temperature only inside 16–30; a level word is the fan's or volume's.
        assertEquals(Decision.Decline(DeclineReason.AMBIGUOUS_TARGET), decide("AC 3 kar do"))
        assertEquals(Decision.Decline(DeclineReason.AMBIGUOUS_TARGET), decide("AC level 2"))
        assertEquals(claim(CommandPatternParser.SET_VOLUME, "level", Value.NumberValue(40.0)), decide("volume level 40 kar do"))
        // Arabic-Indic and Urdu digits reach the parser as ASCII (normalizer v5).
        assertEquals(claim(CommandPatternParser.SET_FAN, "speed", Value.NumberValue(3.0)), decide("fan ٣ kar do"))
        assertEquals(claim(CommandPatternParser.SET_FAN, "speed", Value.NumberValue(3.0)), decide("fan ۳ kar do"))
        // A non-ASCII digit that reached the parser unfolded is an unknown word, never a crash.
        assertTrue(parser.decide("fan ٣") is Decision.Decline)
    }

    @Test
    fun `table guard - no question word, modal or catalog read is on the parser's tables`() {
        val tables = CommandPatternParser.TABLE_WORDS
        val questionWords = CommandTurnProcessor.QUESTION_WORDS.filter { it in tables }
        assertTrue(questionWords.isEmpty(), "question words on the tables: $questionWords")
        val modals = listOf("can", "could", "would", "please", "sakte", "sakti", "sakta", "zara", "سکتے", "سکتی", "سکتا", "ذرا")
        assertTrue(modals.none { it in tables }, "modals on the tables")
        val negations = listOf("not", "dont", "don", "mat", "nahi", "نہ", "نہیں", "مت")
        assertTrue(negations.none { it in tables }, "negations on the tables")
        val relatives = listOf("up", "down", "increase", "decrease", "barha", "kam", "تیز", "زیادہ", "کم", "tez")
        assertTrue(relatives.none { it in tables }, "relative words on the tables")
        // The parser only ever proposes a catalog WRITE.
        val writes = MvpToolCatalog.ALL.filter { it.name.startsWith("set_") }.map { it.name }.toSet()
        assertEquals(
            setOf(CommandPatternParser.SET_FAN, CommandPatternParser.SET_TEMPERATURE, CommandPatternParser.SET_VOLUME, CommandPatternParser.SET_POWER),
            writes,
        )
    }

    @Test
    fun `the unsupported domains decline in all three registers`() {
        for (said in listOf(
            "turn on the interior lights", "roll down the windows", "turn on the seat heating",
            "windows neeche kar do", "batti on kar do", "کھڑکی بند کر دو", "لائٹ آن کر دو", "دروازہ بند کر دو",
        )) {
            assertTrue(decide(said) is Decision.Decline, said)
        }
    }
}
