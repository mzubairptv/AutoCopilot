package com.aurocopilot.agent.command

import com.aurocopilot.domain.Value

/**
 * ACR-F1 (ADR-124): the deterministic parser for the closed set of single-value comfort commands —
 * "پنکھے کی رفتار 3 کر دے", "fan speed 4 kar do", "temperature 22 pe set kar do", "آواز 40 کر دیں",
 * "AC band kar do". It reads the NORMALIZED utterance (TextNormalizer v4: number words are digits,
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
 * Not an authority. A claim is an `Intent`-shaped proposal that the frozen chain still validates
 * (L5 ranges, ADR-093 write grounding), policy-checks, confirms when spoken (ADR-112) and verifies.
 * ADR-124 ships it in SHADOW mode only: nothing in the turn spine calls it yet.
 */
class CommandPatternParser {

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
    }

    private enum class Device { FAN, TEMPERATURE, VOLUME, CLIMATE }

    /** Decides [normalized] (the TextNormalizer output, as the turn spine sees it). Never throws. */
    fun decide(normalized: String): Decision {
        val tokens = tokenize(normalized)
        val devices = LinkedHashSet<Device>()
        val numbers = ArrayList<Double>()
        val switches = ArrayList<Boolean>()
        for (token in tokens) {
            DEVICES[token]?.let { devices += it; continue }
            SWITCHES[token]?.let { switches += it; continue }
            if (NUMBER.matches(token)) {
                numbers += token.toDouble()
                continue
            }
            if (token in FILLERS) continue
            return Decision.Decline(DeclineReason.UNKNOWN_WORD)
        }
        // "AC temperature 22" names one thing: the climate's temperature.
        if (Device.TEMPERATURE in devices) devices.remove(Device.CLIMATE)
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
                // The Phase 0.2 worked example "AC 22 pe kar do" is a temperature request.
                Device.TEMPERATURE, Device.CLIMATE -> Decision.Claim(SET_TEMPERATURE, "temperature", Value.NumberValue(n))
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

    companion object {
        const val SET_TEMPERATURE = "set_hvac_temperature"
        const val SET_FAN = "set_fan_speed"
        const val SET_VOLUME = "set_audio_volume"
        const val SET_POWER = "set_hvac_power"

        private val NUMBER = Regex("""\d+(\.\d+)?""")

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

        /** Multi-word device names → one token (matched as whole, space-delimited phrases). */
        private val PHRASES: List<Pair<String, String>> = listOf(
            "fan speed" to "fan",
            "درجہ حرارت" to "temperature",
            "اے سی" to "ac",
        )

        private val DEVICES: Map<String, Device> = buildMap {
            listOf("fan", "pankha", "pankhe", "pankhay", "پنکھا", "پنکھے", "فین").forEach { put(it, Device.FAN) }
            listOf(
                "temperature", "temp", "temprature", "ٹمپریچر", "تمپریچر", "ٹیمپریٹر", "تمپریٹر", "ٹمپریٹر", "ٹیمپریچر",
            ).forEach { put(it, Device.TEMPERATURE) }
            listOf("volume", "awaz", "awaaz", "آواز", "والیوم").forEach { put(it, Device.VOLUME) }
            listOf("ac", "climate", "کلائمیٹ", "اےسی").forEach { put(it, Device.CLIMATE) }
        }

        /** On/off words. "band" / "بند" is "off"; "chala" / "چلا" is "run" (on). */
        private val SWITCHES: Map<String, Boolean> = mapOf(
            "on" to true, "آن" to true, "chala" to true, "chalao" to true, "چلا" to true, "چلاؤ" to true,
            "off" to false, "آف" to false, "band" to false, "بند" to false,
        )

        /**
         * Words that carry no meaning the parser could get wrong: the "set / do" verbs, postpositions,
         * articles, "speed" (the device word supplies what it is the speed of), and units. Every
         * other word declines. Deliberately absent: question words, negations ("mat", "نہ", "don't"),
         * relative verbs ("increase", "barha", "تیز", "up", "down", "kam"), modals and "please",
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
            "کی", "کا", "کے", "کو", "پر", "میری", "میرا", "سیٹ", "رفتار", "اسپیڈ", "سپیڈ", "ڈگری", "دگری",
        )
    }
}
