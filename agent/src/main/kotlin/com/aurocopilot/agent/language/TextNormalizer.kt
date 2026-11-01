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
 *  7. Roman-Urdu and Urdu-script number words → digits (ADR-094; v1 had only §26.1's
 *     "bais"/"baaees" examples): 0–30 and the tens 40–70 and 90, the values a temperature
 *     (16–30), a fan speed (0–7) or a volume step takes. Words that are ALSO common non-number
 *     words are deliberately absent, because folding them would put a value in a sentence that
 *     never had one: "دو"/"do" (2 — the verb in "کر دو"), "اسی" (80 — "isi", the same), "سو"
 *     (100 — "so"/sleep), "bara" (big), "tera" (your), "saath" (with), "chay" (tea).
 *     Also absent, after the guardian's review: "ek"/"aik"/"ایک" (1 — the article in "ek baar",
 *     "ایک بار"), "نو"/"nau" (9 — "no" written in Urdu script) and "بیس" (20 — also "bass"). A
 *     folded digit is not cosmetic: ADR-093's write-grounding gate treats any number as a GIVEN
 *     value, so "ایک بار ٹھنڈا کر دو" folded to "1 بار …" would let a model-invented setpoint
 *     through — exactly the failure that gate exists to stop. Missing a number is safe (the
 *     request asks for clarification); inventing one is not.
 *  8. Urdu-script spellings of English car PHRASES → the English words (ADR-122: "فن سپیٹ" →
 *     "fan speed"), whole phrases only.
 *  9. Number words as a recognizer spelled them (ADR-122), a closed list of attested spellings —
 *     never a folding rule, for the reason rule 7 gives.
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
        text = foldUrduScriptLoanwords(text, changes)
        text = foldUnitsAfterNumber(text, changes)
        text = foldEnglishNumberWords(text, changes)
        text = foldRomanUrduNumberExamples(text, changes)
        text = foldUrduScriptNumberWords(text, changes)
        text = foldHeardUrduNumberSpellings(text, changes)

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
        // ADR-124 (guardian 3E): BOTH digit blocks, as rule 2 always said — v4 and earlier folded the
        // Extended Arabic-Indic (Urdu) ۰-۹ only, so Arabic-Indic ٠-٩ reached later stages unfolded.
        for (digits in listOf(ARABIC_INDIC_DIGITS, EASTERN_ARABIC_DIGITS)) {
            digits.forEachIndexed { index, ch ->
                val literal = Regex(Regex.escape(ch.toString()))
                text = replaceTracked(text, RULE_DIGIT_FOLD, literal, changes) { "$index" }
            }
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

    private fun foldUrduScriptNumberWords(input: String, changes: MutableList<NormalizationChange>): String =
        replaceTracked(input, RULE_UR_SCRIPT_NUMBER, UR_SCRIPT_NUMBER_PATTERN, changes) { match ->
            // A diacritized match is looked up without its marks (ADR-096).
            UR_SCRIPT_NUMBERS[match.value.replace(COMBINING_MARK, "")]?.toString()
        }

    /** ADR-122: an English car phrase a recognizer wrote in Urdu script, back to its English words. */
    private fun foldUrduScriptLoanwords(input: String, changes: MutableList<NormalizationChange>): String =
        replaceTracked(input, RULE_UR_SCRIPT_LOANWORD, UR_SCRIPT_LOANWORD_PATTERN, changes) { match ->
            UR_SCRIPT_LOANWORDS[match.value.replace(RUNNING_WHITESPACE, " ")]
        }

    /** ADR-122: a number word spelled the way a recognizer wrote it, from the closed attested list. */
    private fun foldHeardUrduNumberSpellings(input: String, changes: MutableList<NormalizationChange>): String =
        replaceTracked(input, RULE_UR_SCRIPT_NUMBER_HEARD, UR_SCRIPT_HEARD_NUMBER_PATTERN, changes) { match ->
            UR_SCRIPT_HEARD_NUMBERS[match.value]?.toString()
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
        /**
         * 2 (ADR-094): Roman-Urdu and Urdu-script number words. 3 (ADR-096): diacritics between letters,
         * attested variants. 4 (ADR-122): Urdu-script loanword phrases, recognizer-heard number spellings.
         * 5 (ADR-124): Arabic-Indic ٠-٩ fold too, as rule 2 always stated.
         */
        const val VERSION: Int = 5

        const val RULE_WHITESPACE = "whitespace"
        const val RULE_DIGIT_FOLD = "digit_fold"
        const val RULE_ROMAN_UR_CONTRACTION = "roman_ur_contraction"
        const val RULE_AUTOMOTIVE_SYNONYM = "automotive_synonym"
        const val RULE_UNIT_DEGREE = "unit_degree"
        const val RULE_EN_NUMBER = "en_number_word"
        const val RULE_ROMAN_UR_NUMBER = "roman_ur_number_word"
        const val RULE_UR_SCRIPT_NUMBER = "ur_script_number_word"
        const val RULE_UR_SCRIPT_LOANWORD = "ur_script_loanword"
        const val RULE_UR_SCRIPT_NUMBER_HEARD = "ur_script_number_heard"
        private val COMBINING_MARK = Regex("\\p{M}")

        private val RUNNING_WHITESPACE = Regex("\\s+")
        private val WHITESPACE = Regex("\\s+")

        // ۰-۹ (U+06F0, the Extended Arabic-Indic digits Urdu uses) and ٠-٩ (U+0660, Arabic-Indic) fold to ASCII.
        private val ARABIC_INDIC_DIGITS = "۰۱۲۳۴۵۶۷۸۹".toCharArray()
        private val EASTERN_ARABIC_DIGITS = "٠١٢٣٤٥٦٧٨٩".toCharArray()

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

        /**
         * Roman-Urdu number words (ADR-094; §26.1's "bais"/"baaees" were v1's whole list). Common
         * spellings only; see the class KDoc for the words left out on purpose. Not native-reviewed —
         * listed in docs/urdu-native-review-2026-10-01.md.
         */
        internal val ROMAN_UR_NUMBERS: Map<String, Int> = mapOf(
            "sifar" to 0, "sifr" to 0, "teen" to 3, "char" to 4, "chaar" to 4,
            "panch" to 5, "paanch" to 5, "chhe" to 6, "chhay" to 6, "saat" to 7, "aath" to 8,
            "das" to 10, "dus" to 10, "gyarah" to 11, "gyara" to 11, "giarah" to 11, "giara" to 11, "barah" to 12,
            "terah" to 13, "chaudah" to 14, "chauda" to 14, "pandrah" to 15, "pandra" to 15,
            "solah" to 16, "sola" to 16, "satrah" to 17, "satra" to 17, "atharah" to 18, "athara" to 18,
            "unnees" to 19, "unees" to 19, "bees" to 20, "ikkees" to 21, "ikees" to 21,
            "bais" to 22, "baaees" to 22, "baees" to 22, "teis" to 23, "teyees" to 23, "taees" to 23, "tayees" to 23,
            "chaubees" to 24, "chobees" to 24, "pachees" to 25, "pachchees" to 25,
            "chabbees" to 26, "chhabbees" to 26, "sattais" to 27, "satayees" to 27, "sataees" to 27,
            "athais" to 28, "athaees" to 28, "untees" to 29, "unnatees" to 29, "tees" to 30,
            "chalees" to 40, "chalis" to 40, "pachas" to 50, "pachaas" to 50, "sattar" to 70,
            "nabbe" to 90, "nawway" to 90, "navvay" to 90, "navve" to 90,
        )
        private val ROMAN_UR_NUMBER_PATTERN =
            Regex("\\b(" + ROMAN_UR_NUMBERS.keys.joinToString("|") + ")\\b", RegexOption.IGNORE_CASE)

        /**
         * Urdu-script number words (ADR-094). ADR-096: every entry cross-checked against three
         * published references (Wikiversity "Urdu Numbers", Ling "Urdu numbers", Rekhta dictionary),
         * which agree on every value; variant spellings they attest are included. Still not a
         * native human review — see the review sheet.
         */
        internal val UR_SCRIPT_NUMBERS: Map<String, Int> = mapOf(
            "صفر" to 0, "تین" to 3, "چار" to 4, "پانچ" to 5, "چھ" to 6, "چھے" to 6,
            "سات" to 7, "آٹھ" to 8, "دس" to 10, "گیارہ" to 11, "بارہ" to 12, "تیرہ" to 13,
            "چودہ" to 14, "پندرہ" to 15, "سولہ" to 16, "سترہ" to 17, "اٹھارہ" to 18, "انیس" to 19,
            "اکیس" to 21, "بائیس" to 22, "تیئیس" to 23, "تئیس" to 23, "چوبیس" to 24,
            "پچیس" to 25, "چھبیس" to 26, "چھببیس" to 26, "ستائیس" to 27, "اٹھائیس" to 28, "انتیس" to 29, "تیس" to 30,
            "چالیس" to 40, "پچاس" to 50, "ساٹھ" to 60, "ستر" to 70, "نوے" to 90,
        )

        /**
         * `\b` is ASCII-word based and never sees an Urdu word's edge, so the boundary is "no
         * letter or mark on either side" (a combining mark next to the word means it is part of
         * a longer one). Longest alternatives first, so "چھے" is not read as "چھ" + "ے".
         *
         * ADR-096: diacritics (zabar, zer, pesh, shadda — combining marks) may sit between the
         * letters, as dictionaries print them (چَھّبِیس): `\p{M}*` is allowed BETWEEN letters, so a
         * diacritized word matches. Not after the last letter — a trailing mark still means a longer
         * word (guardian: decomposed "در بارۂ", "regarding", would otherwise fold to 12). Only the
         * matched word is replaced; the rest is untouched.
         */
        private val UR_SCRIPT_NUMBER_PATTERN = Regex(
            "(?<![\\p{L}\\p{M}])(" +
                UR_SCRIPT_NUMBERS.keys.sortedByDescending { it.length }.joinToString("|") { word ->
                    word.map { Regex.escape(it.toString()) }.joinToString("\\p{M}*")
                } +
                ")(?![\\p{L}\\p{M}])",
        )

        /**
         * ADR-122: English car phrases a recognizer wrote in Urdu script, as the English words they
         * are (CI run 41186831297, clip mix-cmd-fan: "fan speed" heard as "فن سپیٹ"). PHRASES only,
         * never a single word: "فن" alone is the Urdu word for "art", and "سپیٹ" alone is not a car
         * word. The phrase keeps its meaning — the same two English words, in the script the model
         * reads best — so this is spelling, not interpretation (§25.1). The ٹ/ڈ endings cover
         * "speed" heard either way; "فین" is the dictionary spelling of "fan", "فن" the heard one.
         */
        internal val UR_SCRIPT_LOANWORDS: Map<String, String> = buildMap {
            for (fan in listOf("فن", "فین")) {
                for (speed in listOf("سپیٹ", "سپیڈ", "اسپیٹ", "اسپیڈ")) put("$fan $speed", "fan speed")
            }
        }
        private val UR_SCRIPT_LOANWORD_PATTERN = Regex(
            "(?<![\\p{L}\\p{M}])(" +
                UR_SCRIPT_LOANWORDS.keys.sortedByDescending { it.length }.joinToString("|") { phrase ->
                    phrase.split(' ').joinToString("\\s+") { Regex.escape(it) }
                } +
                ")(?![\\p{L}\\p{M}])",
        )

        /**
         * ADR-122: number words spelled the way a recognizer WROTE them, each one attested by a
         * measured clip — never generated by a rule. ADR-121 D3 kept number words exact because ز
         * and س are not one sound; that still holds: there is no folding here, only a closed list of
         * observed spellings, each checked not to be an everyday Urdu word.
         *  - "بائیز" → 22: whisper small-q5_1 for "baees" (CI run 41186831297, clip mix-cmd-temp,
         *    clean). The same clip under noise was written "بائیس" and passed.
         * A spoken write asks before it acts (ADR-112) unless an ADR-117 calibrated waiver applies, and
         * no recognizer has a recorded calibration today (`AsrCalibrations.RECORDED` ships empty), so a
         * misread here is a question to the driver, not an executed value. A calibration added later
         * must account for this list.
         */
        internal val UR_SCRIPT_HEARD_NUMBERS: Map<String, Int> = mapOf(
            "بائیز" to 22,
        )
        private val UR_SCRIPT_HEARD_NUMBER_PATTERN = Regex(
            "(?<![\\p{L}\\p{M}])(" +
                UR_SCRIPT_HEARD_NUMBERS.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } +
                ")(?![\\p{L}\\p{M}])",
        )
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
