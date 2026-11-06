package com.aurocopilot.agent.command

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import java.time.Instant
import java.util.UUID

/**
 * ACR-F2 (ADR-134): the deterministic parser for the closed set of questions about a read tool's own state:
 * "what is the hvac state", "fan speed kitni hai", "آواز کتنی ہے", "audio volume check karo". The sibling of
 * [CommandPatternParser], which declines every question. Together they mean the smaller the model, the less it
 * has to carry: set 5's state reads are the rows light models miss most.
 *
 * ## Precision over recall, by the same construction
 *
 * It claims only when EVERY word is on its closed tables, the sentence holds positive question evidence, and it
 * names exactly one thing to read. Any other word declines, so "what is the outside temperature", "why is the AC
 * on", "AC band karo" and "fan 3 kya hai" all reach the model path as before. A decline costs only latency.
 *
 * Deliberately absent: digits, negations, the set/do verbs, relative words, zones and possessives that can name one
 * ("left", "rear", "my", "meri"; "right" only in "right now"), and the "why / when / where / was / did" question words,
 * which ask for something a state read does not answer. "karo" and its forms are accepted only straight after "check".
 *
 * Read-only cases it does claim, on purpose: a bare "temperature" reads the climate (the cabin, not the weather, and the
 * reply names which), "kia" is also "did" ("AC band kia" reads the climate), and "the AC is on" reads it too.
 *
 * ## What it is not
 *
 * Not an authority, and it can name read tools only: a claim goes through the same route a decoded read takes, so L5
 * validates it, and an unavailable signal stays unavailable. It cannot produce a write.
 */
class StateQuestionParser(
    private val ids: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    /** Decides [normalized] (the TextNormalizer output): the read tool it claims, or null to leave it to the model. Never throws. */
    fun decide(normalized: String): String? {
        val text = normalized.replace(INVISIBLE, "")
        // A digit is a value, so this is a command or a time ("fan 3 kya hai"), and a sign is a change.
        if (text.any { it.isDigit() } || SYMBOLS.containsMatchIn(text)) return null
        val tokens = CommandPatternParser.tokenize(normalized)
        var asked = text.any { it in QUESTION_MARKS }
        var stated = false
        val groups = LinkedHashSet<String>()
        var vehicle = false
        for ((i, token) in tokens.withIndex()) {
            val group = DEVICES[token]
            when {
                group != null -> groups += group
                token in VEHICLE_WORDS -> vehicle = true
                token in QUESTION_EVIDENCE -> asked = true
                token in CHECK_WORDS -> asked = true
                token in CHECK_VERBS -> if (tokens.getOrNull(i - 1) !in CHECK_WORDS) return null
                token in STATE_WORDS -> stated = true
                // "right now" only: "the right temperature" may be a zone, and the read-out names none.
                token == RIGHT && tokens.getOrNull(i + 1) == NOW -> Unit
                token in FILLERS -> Unit
                else -> return null
            }
        }
        if (!asked) return null
        return when {
            // Two things asked at once, or a thing and the whole car: the model path decides.
            groups.size == 1 && !vehicle -> groups.single()
            // "car" alone is too open ("how is the car"): only the car's own state word makes it a state read.
            groups.isEmpty() && vehicle && stated -> GET_VEHICLE_STATE
            else -> null
        }
    }

    /** The reply's register when the caller supplied none, from what the driver WROTE. */
    fun registerOf(utterance: String): Language = when {
        utterance.any { it in '؀'..'ۿ' } -> Language.UR_SCRIPT
        CommandPatternParser.tokenize(utterance).any { it in ROMAN_UR_WORDS } -> Language.ROMAN_UR
        else -> Language.EN
    }

    /** A claim as the proposal the frozen chain takes, the same shape a decoded read has. No arguments: a state read has none. */
    fun intentFor(tool: String, normalized: String, turnId: UUID, language: Language): Intent =
        Intent(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            intentId = ids(),
            turnId = turnId,
            userRequestId = ids(),
            intent = tool,
            target = when (tool) {
                GET_HVAC_STATE -> "HVAC"
                GET_AUDIO_STATE -> "AUDIO"
                else -> "VEHICLE"
            },
            entities = emptyMap(),
            arguments = emptyMap(),
            contextRequirements = emptyList(),
            requestedTool = tool,
            confidence = CommandPatternParser.RULE_CONFIDENCE,
            ambiguityState = AmbiguityState.RESOLVED,
            responseMode = ResponseMode.CONFIRM_RESULT,
            rawUtterance = normalized,
            language = language,
            state = IntentState.PARSED,
            timestamp = clock(),
        )

    companion object {
        const val GET_HVAC_STATE = "get_hvac_state"
        const val GET_AUDIO_STATE = "get_audio_state"
        const val GET_VEHICLE_STATE = "get_vehicle_state"

        private val QUESTION_MARKS = setOf('?', '؟', '？')
        private val INVISIBLE = Regex("""[\p{M}\p{Cf}]""")

        /** A sign, or a symbol that could be one: "volume -", "fan > ". */
        private val SYMBOLS = Regex("""[+\-−–—*/%<>=±°]""")

        private val DEVICES: Map<String, String> = buildMap {
            listOf(
                "hvac", "ac", "climate", "کلائمیٹ", "fan", "pankha", "pankhe", "pankhay", "پنکھا", "پنکھے", "فین",
                "temperature", "temp", "temprature", "ٹمپریچر", "تمپریچر", "تمپریٹر", "ٹیمپریٹر",
            ).forEach { put(it, GET_HVAC_STATE) }
            listOf("audio", "volume", "sound", "awaz", "awaaz", "آواز", "والیوم").forEach { put(it, GET_AUDIO_STATE) }
        }

        private const val RIGHT = "right"
        private const val NOW = "now"

        private val VEHICLE_WORDS = setOf("vehicle", "car", "gaari", "gari", "گاڑی")

        /** A state's own name. Required for the car, where any other question means something else. */
        private val STATE_WORDS = setOf("state", "status", "halat", "حالت", "condition")

        /** Positive evidence of a question. Not why, when, where, who, was, did: a state read does not answer those. */
        private val QUESTION_EVIDENCE = setOf(
            "what", "whats", "which", "is", "are", "how", "much", "tell", "show",
            "kya", "kia", "kitna", "kitni", "kitne", "kis", "batao", "bataen", "bataiye", "bata", "dikhao",
            "کیا", "کتنا", "کتنی", "کتنے", "کس", "بتاؤ", "بتائیں", "بتایئے", "بتا", "دکھاؤ", "دکھائیں",
        )

        private val CHECK_WORDS = setOf("check", "چیک")

        /** Accepted only straight after a check word, so "AC band karo" can never read as a question. */
        private val CHECK_VERBS = setOf("kar", "karo", "kardo", "karen", "کر", "کرو", "کریں", "کردو")

        /** Carry no meaning a state read could get wrong. On and off count only because a question is required too. */
        private val FILLERS = setOf(
            "s", "the", "me", "current", "currently", "now", "of", "on", "off", "setting", "settings", "level", "speed",
            "ka", "ki", "ke", "ko", "pe", "par", "mein", "hai", "hain", "abhi", "band", "chal", "raha", "rahi",
            "raftar", "raftaar",
            "کی", "کا", "کے", "کو", "پر", "میں", "ہے", "ہیں", "ابھی", "آن", "آف", "بند", "چل", "رہا", "رہی",
            "رفتار", "سپیڈ", "اسپیڈ",
        )

        private val ROMAN_UR_WORDS = setOf(
            "kya", "kia", "kitna", "kitni", "kitne", "kis", "batao", "bataen", "bataiye", "bata", "dikhao", "karo", "kar", "kardo",
            "karen", "ka", "ki", "ke", "ko", "pe", "par", "mein", "hai", "hain", "abhi", "band", "chal", "raha",
            "rahi", "raftar", "raftaar", "halat", "pankha", "pankhe", "pankhay", "awaz", "awaaz", "gaari", "gari",
        )

        /** Every word the parser accepts, for the table-guard test. */
        internal val TABLE_WORDS: Set<String>
            get() = DEVICES.keys + VEHICLE_WORDS + STATE_WORDS + QUESTION_EVIDENCE + CHECK_WORDS + CHECK_VERBS + FILLERS
    }
}
