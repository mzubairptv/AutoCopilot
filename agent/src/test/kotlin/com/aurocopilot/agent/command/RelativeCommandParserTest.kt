package com.aurocopilot.agent.command

import com.aurocopilot.agent.command.RelativeCommandParser.Decision
import com.aurocopilot.agent.command.RelativeCommandParser.DeclineReason
import com.aurocopilot.agent.command.RelativeCommandParser.Direction
import com.aurocopilot.agent.conversation.CommandTurnProcessor
import com.aurocopilot.agent.language.TextNormalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ACR-R1: the relative parser's own contract — each device in the three registers, each decline reason with at least
 * one row, and the table guards. The utterances go through the real TextNormalizer first, as the turn spine hands them.
 */
class RelativeCommandParserTest {

    private val parser = RelativeCommandParser()
    private val normalizer = TextNormalizer()

    private fun decide(said: String): Decision = parser.decide(normalizer.normalize(said).text)

    private fun reason(said: String) = (decide(said) as? Decision.Decline)?.reason

    private val volume = CommandPatternParser.SET_VOLUME
    private val fan = CommandPatternParser.SET_FAN
    private val temperature = CommandPatternParser.SET_TEMPERATURE

    @Test
    fun `the calibration's relative commands are claimed, in all three registers`() {
        val expected = listOf(
            // English
            "make the music louder" to Decision.Claim(volume, "level", Direction.UP),
            "turn the volume up" to Decision.Claim(volume, "level", Direction.UP),
            "volume down a bit" to Decision.Claim(volume, "level", Direction.DOWN),
            "fan faster please" to Decision.Claim(fan, "speed", Direction.UP),
            "yaar gaari ka fan tez kar do" to Decision.Claim(fan, "speed", Direction.UP),
            "turn down the fan" to Decision.Claim(fan, "speed", Direction.DOWN),
            "make the temperature a little warmer" to Decision.Claim(temperature, "temperature", Direction.UP),
            "make the ac cooler" to Decision.Claim(temperature, "temperature", Direction.DOWN),
            // Roman Urdu
            "awaz thori kam kar do" to Decision.Claim(volume, "level", Direction.DOWN),
            "awaz tez kar do" to Decision.Claim(volume, "level", Direction.UP),
            "pankha tez kar do" to Decision.Claim(fan, "speed", Direction.UP),
            "fan ki speed kam kar do" to Decision.Claim(fan, "speed", Direction.DOWN),
            "AC thoda thanda karo" to Decision.Claim(temperature, "temperature", Direction.DOWN),
            "temperature zara barha do" to Decision.Claim(temperature, "temperature", Direction.UP),
            // Urdu script
            "ٹمپریچر تھوڑا بڑھا دو" to Decision.Claim(temperature, "temperature", Direction.UP),
            "درجہ حرارت کم کر دیں" to Decision.Claim(temperature, "temperature", Direction.DOWN),
            "اے سی ٹھنڈا کر دو" to Decision.Claim(temperature, "temperature", Direction.DOWN),
            "آواز ہلکی کر دیں" to Decision.Claim(volume, "level", Direction.DOWN),
            "پنکھا تیز کر دو" to Decision.Claim(fan, "speed", Direction.UP),
            "پنکھے کی رفتار کم کر دیں" to Decision.Claim(fan, "speed", Direction.DOWN),
        )
        for ((said, claim) in expected) assertEquals(claim, decide(said), said)
    }

    @Test
    fun `a strong word asks for the number instead of guessing a bigger step (owner, 2026-12-21)`() {
        for ((said, tool) in listOf(
            "volume bohat kam kar do" to volume,
            "make the music much louder" to volume,
            "pankha bohat tez kar do" to fan,
            "آواز بہت کم کر دو" to volume,
            "AC kafi thanda karo" to temperature,
        )) {
            assertEquals(Decision.AskForNumber(tool), decide(said), said)
        }
        // A strong word with nothing else claimable is still not this parser's.
        assertEquals(DeclineReason.NO_DEVICE, reason("bohat thanda karo"))
    }

    @Test
    fun `a number, a sign or a question is not a relative command`() {
        for (said in listOf("volume 30 kar do", "volume 5 kam kar do", "fan 3 tez", "آواز 20 کم کر دو", "increase the volume by 5")) {
            assertTrue(reason(said) == DeclineReason.HAS_NUMBER || reason(said) == DeclineReason.UNKNOWN_WORD, said)
        }
        assertEquals(DeclineReason.HAS_NUMBER, reason("volume 5 kam kar do"))
        for (said in listOf("awaz kam?", "kya fan tez hai؟", "volume +", "volume -", "fan ±")) {
            assertEquals(DeclineReason.QUESTION_OR_SIGN, reason(said), said)
        }
    }

    @Test
    fun `negations, delays, zones and unknown words decline`() {
        for (said in listOf(
            "yaar awaz kam mat karo", "bhai fan tez hai", "gaari ka temperature kam hai", "yaar awaz kam",
            "awaz kam mat karo", "don't turn the volume up", "آواز کم نہ کرو", "fan tez nahi karna",
            "fan baad mein tez karna", "driver side temperature kam karo", "is the fan faster",
            "volume kam karo aur fan tez karo", "kya aap volume kam kar sakte hain",
        )) {
            assertTrue(decide(said) is Decision.Decline, said)
        }
        assertEquals(DeclineReason.UNKNOWN_WORD, reason("awaz kam mat karo"))
    }

    @Test
    fun `every other decline reason has a row`() {
        assertEquals(DeclineReason.NO_DIRECTION, reason("volume kar do"))
        assertEquals(DeclineReason.NO_DEVICE, reason("make it warmer"))
        assertEquals(DeclineReason.NO_DEVICE, reason("thoda thanda kar do"))
        assertEquals(DeclineReason.TWO_DEVICES, reason("fan volume up"))
        assertEquals(DeclineReason.TWO_DEVICES, reason("fan volume kam kar do"))
        assertEquals(DeclineReason.CONFLICTING_DIRECTIONS, reason("volume up down"))
        assertEquals(DeclineReason.CONFLICTING_DIRECTIONS, reason("awaz kam zyada kar do"))
        // "AC tez" / "AC kam": the fan or the temperature? Not decided by rules.
        assertEquals(DeclineReason.AMBIGUOUS_TARGET, reason("AC tez kar do"))
        assertEquals(DeclineReason.AMBIGUOUS_TARGET, reason("اے سی کم کر دو"))
        assertEquals(DeclineReason.DIRECTION_DOES_NOT_FIT, reason("fan garam kar do"))
        assertEquals(DeclineReason.DIRECTION_DOES_NOT_FIT, reason("volume thanda kar do"))
        assertEquals(DeclineReason.DIRECTION_DOES_NOT_FIT, reason("fan halka kar do"))
        assertEquals(DeclineReason.DIRECTION_DOES_NOT_FIT, reason("temperature tez kar do"))
    }

    @Test
    fun `an Urdu direction word with no verb may describe the car, so it is not a command`() {
        // "AC thanda" can be "the AC is cold": a complaint asking for the OPPOSITE step.
        for (said in listOf("AC thanda", "awaz tez", "pankha tez", "volume kam", "اے سی ٹھنڈا", "آواز تیز")) {
            assertEquals(DeclineReason.NO_VERB, reason(said), said)
        }
        // English directions are directions by form.
        assertEquals(Decision.Claim(volume, "level", Direction.UP), decide("volume up"))
        assertEquals(Decision.Claim(fan, "speed", Direction.DOWN), decide("fan slower"))
        // A direction verb is its own verb.
        assertEquals(Decision.Claim(volume, "level", Direction.UP), decide("awaz barhao"))
    }

    @Test
    fun `do is the verb only after kar or a direction verb, elsewhere it may be the number two`() {
        assertEquals(DeclineReason.POSSIBLE_NUMBER, reason("volume do kam kar do"))
        assertEquals(DeclineReason.POSSIBLE_NUMBER, reason("آواز دو کم کر دو"))
        assertEquals(DeclineReason.POSSIBLE_NUMBER, reason("do volume kam"))
        assertEquals(Decision.Claim(volume, "level", Direction.UP), decide("volume barha do"))
        assertEquals(Decision.Claim(volume, "level", Direction.DOWN), decide("آواز کم کر دو"))
    }

    @Test
    fun `table guard - no question word, negation, modal, zone or number word is on the tables`() {
        val tables = RelativeCommandParser.TABLE_WORDS
        val questionWords = CommandTurnProcessor.QUESTION_WORDS.filter { it in tables }
        assertTrue(questionWords.isEmpty(), "question words on the tables: $questionWords")
        val negations = listOf("not", "dont", "don", "no", "mat", "nahi", "na", "نہ", "نہیں", "مت")
        assertTrue(negations.none { it in tables }, "negations on the tables")
        val modals = listOf("can", "could", "would", "sakte", "sakti", "sakta", "سکتے", "سکتی", "سکتا")
        assertTrue(modals.none { it in tables }, "modals on the tables")
        val zones = listOf("driver", "passenger", "left", "right", "front", "rear", "back", "seat")
        assertTrue(zones.none { it in tables }, "zones on the tables")
        // Delays, conditions, joiners, and number words other than the guarded "do" / "دو".
        val others = listOf("baad", "later", "agar", "if", "aur", "and", "ya", "or", "by", "ek", "aik", "ایک", "one", "two", "teen", "تین", "keep", "rakho", "رکھو")
        assertTrue(others.none { it in tables }, "delays, joiners or number words on the tables: ${others.filter { it in tables }}")
    }

    @Test
    fun `a sentence the absolute parser claims is never claimed here`() {
        val absolute = CommandPatternParser()
        for (said in listOf("fan 3", "volume 30 kar do", "AC band kar do", "temperature 22", "آواز 40 کر دیں")) {
            val normalized = normalizer.normalize(said).text
            assertTrue(absolute.decide(normalized) is CommandPatternParser.Decision.Claim, said)
            assertTrue(parser.decide(normalized) is Decision.Decline, said)
        }
    }
}
