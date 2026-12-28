package com.aurocopilot.agent.command

import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.EntityValue
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID

/**
 * ACR-F1 (ADR-124): the deterministic parser for the closed set of single-value comfort commands —
 * "پنکھے کی رفتار 3 کر دے", "fan speed 4 kar do", "temperature 22 pe set kar do", "آواز 40 کر دیں",
 * "AC band kar do". It reads the NORMALIZED utterance (TextNormalizer v5: number words are digits,
 * "فن سپیٹ" is "fan speed") and either CLAIMS it — one catalog write and the one value the words
 * carry — or DECLINES it, with the reason.
 *
 * ## Precision over recall, by construction
 *
 * It claims only when EVERY word is on its closed tables (devices, on/off words, numbers, and closed
 * fillers such as "set", "kar do", "کی", "pe"). Any other word — a question word, a negation, a
 * relative verb ("barha", "تیز", "up"), a zone, an unsupported device ("lights", "کھڑکی"), a word it
 * has simply never seen — declines. A decline costs latency; a wrong claim could cost a wrong action.
 * There is no "partial" understanding: the closed vocabulary is the safety property.
 *
 * ## What it is not
 *
 * Not an authority. A claim becomes an [Intent] through [intentFor], which the frozen chain still
 * validates (L5 ranges, ADR-093/125/126 write grounding), policy-checks, confirms when spoken (ADR-112) and
 * verifies. ADR-124 measured it in shadow mode; ADR-127 binds it in `CommandTurnProcessor`, before the model.
 */
class CommandPatternParser(
    private val ids: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    /** The parser's answer for one utterance. */
    sealed interface Decision {
        /** One catalog write ([tool]) with its single argument ([argument] = [value]). */
        data class Claim(val tool: String, val argument: String, val value: Value) : Decision

        /** Not this parser's: the model path decides. */
        data class Decline(val reason: DeclineReason) : Decision
    }

    /** Why a turn was declined. Closed, so reports can count each. */
    enum class DeclineReason {
        /** A word outside the closed tables (question, negation, relative verb, zone, unknown …). */
        UNKNOWN_WORD,
        /** No device word. */
        NO_DEVICE,
        /** Two different devices ("fan 3 aur temperature 22"). */
        TWO_DEVICES,
        /** A device but no value and no on/off word. */
        NO_VALUE,
        /** More than one number. */
        TWO_VALUES,
        /** A number and an on/off word together. */
        VALUE_AND_SWITCH,
        /** More than one on/off word. */
        TWO_SWITCHES,
        /** A fractional value for a tool that takes a whole step (fan, volume). */
        NOT_A_WHOLE_NUMBER,
        /** A device and a value or switch that make no catalog write (e.g. "fan off", "volume on"). */
        NO_SUCH_COMMAND,
        /** A "?" / "؟": a question, whatever its words (guardian 3A). */
        QUESTION,
        /** A "+" / "-" sign: a relative change, not a value (guardian 3B). */
        RELATIVE_SIGN,
        /** The words do not settle which device ("AC ki speed 3", "AC 3"; guardian 3D). */
        AMBIGUOUS_TARGET,
        /** A symbol that could change the value and that the tokenizer would drop ("fan .5", "volume *2"). */
        UNKNOWN_SYMBOL,
        /** "do" / "دو" where it can be the number two ("fan do 3" is "two or three"). */
        POSSIBLE_SECOND_NUMBER,
        /** A clause still to come, or "with" ("AC band kar ke", "fan ke 7"). */
        UNFINISHED_SENTENCE,
    }

    private enum class Device { FAN, TEMPERATURE, VOLUME, CLIMATE }

    /** Decides [normalized] (the TextNormalizer output, as the turn spine sees it). Never throws. */
    fun decide(normalized: String): Decision {
        // Guardian 3A/3B (ADR-124 audit): the punctuation the tokenizer drops can carry meaning. A
        // "?" / "؟" makes it a question ("AC band?"); a sign makes the value relative ("volume +10",
        // "fan -1"). Both are refused before any word is read.
        if (normalized.any { it in QUESTION_MARKS }) return Decision.Decline(DeclineReason.QUESTION)
        // ADR-127 (guardian B2): a typed claim executes at once, so what the tokenizer would throw away may
        // not change the value. "fan .5" reads as 5 once its dot is gone, and "volume *2" as 2. Read with the
        // invisible characters already gone, as the tokenizer will read it: "fan .<ZWSP>5" is "fan .5".
        val visible = normalized.replace(INVISIBLE, "")
        if (SIGNED.containsMatchIn(visible)) return Decision.Decline(DeclineReason.RELATIVE_SIGN)
        if (GLUED_PUNCTUATION.containsMatchIn(visible) || visible.any(::isUnknownSymbol)) {
            return Decision.Decline(DeclineReason.UNKNOWN_SYMBOL)
        }
        // "fan 3, do" may be a correction to two; the comma that says so would be dropped.
        if (NUMBER_THEN_DO.containsMatchIn(visible)) return Decision.Decline(DeclineReason.POSSIBLE_SECOND_NUMBER)
        val tokens = tokenize(normalized)
        val devices = LinkedHashSet<Device>()
        val numbers = ArrayList<Double>()
        val switches = ArrayList<Boolean>()
        var speedWord = false
        var levelWord = false
        var holdWord = false
        for ((i, token) in tokens.withIndex()) {
            DEVICES[token]?.let { devices += it; continue }
            SWITCHES[token]?.let { switches += it; continue }
            if (NUMBER.matches(token)) {
                // ASCII digits only (the normalizer folds Urdu and Arabic-Indic ones), so the
                // conversion cannot fail; toDoubleOrNull keeps "never throws" true regardless.
                numbers += token.toDoubleOrNull() ?: return Decision.Decline(DeclineReason.UNKNOWN_WORD)
                continue
            }
            // Guardian 3C: "سیٹ" is "seat" as often as "set". Only the verb "سیٹ کر …" is the filler.
            if (token == SET_UR) {
                if (tokens.getOrNull(i + 1) in KAR_FORMS) continue
                return Decision.Decline(DeclineReason.UNKNOWN_WORD)
            }
            val next = tokens.getOrNull(i + 1)
            val nextIsNumber = next != null && NUMBER.matches(next)
            val previous = tokens.getOrNull(i - 1)
            // ADR-127 (guardian B2): "do" / "دو" is both "give" and "two". After a value or a verb it is the
            // verb ("kar do", "والیوم 15 دو"). Opening the sentence, after a device or before a number
            // it may be the number: "fan do teen" is "two or three", and "fan do, teen" a correction.
            if (token in DO_WORDS && (nextIsNumber || previous == null || previous in DEVICES)) {
                return Decision.Decline(DeclineReason.POSSIBLE_SECOND_NUMBER)
            }
            // "AC band kar ke" has a clause still coming; "fan ke saat" is "with the fan".
            if (token in KE_WORDS && (nextIsNumber || previous in KAR_WORDS || previous in SWITCHES)) {
                return Decision.Decline(DeclineReason.UNFINISHED_SENTENCE)
            }
            if (token in SPEED_WORDS) speedWord = true
            if (token in LEVEL_WORDS) levelWord = true
            if (token in HOLD_WORDS) holdWord = true
            if (token in FILLERS) continue
            return Decision.Decline(DeclineReason.UNKNOWN_WORD)
        }
        if (holdWord && numbers.isEmpty()) return Decision.Decline(DeclineReason.UNKNOWN_WORD)
        // "AC temperature 22" names one thing: the climate's temperature.
        if (Device.TEMPERATURE in devices) devices.remove(Device.CLIMATE)
        // Guardian 3D: a speed word belongs to the fan, a level word to the fan or the volume. "AC ki
        // speed 3" / "AC level 2" mean the blower, so the climate and the temperature decline them
        // rather than read the number as degrees.
        val target = devices.singleOrNull()
        if (speedWord && target != null && target != Device.FAN) return Decision.Decline(DeclineReason.AMBIGUOUS_TARGET)
        if (levelWord && (target == Device.TEMPERATURE || target == Device.CLIMATE)) {
            return Decision.Decline(DeclineReason.AMBIGUOUS_TARGET)
        }
        val device = when (devices.size) {
            0 -> return Decision.Decline(DeclineReason.NO_DEVICE)
            1 -> devices.single()
            else -> return Decision.Decline(DeclineReason.TWO_DEVICES)
        }
        if (numbers.size > 1) return Decision.Decline(DeclineReason.TWO_VALUES)
        if (switches.size > 1) return Decision.Decline(DeclineReason.TWO_SWITCHES)
        if (numbers.isNotEmpty() && switches.isNotEmpty()) return Decision.Decline(DeclineReason.VALUE_AND_SWITCH)

        numbers.singleOrNull()?.let { n ->
            return when (device) {
                Device.TEMPERATURE -> Decision.Claim(SET_TEMPERATURE, "temperature", Value.NumberValue(n))
                // The Phase 0.2 worked example "AC 22 pe kar do" is a temperature request — but only a
                // number that IS a cabin temperature (16–30, the catalog range); "AC 3" may be the fan.
                Device.CLIMATE -> if (n in AC_TEMPERATURE_RANGE) {
                    Decision.Claim(SET_TEMPERATURE, "temperature", Value.NumberValue(n))
                } else {
                    Decision.Decline(DeclineReason.AMBIGUOUS_TARGET)
                }
                Device.FAN -> whole(n)?.let { Decision.Claim(SET_FAN, "speed", Value.NumberValue(it)) }
                    ?: Decision.Decline(DeclineReason.NOT_A_WHOLE_NUMBER)
                Device.VOLUME -> whole(n)?.let { Decision.Claim(SET_VOLUME, "level", Value.NumberValue(it)) }
                    ?: Decision.Decline(DeclineReason.NOT_A_WHOLE_NUMBER)
            }
        }
        switches.singleOrNull()?.let { on ->
            // Only the climate has a power write; "fan off" / "volume on" are not catalog commands.
            return if (device == Device.CLIMATE) {
                Decision.Claim(SET_POWER, "power", Value.BooleanValue(on))
            } else {
                Decision.Decline(DeclineReason.NO_SUCH_COMMAND)
            }
        }
        return Decision.Decline(DeclineReason.NO_VALUE)
    }

    private fun whole(n: Double): Double? = if (n == Math.floor(n)) n else null

    /**
     * ADR-127 (guardian B1): the register of a claimed command when the caller supplied none, read from what
     * the driver WROTE. The normalizer has already erased the evidence: "فین سپیڈ تین" and "fan teen" both
     * reach this parser as digits and English words. Urdu script first, then a Roman-Urdu word on this
     * parser's tables or the normalizer's Roman number table. The analytics and knowledge legs' marker list is
     * all question words, which this parser declines. "fan 3", "AC 22" and "fan three" are English.
     */
    fun registerOf(utterance: String): Language = when {
        utterance.any { it in '\u0600'..'\u06FF' } -> Language.UR_SCRIPT
        tokenize(utterance).any { it in ROMAN_UR_WORDS || it in TextNormalizer.ROMAN_UR_NUMBERS } -> Language.ROMAN_UR
        else -> Language.EN
    }

    /**
     * ADR-127: a claim as the proposal the frozen chain takes, the same shape `SlmOutputDecoder` builds.
     * It enters as [IntentState.PARSED], as a decoded intent does, so a refusal takes the same route.
     * [normalized] is what the model path carries in `rawUtterance`: the write-grounding gate reads that text,
     * and "تین" is a digit only after normalization. The turn's id comes from the caller; the proposal gets
     * its own `userRequestId`, as a decoded one does. [RULE_CONFIDENCE] is not a probability: see it.
     */
    fun intentFor(claim: Decision.Claim, normalized: String, turnId: UUID, language: Language): Intent =
        Intent(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            intentId = ids(),
            turnId = turnId,
            userRequestId = ids(),
            intent = claim.tool,
            target = if (claim.tool == SET_VOLUME) "AUDIO" else "HVAC",
            entities = mapOf(
                claim.argument to when (val v = claim.value) {
                    is Value.NumberValue -> EntityValue.NumberValue(v.v)
                    is Value.BooleanValue -> EntityValue.BooleanValue(v.v)
                    is Value.StringValue -> EntityValue.StringValue(v.v)
                    Value.NullValue -> error("a claim always carries a value")
                },
            ),
            arguments = mapOf(claim.argument to claim.value),
            contextRequirements = emptyList(),
            requestedTool = claim.tool,
            confidence = RULE_CONFIDENCE,
            ambiguityState = AmbiguityState.RESOLVED,
            responseMode = ResponseMode.CONFIRM_RESULT,
            rawUtterance = normalized,
            language = language,
            state = IntentState.PARSED,
            timestamp = clock(),
        )

    companion object {
        const val SET_TEMPERATURE = "set_hvac_temperature"
        const val SET_FAN = "set_fan_speed"
        const val SET_VOLUME = "set_audio_volume"
        const val SET_POWER = "set_hvac_power"

        /**
         * ADR-127: fills `Intent.confidence`, which the spec documents as "model self-reported". A rule match
         * is NOT a probability and no model reported it. Nothing reads this field to decide anything (policy
         * and validation never consult it: `IntentValidatorTest`, "model confidence is never consulted").
         * ACR-S1's lesson applies: it is named so it cannot pass for a measurement.
         */
        const val RULE_CONFIDENCE: Float = 1.0f

        /** ASCII digits only — `\d` is Unicode-aware on Android's regex engine (guardian 3E). */
        private val NUMBER = Regex("""[0-9]+(\.[0-9]+)?""")

        private val QUESTION_MARKS = setOf('?', '؟', '？')

        private val INVISIBLE = Regex("""[\p{M}\p{Cf}]""")

        /**
         * Punctuation glued to the front of a number, which the tokenizer would drop: "fan .5" and "fan ,5" could
         * be decimals. Straight after a word, only a dot could: "fan:3" and "AC,22" are plain typing.
         */
        private val GLUED_PUNCTUATION = Regex("""(?<![\p{L}0-9])[,،؛:;!][0-9]|(?<![0-9])[.۔][0-9]""")

        /** A number, sentence punctuation, then "do" / "دو": "fan 3, do" may mean two. "volume 15 do" does not. */
        private val NUMBER_THEN_DO = Regex("""[0-9][\s.,،۔؛:;!]*[.,،۔؛:;!][\s.,،۔؛:;!]*(?:do|دو)(?![\p{L}0-9])""", RegexOption.IGNORE_CASE)

        /**
         * ADR-127: everything but letters, digits, spaces and sentence punctuation. Closed the other way
         * round from the old tokenizer, so a symbol nobody listed ("*", "/", ">", "%", "±", "°") declines.
         */
        private fun isUnknownSymbol(c: Char): Boolean =
            !(c.isLetterOrDigit() || c.isWhitespace() || Character.getType(c).toByte() in UNMARKED_TYPES || c in SENTENCE_PUNCTUATION)

        private val UNMARKED_TYPES: Set<Byte> = setOf(
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT,
        )
        private val SENTENCE_PUNCTUATION = setOf('.', ',', '!', ';', ':', '\'', '"', '’', '،', '۔', '؛')

        private val DO_WORDS = setOf("do", "دو")
        private val KE_WORDS = setOf("ke", "کے")
        private val KAR_WORDS = setOf("kar", "کر")

        /** ADR-127: the Roman-Urdu words on these tables, which say the driver is writing Roman Urdu. */
        private val ROMAN_UR_WORDS = setOf(
            "pankha", "pankhe", "pankhay", "awaz", "awaaz", "chala", "chalao", "band", "kar", "karo", "kardo", "do",
            "dein", "dain", "de", "dijiye", "kijiye", "ki", "ka", "ke", "ko", "pe", "par", "meri", "mera",
            "raftar", "raftaar", "degri",
            "yaar", "yar", "bhai", "zara", "ab", "gaari", "gari", "rakh", "rakho", "rakhein", "dena",
        )

        /** A sign attached to a number, before or after it: "+10", "-1", "− 2", "–1", "10+". */
        private val SIGNED = Regex("""[+\-−–—]\s*[0-9]|[0-9]\s*[+\-−–—]""")

        /** "AC" + a bare number is a temperature only inside the catalog's cabin range. */
        private val AC_TEMPERATURE_RANGE = 16.0..30.0

        private const val SET_UR = "سیٹ"
        private val KAR_FORMS = setOf("کر", "کرو", "کریں", "کردو", "کردیں", "کردے")
        private val SPEED_WORDS = setOf("speed", "raftar", "raftaar", "رفتار", "اسپیڈ", "سپیڈ")
        private val LEVEL_WORDS = setOf("level")

        /**
         * Lower-cased words, with multi-word device names joined first, punctuation and Urdu
         * diacritics dropped. A decimal point between digits is kept ("22.5"); any other "." is
         * punctuation (the recognizer ends sentences with it).
         */
        internal fun tokenize(normalized: String): List<String> {
            var text = " " + normalized.lowercase()
                .replace(Regex("""[\p{M}\p{Cf}]"""), "")
                .replace(Regex("""(?<!\d)\.|\.(?!\d)"""), " ")
                .replace(Regex("""[^\p{L}\p{N}.\s]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim() + " "
            for ((phrase, joined) in PHRASES) text = text.replace(" $phrase ", " $joined ")
            return text.trim().split(' ').filter { it.isNotEmpty() }
        }

        /** Every word the parser accepts, for the table-guard tests (ACR-F1 Risk: coverage drift). */
        internal val TABLE_WORDS: Set<String>
            get() = DEVICES.keys + SWITCHES.keys + FILLERS + setOf(SET_UR) +
                PHRASES.flatMap { (phrase, _) -> phrase.split(' ') }

        /** Multi-word device names → one token (matched as whole, space-delimited phrases). */
        private val PHRASES: List<Pair<String, String>> = listOf(
            "fan speed" to "fan",
            "درجہ حرارت" to "temperature",
            "اے سی" to "ac",
        )

        private val DEVICES: Map<String, Device> = buildMap {
            listOf("fan", "pankha", "pankhe", "pankhay", "پنکھا", "پنکھے", "فین").forEach { put(it, Device.FAN) }
            listOf(
                "temperature", "temp", "temprature",
                // The dictionary spelling, then the spellings whisper wrote (ADR-121: CI 41183407302;
                // ur-cmd-temp clean and 15 dB, CI 41186831297). Unattested variants are not listed.
                "ٹمپریچر", "تمپریچر", "تمپریٹر", "ٹیمپریٹر",
            ).forEach { put(it, Device.TEMPERATURE) }
            listOf("volume", "awaz", "awaaz", "آواز", "والیوم").forEach { put(it, Device.VOLUME) }
            listOf("ac", "climate", "کلائمیٹ").forEach { put(it, Device.CLIMATE) }
        }

        /** On/off words. "band" / "بند" is "off"; "chala" / "چلا" is "run" (on). */
        private val SWITCHES: Map<String, Boolean> = mapOf(
            "on" to true, "آن" to true, "chala" to true, "chalao" to true, "start" to true, "چلا" to true, "چلاؤ" to true,
            "off" to false, "آف" to false, "band" to false, "بند" to false,
        )

        /**
         * Words that carry no meaning the parser could get wrong: the "set / do" verbs, postpositions,
         * articles, "speed" (the device word supplies what it is the speed of), and units. Every
         * other word declines. Deliberately absent: question words, negations ("mat", "نہ", "don't"),
         * relative verbs ("increase", "barha", "تیز", "up", "down", "kam"), modals ("can", "sakte"),
         * zones ("driver", "passenger"), and "it" ("turn it up", "set it to the usual").
         */
        internal val FILLERS: Set<String> = setOf(
            // English
            "set", "turn", "switch", "the", "to", "my", "at", "speed", "level",
            "celsius", "degree", "degrees",
            // Roman Urdu
            "kar", "karo", "kardo", "do", "dein", "dain", "de", "dijiye", "kijiye", "ki", "ka", "ke", "ko",
            "pe", "par", "meri", "mera", "raftar", "raftaar", "degri",
            // Urdu script
            "کر", "کرو", "کریں", "کردو", "کردیں", "کردے", "دو", "دیں", "دے", "کیجیے", "دیجیے",
            "کی", "کا", "کے", "کو", "پر", "میری", "میرا", "رفتار", "اسپیڈ", "سپیڈ", "ڈگری", "دگری",
        ) + COURTESY + HOLD_WORDS + setOf("dena", "دینا")

        /** "26 rakh do" sets 26. With no number "rakho" is "keep": "AC band rakho" may be about later, so it declines. */
        private val HOLD_WORDS: Set<String> get() = setOf("rakh", "rakho", "rakhein", "رکھ", "رکھو", "رکھیں")

        /**
         * ADR-158: said to be friendly or polite, or to name the car the driver is in. The command is the same without
         * them. A word that could turn a command round ("mat"), delay it ("baad") or make it depend ("agar") never joins.
         */
        internal val COURTESY: Set<String> get() = setOf(
            "yaar", "yar", "bhai", "please", "plz", "pls", "zara", "ab", "gaari", "gari", "car", "cabin",
            "یار", "بھائی", "پلیز", "ذرا", "اب", "گاڑی",
        )
    }
}
