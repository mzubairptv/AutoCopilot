package com.aurocopilot.voice

import com.aurocopilot.domain.Language

/**
 * L2 Language ID (Phase 0.2 Part 14: runs on ASR output TEXT, not audio) — the stage that
 * tags a transcription with its register before it reaches L3. Phase 0.2 Part 15 keeps
 * normalization separate and downstream; code-switch SEMANTIC resolution is the SLM's job
 * (§26), so this identifier only answers "which register is this text?".
 *
 * Deterministic rule-based arm (mirroring CoarseIntentSketch's rule-based posture — both are
 * benchmarkable against a classifier later):
 *  - any Urdu-script characters (Arabic block + Urdu extensions):
 *      + no Latin-letter tokens            → UR_SCRIPT
 *      + Latin-letter tokens present       → MIXED (code-switch)
 *  - pure Latin text: count Roman-Urdu marker tokens (colloquial particles/verbs) over
 *    Latin tokens; above the marker ratio → ROMAN_UR, else EN.
 *
 * Honest limits (documented, evaluation-track OPEN): Roman-Urdu is a spectrum without a
 * fixed orthography (§25.2); short single-word Latin utterances and number-only input
 * default to EN — a rule heuristic, not a language model. Full robustness is a Phase 0.6
 * evaluation-track question, and nothing here claims otherwise.
 */
class LanguageIdentifier {

    fun identify(text: String): Language {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Language.EN

        val scriptChars = trimmed.count { it.isUrduScriptChar() }
        if (scriptChars > 0) {
            val latinLetterTokens = latinLetterTokens(trimmed)
            return if (latinLetterTokens.isEmpty()) Language.UR_SCRIPT else Language.MIXED
        }

        // Pure Latin: Roman-Urdu marker ratio over Latin tokens.
        val tokens = latinLetterTokens(trimmed)
        if (tokens.isEmpty()) return Language.EN
        val markers = tokens.count { it in ROMAN_UR_MARKERS }
        return if (markers.toDouble() / tokens.size >= ROMAN_UR_MARKER_RATIO) {
            Language.ROMAN_UR
        } else {
            Language.EN
        }
    }

    private fun latinLetterTokens(text: String): List<String> =
        LATIN_TOKEN.split(text)
            .map { it.lowercase() }
            .filter { it.all { ch -> ch in 'a'..'z' } && it.isNotEmpty() }

    private fun Char.isUrduScriptChar(): Boolean {
        val code = code
        // Arabic block 0600–06FF plus Urdu extensions 0750–077F.
        return code in 0x0600..0x06FF || code in 0x0750..0x077F
    }

    companion object {
        private val LATIN_TOKEN = Regex("[^a-zA-Z]+")

        /** Marker-ratio gate; a tuning seam (Part 14 OPEN), not a frozen value. */
        const val ROMAN_UR_MARKER_RATIO: Double = 0.15

        /**
         * Colloquial Roman-Urdu particles/verbs (the register's high-signal tokens — the
         * §25 list plus common automotive phrasing). Deliberately excludes high-collision
         * English words ("do", "the", "is", "to", "na") that also occur in Urdu text, so
         * the gate stays conservative — false ROMAN_UR on plain English is worse than a
         * miss here, because the register drives reply phrasing.
         */
        val ROMAN_UR_MARKERS: Set<String> = setOf(
            "hai", "hain", "tha", "thi", "raha", "rahi", "rahe",
            "kar", "karo", "kijiye", "karein", "karain", "karna",
            "pe", "nahi", "chala", "chalao", "band", "bata", "batao",
            "mujhe", "meri", "aap", "tum", "awaaz", "barhao",
            "thora", "thandi", "thanda", "kam", "zyada", "garam", "kholo",
            "rakhna", "lagao", "chahiye", "kya", "kaise", "kahan", "kyun",
        )
    }
}
