package com.aurocopilot.agent.command

/**
 * ACR-R1 (accepted by the owner 2026-12-21): the deterministic parser for RELATIVE comfort commands — "awaz thori
 * kam kar do", "make the music louder", "pankha tez kar do", "ٹمپریچر تھوڑا بڑھا دو", "AC thoda thanda karo". It reads
 * the NORMALIZED utterance and either CLAIMS it — one numeric write and a direction, UP or DOWN — asks for the number,
 * or DECLINES it.
 *
 * It decides no value. The caller ([RelativeCommandLeg]) takes the device's current value from the vehicle and moves it
 * by one step; the catalog tools take only an absolute value, and a model that cannot see the current one can only
 * guess (CI run 50830966815: "awaz thori kam kar do" became volume 50 on the base Granite).
 *
 * ## Precision over recall, as [CommandPatternParser]
 *
 * It claims only when EVERY word is on its closed tables: one device, direction words that agree and fit that device,
 * and softeners or fillers. Anything else declines: a number (that is the absolute parser's, or a relative amount such
 * as "volume 5 kam" that this ACR does not take), a negation, a question, a delay, a zone, a second device, a word
 * never seen. A decline costs the driver a question; a wrong claim could move the car.
 *
 * Two readings this parser refuses on purpose:
 *  - a Roman-Urdu or Urdu direction word with NO verb ("AC thanda", "awaz tez"): spoken alone it can describe the car
 *    ("the AC is cold", "it is loud"), a complaint that asks for the opposite step. English "up" / "louder" are
 *    directions by form and need no verb;
 *  - "do" / "دو" anywhere but right after "kar" / "کر" or a direction verb: it is also the number two
 *    ("volume do kam kar do"), and a relative amount is out of scope.
 */
class RelativeCommandParser {

    /** UP raises the value, DOWN lowers it. */
    enum class Direction { UP, DOWN }

    /** The parser's answer for one utterance. */
    sealed interface Decision {
        /** One catalog numeric write ([tool], its [argument]), moved one step in [direction] from the current value. */
        data class Claim(val tool: String, val argument: String, val direction: Direction) : Decision

        /**
         * A relative command with no fixed size ("volume bohat kam kar do", "much louder"): the owner chose to ask for
         * the number (2026-12-21), never to guess a bigger step and never to hand it to the model.
         */
        data class AskForNumber(val tool: String) : Decision

        /** Not this parser's: the rest of the turn decides. */
        data class Decline(val reason: DeclineReason) : Decision
    }

    /** Why a turn was declined. Closed, so tests and reports can count each. */
    enum class DeclineReason {
        /** A word outside the closed tables (negation, question word, delay, zone, unknown …). */
        UNKNOWN_WORD,
        /** No direction word: not a relative command. */
        NO_DIRECTION,
        /** Direction words that disagree ("up … kam"). */
        CONFLICTING_DIRECTIONS,
        /** No device word ("make it warmer": stays a clarification, calibration `ru-c-01`). */
        NO_DEVICE,
        /** Two different devices. */
        TWO_DEVICES,
        /** A digit: an absolute command, or a relative amount this ACR does not take. */
        HAS_NUMBER,
        /** "do" / "دو" not in its verb place: it may be the number two. */
        POSSIBLE_NUMBER,
        /** A "?" / "؟", or a sign. */
        QUESTION_OR_SIGN,
        /** The words do not settle which setting moves ("AC tez karo": the fan or the temperature?). */
        AMBIGUOUS_TARGET,
        /** A direction word that does not fit the device ("fan garam karo", "volume thanda"). */
        DIRECTION_DOES_NOT_FIT,
        /** A Roman-Urdu or Urdu direction word with no verb: it may describe the car rather than ask for a change. */
        NO_VERB,
    }

    private enum class Device { FAN, TEMPERATURE, VOLUME, CLIMATE }

    /** Decides [normalized] (the TextNormalizer output). Never throws. */
    fun decide(normalized: String): Decision {
        if (normalized.any { it in QUESTION_OR_SIGN_CHARS }) return Decision.Decline(DeclineReason.QUESTION_OR_SIGN)
        if (normalized.any { it.isDigit() }) return Decision.Decline(DeclineReason.HAS_NUMBER)
        val tokens = CommandPatternParser.tokenize(normalized)
        val devices = LinkedHashSet<Device>()
        val directionWords = ArrayList<String>()
        var strong = false
        var verb = false
        for ((i, token) in tokens.withIndex()) {
            when {
                token in DEVICES -> devices += DEVICES.getValue(token)
                token in DIRECTION_WORDS -> {
                    directionWords += token
                    if (token in VERB_DIRECTIONS) verb = true
                }
                token in TWO_WORDS -> {
                    val before = tokens.getOrNull(i - 1)
                    if (before == null || (before !in VERBS && before !in VERB_DIRECTIONS)) {
                        return Decision.Decline(DeclineReason.POSSIBLE_NUMBER)
                    }
                }
                token in VERBS -> verb = true
                token in STRONG_WORDS -> strong = true
                token in SOFTENERS || token in FILLERS -> Unit
                else -> return Decision.Decline(DeclineReason.UNKNOWN_WORD)
            }
        }
        if (directionWords.isEmpty()) return Decision.Decline(DeclineReason.NO_DIRECTION)
        // "AC temperature" names one setting: the climate's temperature.
        if (Device.TEMPERATURE in devices) devices.remove(Device.CLIMATE)
        val device = when (devices.size) {
            0 -> return Decision.Decline(DeclineReason.NO_DEVICE)
            1 -> devices.single()
            else -> return Decision.Decline(DeclineReason.TWO_DEVICES)
        }
        // The AC alone is the temperature only through a temperature word ("AC thanda karo"); "AC tez karo" or
        // "AC kam karo" could be the fan or the temperature.
        if (device == Device.CLIMATE && directionWords.any { it !in TEMPERATURE_DIRECTIONS }) {
            return Decision.Decline(DeclineReason.AMBIGUOUS_TARGET)
        }
        val table = when (device) {
            Device.TEMPERATURE, Device.CLIMATE -> GENERIC + TEMPERATURE_DIRECTIONS
            Device.FAN -> GENERIC + FAN_DIRECTIONS
            Device.VOLUME -> GENERIC + VOLUME_DIRECTIONS
        }
        val directions = directionWords.map { table[it] ?: return Decision.Decline(DeclineReason.DIRECTION_DOES_NOT_FIT) }.toSet()
        val direction = directions.singleOrNull() ?: return Decision.Decline(DeclineReason.CONFLICTING_DIRECTIONS)
        if (!verb && directionWords.any { it !in VERBLESS_DIRECTIONS }) return Decision.Decline(DeclineReason.NO_VERB)
        val (tool, argument) = when (device) {
            Device.TEMPERATURE, Device.CLIMATE -> CommandPatternParser.SET_TEMPERATURE to "temperature"
            Device.FAN -> CommandPatternParser.SET_FAN to "speed"
            Device.VOLUME -> CommandPatternParser.SET_VOLUME to "level"
        }
        if (strong) return Decision.AskForNumber(tool)
        return Decision.Claim(tool, argument, direction)
    }

    companion object {
        /** A question mark or a sign: "awaz kam?" is a question, "volume -" a relative amount. */
        private val QUESTION_OR_SIGN_CHARS = setOf('?', '؟', '？', '+', '-', '−', '–', '—', '±')

        /** Every word the parser accepts, for the table-guard tests. Not native-reviewed (ACR-R1 Risk). */
        internal val TABLE_WORDS: Set<String>
            get() = DEVICES.keys + DIRECTION_WORDS + VERBS + TWO_WORDS + STRONG_WORDS + SOFTENERS + FILLERS

        /** Joined device names ("درجہ حرارت", "اے سی", "fan speed") come from [CommandPatternParser.tokenize]. */
        private val DEVICES: Map<String, Device> = buildMap {
            listOf("fan", "blower", "pankha", "pankhe", "pankhay", "پنکھا", "پنکھے", "فین").forEach { put(it, Device.FAN) }
            // "temperature" is also what tokenize() makes of "درجہ حرارت".
            listOf("temperature", "temp", "temprature", "ٹمپریچر", "تمپریچر", "تمپریٹر", "ٹیمپریٹر").forEach {
                put(it, Device.TEMPERATURE)
            }
            listOf("volume", "awaz", "awaaz", "aawaz", "آواز", "والیوم", "music", "sound", "audio").forEach {
                put(it, Device.VOLUME)
            }
            // "ac" is also what tokenize() makes of "اے سی".
            listOf("ac", "climate", "کلائمیٹ").forEach { put(it, Device.CLIMATE) }
        }

        /** Directions that fit every numeric setting: "volume up", "fan barha do", "ٹمپریچر کم کر دو". */
        private val GENERIC: Map<String, Direction> = buildMap {
            listOf(
                "up", "increase", "raise", "higher", "more",
                "barha", "barhao", "barhaein", "badha", "badhao", "badhaein", "zyada", "ziada", "ziyada",
                "بڑھا", "بڑھاؤ", "بڑھائیں", "بڑھادو", "زیادہ", "اپ",
            ).forEach { put(it, Direction.UP) }
            listOf(
                "down", "decrease", "reduce", "lower", "less",
                "kam", "ghata", "ghatao", "ghataein", "کم", "گھٹا", "گھٹاؤ", "گھٹائیں",
            ).forEach { put(it, Direction.DOWN) }
        }

        /** The temperature's own directions; with the AC alone they name the temperature. */
        private val TEMPERATURE_DIRECTIONS: Map<String, Direction> = buildMap {
            listOf("warmer", "hotter", "garam", "گرم").forEach { put(it, Direction.UP) }
            listOf("cooler", "colder", "thanda", "thandi", "ٹھنڈا", "ٹھنڈی").forEach { put(it, Direction.DOWN) }
        }

        /** The fan's own directions. */
        private val FAN_DIRECTIONS: Map<String, Direction> = buildMap {
            listOf("faster", "tez", "tezz", "تیز").forEach { put(it, Direction.UP) }
            listOf("slower", "ahista", "aahista", "dheere", "آہستہ", "دھیرے").forEach { put(it, Direction.DOWN) }
        }

        /** The volume's own directions. */
        private val VOLUME_DIRECTIONS: Map<String, Direction> = buildMap {
            listOf("louder", "tez", "tezz", "oonchi", "unchi", "تیز", "اونچی").forEach { put(it, Direction.UP) }
            listOf(
                "quieter", "softer", "dheema", "dheemi", "halka", "halki", "halke", "ahista", "aahista",
                "دھیما", "دھیمی", "ہلکا", "ہلکی", "ہلکے", "آہستہ",
            ).forEach { put(it, Direction.DOWN) }
        }

        private val DIRECTION_WORDS: Set<String> =
            GENERIC.keys + TEMPERATURE_DIRECTIONS.keys + FAN_DIRECTIONS.keys + VOLUME_DIRECTIONS.keys

        /** English directions (and the loan "اپ"): a direction by form, so no verb is needed ("volume up"). */
        private val VERBLESS_DIRECTIONS: Set<String> = setOf(
            "up", "down", "increase", "raise", "higher", "more", "decrease", "reduce", "lower", "less",
            "warmer", "hotter", "cooler", "colder", "faster", "slower", "louder", "quieter", "softer", "اپ",
        )

        /** Direction words that are verbs themselves ("barhao", "بڑھا دو"). */
        private val VERB_DIRECTIONS: Set<String> = setOf(
            "barha", "barhao", "barhaein", "badha", "badhao", "badhaein", "ghata", "ghatao", "ghataein",
            "بڑھا", "بڑھاؤ", "بڑھائیں", "بڑھادو", "گھٹا", "گھٹاؤ", "گھٹائیں",
        )

        /** "do it": the verb a Roman-Urdu or Urdu direction word needs. */
        private val VERBS: Set<String> = setOf(
            "kar", "karo", "kardo", "kardein", "karein", "karen", "kijiye", "kariye", "karna", "make", "turn",
            "کر", "کرو", "کریں", "کردو", "کردیں", "کردے", "کیجیے", "کیجئے",
        )

        /** "do" / "دو": the verb after "kar", and also the number two (see the class KDoc). */
        private val TWO_WORDS: Set<String> = setOf("do", "دو")

        /** "a little", "thora sa", "ذرا": the step stays one step. */
        private val SOFTENERS: Set<String> = setOf(
            "a", "bit", "little", "slightly", "please", "plz", "pls",
            "thora", "thori", "thoda", "thodi", "thore", "zara", "sa", "si",
            "تھوڑا", "تھوڑی", "تھوڑے", "ذرا", "سا", "سی", "پلیز",
        )

        /** Articles and particles that say nothing about the step. */
        private val FILLERS: Set<String> = setOf(
            "the", "it", "my", "speed", "level", "dein", "dain", "de", "dijiye", "ki", "ka", "ke", "ko",
            "meri", "mera", "raftar", "raftaar", "دیں", "دے", "دیجیے", "کی", "کا", "کے", "کو", "میری", "میرا", "رفتار",
        ) + CommandPatternParser.COURTESY + setOf("dena", "دینا")

        /** No fixed size: the owner chose a question for the number (2026-12-21). */
        private val STRONG_WORDS: Set<String> = setOf(
            "bohat", "bahut", "bohot", "boht", "buhat", "kaafi", "kafi", "much", "lot", "very", "بہت", "کافی",
        )
    }
}
