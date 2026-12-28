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

    /** ADR-127 (guardian B2): one written digit, but not one number, or a value the tokenizer would change. */
    @Test
    fun `a claim executes typed, so anything that could change the value declines`() {
        val rules = CommandPatternParser()
        fun reason(said: String) = (rules.decide(said) as? CommandPatternParser.Decision.Decline)?.reason
        for (said in listOf("fan do 3 kar do", "پنکھا دو 3 کر دو", "volume do 4 kar do", "آواز دو 4 کر دو", "fan do, 3", "do fan 3", "fan do ko 3")) {
            assertEquals(CommandPatternParser.DeclineReason.POSSIBLE_SECOND_NUMBER, reason(said), said)
        }
        for (said in listOf("fan .5", "volume .5", "volume *2", "volume /2", "volume >30", "volume ±10", "temperature 25%", "temperature 22°")) {
            assertEquals(CommandPatternParser.DeclineReason.UNKNOWN_SYMBOL, reason(said), said)
        }
        assertTrue(rules.decide("fan -.5") is CommandPatternParser.Decision.Decline, "the sign needs no digit beside it")
        // Re-audit: read with invisible characters gone, and all punctuation that could be glued on.
        for (said in listOf(
            "fan .\u200B5", "fan .\uFEFF5", "fan .\u00AD5", "volume .\u200D5", "fan .\u06515",
            "fan ,5", "fan ،5", "fan ۔5", "fan ؛5", "fan :5", "fan ;5", "fan !5",
        )) {
            assertEquals(CommandPatternParser.DeclineReason.UNKNOWN_SYMBOL, reason(said), said)
        }
        assertEquals(CommandPatternParser.DeclineReason.RELATIVE_SIGN, reason("volume +\u200B10"))
        for (said in listOf(
            "fan 3, do", "fan 3. do", "فین 3، دو", "فین 3۔ دو", "volume 20, do", "temperature 22, do",
            "fan 3... do", "fan 3,, do", "fan 3, do;",
        )) {
            assertEquals(CommandPatternParser.DeclineReason.POSSIBLE_SECOND_NUMBER, reason(said), said)
        }
        for (said in listOf("AC band kar ke", "اے سی بند کر کے", "اے سی چلا کے", "fan 3 kar ke", "fan ke 7", "فین کے 7")) {
            assertEquals(CommandPatternParser.DeclineReason.UNFINISHED_SENTENCE, reason(said), said)
        }
    }

    @Test
    fun `the everyday forms of those same words still claim`() {
        val rules = CommandPatternParser()
        for (said in listOf(
            "fan 3 kar do", "volume 15 do", "والیوم 15 دو", "AC 22 pe kar do", "AC 22 pe do", "AC chala do",
            "پنکھے کی رفتار 3 کر دو", "temperature 22.5 kar do", "fan speed 3.", "set the fan to 3.",
            "pankhe ki speed 5 kar do", "AC ke temperature 22 kar do", "fan:3", "AC,22", "fan: 3", "fan, 3",
        )) {
            assertTrue(rules.decide(said) is CommandPatternParser.Decision.Claim, "$said: ${rules.decide(said)}")
        }
    }

    @Test
    fun `the register comes from the words`() {
        val rules = CommandPatternParser()
        assertEquals(com.aurocopilot.domain.Language.ROMAN_UR, rules.registerOf("AC band kar do"))
        assertEquals(com.aurocopilot.domain.Language.ROMAN_UR, rules.registerOf("pankha 3"))
        assertEquals(com.aurocopilot.domain.Language.UR_SCRIPT, rules.registerOf("fan 3 کر دو"))
        assertEquals(com.aurocopilot.domain.Language.EN, rules.registerOf("set the fan to 3"))
        assertEquals(com.aurocopilot.domain.Language.EN, rules.registerOf("AC 22"))
        assertEquals(com.aurocopilot.domain.Language.ROMAN_UR, rules.registerOf("fan teen"))
        assertEquals(com.aurocopilot.domain.Language.UR_SCRIPT, rules.registerOf("فین سپیڈ تین"))
        assertEquals(com.aurocopilot.domain.Language.EN, rules.registerOf("fan three"))
    }

    /** ADR-127 / ACR-F1 item 5: every field the model path fills, with nothing taken from a model. */
    @Test
    fun `a claim becomes the proposal the decoder would build`() {
        val first = java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
        val turnId = java.util.UUID.fromString("00000000-0000-0000-0000-000000000002")
        val now = java.time.Instant.parse("2026-11-01T00:00:00Z")
        val rules = CommandPatternParser(ids = { first }, clock = { now })
        val said = "fan speed 3 kar do"
        val claim = rules.decide(said) as CommandPatternParser.Decision.Claim
        val intent = rules.intentFor(claim, said, turnId, com.aurocopilot.domain.Language.ROMAN_UR)

        assertEquals("set_fan_speed", intent.intent)
        assertEquals("set_fan_speed", intent.requestedTool)
        assertEquals("HVAC", intent.target)
        assertEquals(mapOf("speed" to com.aurocopilot.domain.Value.NumberValue(3.0)), intent.arguments)
        assertEquals(mapOf<String, com.aurocopilot.domain.EntityValue>("speed" to com.aurocopilot.domain.EntityValue.NumberValue(3.0)), intent.entities)
        assertEquals(said, intent.rawUtterance)
        assertEquals(turnId, intent.turnId)
        assertEquals(first, intent.intentId)
        assertEquals(first, intent.userRequestId)
        assertEquals(now, intent.timestamp)
        assertEquals(com.aurocopilot.domain.IntentState.PARSED, intent.state)
        assertEquals(com.aurocopilot.domain.AmbiguityState.RESOLVED, intent.ambiguityState)
        assertEquals(com.aurocopilot.domain.ResponseMode.CONFIRM_RESULT, intent.responseMode)
        assertEquals(com.aurocopilot.domain.Language.ROMAN_UR, intent.language)
        assertEquals(CommandPatternParser.RULE_CONFIDENCE, intent.confidence)
        assertEquals("AUDIO", rules.intentFor(rules.decide("volume 30 kar do") as CommandPatternParser.Decision.Claim, "volume 30 kar do", turnId, com.aurocopilot.domain.Language.ROMAN_UR).target)
    }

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
            "volume *2" to DeclineReason.UNKNOWN_SYMBOL,
            "fan do 3 kar do" to DeclineReason.POSSIBLE_SECOND_NUMBER,
            "AC band kar ke" to DeclineReason.UNFINISHED_SENTENCE,
        ).forEach { (said, reason) -> assertEquals(Decision.Decline(reason), decide(said), said) }
        assertEquals(DeclineReason.entries.toSet().size, 15, "a new reason needs a row here")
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
        // ADR-158 (the owner, 2026-12-28): "please" and "zara" / "ذرا" are allowed. They ask nothing and change nothing.
        val modals = listOf("can", "could", "would", "sakte", "sakti", "sakta", "سکتے", "سکتی", "سکتا")
        assertTrue(modals.none { it in tables }, "modals on the tables")
        val negations = listOf("not", "dont", "don", "mat", "nahi", "نہ", "نہیں", "مت")
        assertTrue(negations.none { it in tables }, "negations on the tables")
        val delaysAndConditions = listOf("baad", "later", "phir", "agar", "if", "jab", "when", "بعد", "اگر", "جب", "پھر")
        assertTrue(delaysAndConditions.none { it in tables }, "delays or conditions on the tables")
        val relatives = listOf("up", "down", "increase", "decrease", "barha", "kam", "تیز", "زیادہ", "کم", "tez")
        assertTrue(relatives.none { it in tables }, "relative words on the tables")
        // The parser only ever proposes a catalog WRITE.
        val writes = MvpToolCatalog.ALL.filter { it.name.startsWith("set_") }.map { it.name }.toSet()
        assertEquals(
            setOf(CommandPatternParser.SET_FAN, CommandPatternParser.SET_TEMPERATURE, CommandPatternParser.SET_VOLUME, CommandPatternParser.SET_POWER),
            writes,
        )
    }

    /** ADR-158. */
    @Test
    fun `a friendly or polite word does not change the command`() {
        val on = claim(CommandPatternParser.SET_POWER, "power", Value.BooleanValue(true))
        val off = claim(CommandPatternParser.SET_POWER, "power", Value.BooleanValue(false))
        fun temp(n: Double) = claim(CommandPatternParser.SET_TEMPERATURE, "temperature", Value.NumberValue(n))
        fun fan(n: Double) = claim(CommandPatternParser.SET_FAN, "speed", Value.NumberValue(n))
        mapOf(
            "yaar gaari ka AC chala do" to on, "AC zara on kar dena" to on, "start the AC please" to on, "AC start karo" to on,
            "bhai AC band kar dein" to off, "ab AC off kar do please" to off, "یار اے سی بند کر دو" to off,
            "AC ki temperature 26 rakh do" to temp(26.0), "cabin ka temperature 25 rakho" to temp(25.0), "گاڑی کا درجہ حرارت 20 رکھیں" to temp(20.0),
            "please fan speed 2 kar dein" to fan(2.0), "پلیز پنکھا 3 کر دو" to fan(3.0),
        ).forEach { (said, expected) -> assertEquals(expected, decide(said), said) }
    }

    /** ADR-158: the same words around a sentence that is not that command. */
    @Test
    fun `a friendly word never carries a sentence that says something else`() {
        for (said in listOf(
            "yaar AC band mat karo", "AC band mat karna yaar", "bhai abhi AC band nahi karna", "please don't turn off the AC", "یار اے سی بند مت کرو",
            "das minute baad AC band kar dena", "agar garmi ho to AC on kar dena", "AC ab band hoga",
            "gaari band kar do", "gaari start karo", "car start", "گاڑی بند کر دو", "gaari ki speed 3 kar do", "گاڑی کی رفتار 3 کر دو",
            "yaar AC band hai", "yaar AC band hai kya", "zara dekho AC on hai", "AC start hua kya", "AC start stop", "bhai ka volume 20 tha",
            "gaari ka engine temperature 22", "car park temperature 22", "ab fan 3 ya 4 kar do", "peeche wala AC band kar do", "driver ka AC on kar do",
            "gaari ki window band kar do", "car alarm off", "gaari ka volume 5 kam kar dena", "please AC", "zara fan", "rakh do 22",
            "gaari rakh do AC band", "AC band rakho", "AC on rakhna mat", "اے سی بند رکھو",
        )) {
            assertTrue(decide(said) is Decision.Decline, "$said: ${decide(said)}")
        }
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
