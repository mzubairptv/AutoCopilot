package com.aurocopilot.agent.routing

import com.aurocopilot.agent.conversation.CommandTurnProcessor
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.MvpToolCatalog
import com.aurocopilot.tooling.ToolRegistry

/** What the critic found wrong with a proposal L5 accepted. Closed, so reports can count each. */
enum class CriticFinding {
    /**
     * A WRITE whose envelope disagrees with itself: `intent` names another catalog tool, or `requestedTool` is
     * null while `intent` names a tool, which L5 would then run. Writes only: on set 5, gemma's free-form `intent`
     * named another tool on 3 of 4 correct reads, so for a read the disagreement says nothing (ADR-129).
     */
    INTENT_TOOL_CONFLICT,

    /** The model chose a tool retrieval did not offer. */
    OUTSIDE_RETRIEVED_CANDIDATES,

    /** A read was chosen for a sentence that asks for a change ("set the fan to 3" as get_hvac_state). */
    READ_FOR_COMMAND,

    /** A write was chosen for a sentence that asks to be told something ("AC on hai ya band, batao"). */
    WRITE_FOR_READ_REQUEST,

    /** A read of one domain for a sentence naming only another ("volume kitna hai" as get_hvac_state). */
    READ_WRONG_DOMAIN,

    /**
     * A power write with only a switching word, and no climate system named: "brake laga do", "start the
     * engine". Since ADR-162 L5 refuses these first; this rule stays for a call that did not cross it.
     */
    POWER_TARGET_NOT_SAID,

    /** The power argument says the opposite of the sentence ("AC band kar do" as power=true). */
    POWER_CONTRADICTED,

    /** The sentence does not say on or off, or says both, so the model chose. */
    POWER_NOT_STATED,

    /** A zone the driver never said. Optional, so L5 lets it through. */
    ZONE_NOT_SAID,
}

/**
 * ADR-129: the self-verification step, deterministic and with no second model run. It runs after L5 has
 * accepted a proposal and before anything executes, and asks only what L5 does not: does this valid call
 * fit what the driver said? It reads closed word lists in the three registers.
 *
 * It complements `IntentValidator`, which already refuses ungrounded devices and values, negations, delays
 * and questions decoded as writes. It can only stop a call, by turning it into a question. It never repairs
 * an argument or picks another tool. It fires on positive contradiction, so a word it does not know means
 * no finding and the call proceeds under the unchanged chain. Lists not native-reviewed.
 */
class ToolCritic(private val registry: ToolRegistry) {

    /** The first problem with this proposal, or null. [candidates] is null when no retrieval ran. */
    fun firstFinding(
        intent: Intent,
        tool: Tool,
        arguments: Map<String, Value>,
        normalized: String,
        candidates: List<String>? = null,
    ): CriticFinding? {
        val envelopeDisagrees = tool.execution != ExecutionSemantics.GET_PROPERTY &&
            registry.isKnown(intent.intent) &&
            (intent.requestedTool == null || intent.intent != intent.requestedTool)
        if (envelopeDisagrees) return CriticFinding.INTENT_TOOL_CONFLICT
        if (candidates != null && tool.name !in candidates) return CriticFinding.OUTSIDE_RETRIEVED_CANDIDATES

        val text = padded(normalized)
        fun holds(words: Collection<String>) = words.any { text.contains(" $it ") }

        if (tool.execution == ExecutionSemantics.GET_PROPERTY) {
            val asks = normalized.any { it in QUESTION_MARKS } ||
                holds(CommandTurnProcessor.QUESTION_WORDS) || holds(READ_REQUEST_WORDS) || holds(COPULAS)
            if (!asks && holds(CHANGE_WORDS)) return CriticFinding.READ_FOR_COMMAND
            val climate = holds(CLIMATE_WORDS)
            val audio = holds(AUDIO_WORDS)
            if (tool.name == MvpToolCatalog.GET_HVAC_STATE.name && audio && !climate) return CriticFinding.READ_WRONG_DOMAIN
            if (tool.name == MvpToolCatalog.GET_AUDIO_STATE.name && climate && !audio) return CriticFinding.READ_WRONG_DOMAIN
            return null
        }

        if (holds(READ_REQUEST_WORDS)) return CriticFinding.WRITE_FOR_READ_REQUEST

        if (tool.name == MvpToolCatalog.SET_HVAC_POWER.name) {
            if (!holds(CLIMATE_SYSTEM_WORDS)) return CriticFinding.POWER_TARGET_NOT_SAID
            val on = holds(ON_WORDS)
            val off = holds(OFF_WORDS)
            if (on == off) return CriticFinding.POWER_NOT_STATED
            val power = arguments["power"] as? Value.BooleanValue
            if (power != null && power.v != on) return CriticFinding.POWER_CONTRADICTED
        }

        val zone = arguments["zone"] as? Value.StringValue
        if (zone != null && !holds(ZONE_WORDS[zone.v].orEmpty())) return CriticFinding.ZONE_NOT_SAID
        return null
    }

    /** Whole words only: the same reading `CommandTurnProcessor.isAnalyticsQuestionShape` uses. */
    private fun padded(normalized: String): String =
        " " + normalized.lowercase()
            .replace(INVISIBLE, "")
            .replace(NON_WORD, " ")
            .replace(SPACES, " ")
            .trim() + " "

    private companion object {
        val INVISIBLE = Regex("""[\p{M}\p{Cf}]""")
        val NON_WORD = Regex("""[^\p{L}\p{N}\s]+""")
        val SPACES = Regex("""\s+""")

        val QUESTION_MARKS = setOf('?', '؟', '？')

        /** Asking to be told, whichever tool was chosen. "check karo" is a read despite its verb. */
        val READ_REQUEST_WORDS = listOf(
            "batao", "bataen", "bataiye", "dikhao", "check", "show", "tell", "status", "state", "halat", "haal",
            "بتاؤ", "بتائیں", "بتایئے", "دکھاؤ", "دکھائیں", "چیک", "حالت",
        )

        /** "AC band hai" describes; it does not ask for a change. Only excuses a read. */
        val COPULAS = listOf("hai", "hain", "ہے", "ہیں")

        val CHANGE_WORDS = listOf(
            "set", "turn", "switch", "make", "change", "increase", "decrease", "raise", "reduce", "lower", "adjust",
            "kar do", "karo", "kar dein", "karein", "chala do", "chalao", "band", "laga do", "lagao", "barha",
            "barhao", "badha", "badhao", "ghata", "ghatao", "tez", "rakho", "rakhein",
            "کر دو", "کر دیں", "کر دے", "کرو", "کریں", "چلا دو", "چلاؤ", "بند", "لگا دو", "لگاؤ", "بڑھا", "بڑھاؤ",
            "گھٹا", "گھٹاؤ", "تیز", "رکھو", "رکھیں",
        )

        val CLIMATE_WORDS = listOf(
            "fan", "blower", "pankha", "pankhe", "pankhay", "temperature", "temp", "temprature", "ac", "climate",
            "hvac", "heater", "hararat",
            "پنکھا", "پنکھے", "فین", "فن", "درجہ حرارت", "حرارت", "ٹمپریچر", "اے سی", "ہیٹر", "کلائمیٹ",
        )

        /** What a power write can switch: the system itself, not a part of it. */
        val CLIMATE_SYSTEM_WORDS = listOf(
            "ac", "a c", "climate", "hvac", "heater", "heating", "air conditioner", "air conditioning",
            "اے سی", "اےسی", "ہیٹر", "کلائمیٹ", "ایئر کنڈیشنر", "ائیر کنڈیشنر",
            // The same names IntentValidator accepts for a power write (ADR-162).
            "aircon", "air con", "cooling", "cooler", "cabin air",
        )

        val AUDIO_WORDS = listOf(
            "volume", "audio", "sound", "music", "awaz", "awaaz", "aawaz", "gaana", "gana",
            "آواز", "والیوم", "آڈیو", "گانا", "موسیقی",
        )

        val ON_WORDS = listOf(
            "on", "start", "enable", "chalao", "chala", "chalu", "lagao", "laga", "kholo",
            "آن", "چلا", "چلاؤ", "چالو", "لگا", "لگاؤ",
        )

        val OFF_WORDS = listOf("off", "stop", "disable", "shut", "band", "bandh", "bund", "آف", "بند")

        val ZONE_WORDS = mapOf(
            "DRIVER" to listOf("driver", "ڈرائیور"),
            "FRONT_PASSENGER" to listOf("passenger", "پیسنجر", "مسافر"),
            "ALL" to listOf("all", "both", "sab", "sabhi", "tamam", "سب", "تمام", "دونوں"),
        )
    }
}
