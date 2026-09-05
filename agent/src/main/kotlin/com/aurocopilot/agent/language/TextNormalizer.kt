package com.aurocopilot.agent.language

/**
 * Deterministic L3 text normalization (ADR-009 / Phase 0.2 Part 15 / Phase 0.3 §24–§27):
 * a separate pipeline stage between Language ID and the SLM. Scope per §27: numbers,
 * units, automotive expressions, light Roman-Urdu spelling folding. Per §25.2 the objective
 * is a *stable-enough canonical representation* for intent extraction — never semantic
 * interpretation (§25.1: the normalizer must NOT decide "22" means temperature) and never a
 * lossy rewrite of user intent.
 *
 * Properties the architecture demands (§27): predictable, non-destructive, **versioned**,
 * testable. Every rewrite is recorded as a [NormalizationChange] (rule id + before/after),
 * so a caller can audit exactly what changed and reject the result if any rule fired
 * unexpectedly. Rules are deliberately narrow and word-boundary safe:
 *
 *  1. whitespace collapse (always)
 *  2. Arabic-Indic / Eastern-Arabic digit folding (۰-۹ / ٠-٩ → ASCII)
 *  3. Roman-Urdu verb-particle contractions from §25's own list (krdo/kardo/kr dein → "kar do")
 *  4. automotive-expression synonyms → canonical "AC" (a/c, aircon, air conditioning — §27)
 *  5. unit folding after a number (°C, degrees → "celsius") per §27's unit list
 *  6. English number words 0–99 → digits (§26.1's "twenty two" arm)
 *  7. the §26.1 Roman-Urdu numeral examples "bais"/"baaees" → "22"
 *
 * What this deliberately does NOT do: no full Roman-Urdu orthography model, no transliteration
 * to Urdu script, no intent/semantic mapping, no single-letter "c" folding (ambiguous). Fuller
 * Roman-Urdu numeric/lexical coverage stays OPEN on the evaluation track (Phase 0.6 / §26-§27),
 * exactly as §25.2 requires: normalize only what is stable enough, never "perfect".
 */
class TextNormalizer {

    /** Runs the rule set over [raw] and reports every applied change. Never throws. */
    fun normalize(raw: String): NormalizationResult {
        var text = raw.trim()
        val changes = ArrayList<NormalizationChange>()

        text = collapseWhitespace(text, changes)
        text = foldDigits(text, changes)
        text = foldRomanUrduContractions(text, changes)
        text = foldAutomotiveSynonyms(text, changes)
        text = foldUnitsAfterNumber(text, changes)
        text = foldEnglishNumberWords(text, changes)
        text = foldRomanUrduNumberExamples(text, changes)

        return NormalizationResult(text = text, changes = changes)
    }

    // ------------------------------------------------------------------ rules

    private fun collapseWhitespace(input: String, changes: MutableList<NormalizationChange>): String =
        replaceTracked(input, RULE_WHITESPACE, WHITESPACE, changes) { match ->
            // Input is trimmed once up-front; interior whitespace runs fold to a single
            // space (no trim here — a lone space must stay a space).
            val folded = match.value.replace(RUNNING_WHITESPACE, " ")
            if (folded == match.value) null else folded
        }

    private fun foldDigits(input: String, changes: MutableList<NormalizationChange>): String {
        var text = input
        ARABIC_INDIC_DIGITS.forEachIndexed { index, ch ->
            val literal = Regex(Regex.escape(ch.toString()))
            text = replaceTracked(text, RULE_DIGIT_FOLD, literal, changes) { "$index" }
        }
        return text
    }

    private fun foldRomanUrduContractions(input: String, changes: MutableList<NormalizationChange>): String =
        replaceTracked(input, RULE_ROMAN_UR_CONTRACTION, ROMAN_UR_CONTRACTIONS_PATTERN, changes) { match ->
            ROMAN_UR_CONTRACTIONS[match.value.lowercase()]
        }

    private fun foldAutomotiveSynonyms(input: String, changes: MutableList<NormalizationChange>): String =
        replaceTracked(input, RULE_AUTOMOTIVE_SYNONYM, AUTOMOTIVE_SYNONYMS_PATTERN, changes) { match ->
            AUTOMOTIVE_SYNONYMS[match.value.lowercase()]
        }

    private fun foldUnitsAfterNumber(input: String, changes: MutableList<NormalizationChange>): String {
        var text = replaceTracked(input, RULE_UNIT_DEGREE, UNIT_DEGREE_AFTER_NUMBER, changes) { match ->
            val digit = match.groups[1]?.value ?: return@replaceTracked null
            "$digit celsius"
        }
        text = replaceTracked(text, RULE_UNIT_DEGREE, STANDALONE_DEGREE_C, changes) { "celsius" }
        return text
    }

    private fun foldEnglishNumberWords(input: String, changes: MutableList<NormalizationChange>): String {
        var text = replaceTracked(input, RULE_EN_NUMBER, EN_NUMBER_COMPOUND, changes) { match ->
            compoundToNumber(match.value)?.toString()
        }
        text = replaceTracked(text, RULE_EN_NUMBER, EN_NUMBER_SINGLE, changes) { match ->
            EN_SINGLE_WORDS[match.value.lowercase()]?.toString()
        }
        return text
    }

    private fun foldRomanUrduNumberExamples(input: String, changes: MutableList<NormalizationChange>): String =
        replaceTracked(input, RULE_ROMAN_UR_NUMBER, ROMAN_UR_NUMBER_PATTERN, changes) { match ->
            ROMAN_UR_NUMBERS[match.value.lowercase()]?.toString()
        }

    // ------------------------------------------------------------------ helpers

    /**
     * Replaces every regex match whose replacement differs from the source, recording one
     * [NormalizationChange] per fired match. Word-boundary-anchored patterns only, so rules
     * can never fire mid-token. Edits are collected first (against the ORIGINAL input, so
     * ranges are always valid) and applied back-to-front in one pass — sequential
     * in-place mutation would corrupt offsets whenever an earlier replacement changed the
     * string length.
     */
    private fun replaceTracked(
        input: String,
        ruleId: String,
        pattern: Regex,
        changes: MutableList<NormalizationChange>,
        replace: (MatchResult) -> String?,
    ): String {
        val edits = ArrayList<Pair<IntRange, String>>()
        pattern.findAll(input).forEach { match ->
            val replacement = replace(match) ?: return@forEach
            if (replacement != match.value) {
                changes.add(NormalizationChange(ruleId, match.value, replacement))
                edits.add(match.range.first..match.range.last to replacement)
            }
        }
        if (edits.isEmpty()) return input
        val rebuilt = StringBuilder(input)
        for (i in edits.indices.reversed()) {
            val (range, replacement) = edits[i]
            rebuilt.replace(range.first, range.last + 1, replacement)
        }
        return rebuilt.toString()
    }

    private fun compoundToNumber(phrase: String): Int? {
        val lower = phrase.lowercase().trim().replace('-', ' ')
        val parts = lower.split(' ')
        if (parts.isEmpty() || parts[0] !in EN_TENS_WORDS) return null
        val tens = EN_TENS_WORDS.getValue(parts[0])
        val unit = if (parts.size > 1) EN_SINGLE_WORDS[parts[1]] ?: return null else 0
        if (parts.size > 2) return null
        return tens + unit
    }

    companion object {
        /** Rule-set version (normalization is versioned per §27; bump on any rule change). */
        const val VERSION: Int = 1

        const val RULE_WHITESPACE = "whitespace"
        const val RULE_DIGIT_FOLD = "digit_fold"
        const val RULE_ROMAN_UR_CONTRACTION = "roman_ur_contraction"
        const val RULE_AUTOMOTIVE_SYNONYM = "automotive_synonym"
        const val RULE_UNIT_DEGREE = "unit_degree"
        const val RULE_EN_NUMBER = "en_number_word"
        const val RULE_ROMAN_UR_NUMBER = "roman_ur_number_word"

        private val RUNNING_WHITESPACE = Regex("\\s+")
        private val WHITESPACE = Regex("\\s+")

        // ۰-۹ (Arabic-Indic) and ٠-٩ (Eastern Arabic) fold to ASCII.
        private val ARABIC_INDIC_DIGITS = "۰۱۲۳۴۵۶۷۸۹".toCharArray()

        /** §25's own contraction list, folded to the §25.1 canonical "kar do". */
        private val ROMAN_UR_CONTRACTIONS = mapOf(
            "krdo" to "kar do",
            "kardo" to "kar do",
            "krdein" to "kar do",
            "kar dein" to "kar do",
        )
        private val ROMAN_UR_CONTRACTIONS_PATTERN =
            Regex("\\b(" + ROMAN_UR_CONTRACTIONS.keys.joinToString("|") + ")\\b", RegexOption.IGNORE_CASE)

        /** §27 automotive expressions → canonical "AC". */
        private val AUTOMOTIVE_SYNONYMS = mapOf(
            "a/c" to "AC",
            "ac" to "AC",
            "aircon" to "AC",
            "air conditioning" to "AC",
            "air-conditioning" to "AC",
        )
        private val AUTOMOTIVE_SYNONYMS_PATTERN =
            Regex("\\b(a/c|aircon|air[- ]conditioning|ac)\\b", RegexOption.IGNORE_CASE)

        /** §27 unit list: "°C"/"°c"/"degrees"/"degree" after a number → "celsius". */
        private val UNIT_DEGREE_AFTER_NUMBER =
            Regex("(\\d)\\s*(°\\s*c|°C|degrees?|degree)", RegexOption.IGNORE_CASE)
        private val STANDALONE_DEGREE_C = Regex("(?<!\\w)°\\s*[cC](?!\\w)")

        /** §26.1 EN number words: compound tens ("twenty two") then singles 0–19. */
        private val EN_TENS_WORDS = mapOf(
            "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
            "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
        )
        private val EN_SINGLE_WORDS = mapOf(
            "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
            "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
            "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
            "nineteen" to 19,
        )
        private val EN_NUMBER_COMPOUND = Regex(
            "\\b(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)" +
                "([- ](one|two|three|four|five|six|seven|eight|nine))?\\b",
            RegexOption.IGNORE_CASE,
        )
        private val EN_NUMBER_SINGLE = Regex(
            "\\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|" +
                "fourteen|fifteen|sixteen|seventeen|eighteen|nineteen)\\b",
            RegexOption.IGNORE_CASE,
        )

        /** §26.1's worked Roman-Urdu numeral examples only — the documented list, not a lexicon. */
        private val ROMAN_UR_NUMBERS = mapOf(
            "bais" to 22,
            "baaees" to 22,
        )
        private val ROMAN_UR_NUMBER_PATTERN =
            Regex("\\b(" + ROMAN_UR_NUMBERS.keys.joinToString("|") + ")\\b", RegexOption.IGNORE_CASE)
    }
}

/** Result of one normalization pass — the versioned, auditable output (§27: versioned + testable). */
data class NormalizationResult(
    val text: String,
    val version: Int = TextNormalizer.VERSION,
    val changes: List<NormalizationChange>,
)

/** One applied rewrite: rule id plus the exact before/after text (audit seam; see [TextNormalizer]). */
data class NormalizationChange(
    val ruleId: String,
    val original: String,
    val replacement: String,
)
