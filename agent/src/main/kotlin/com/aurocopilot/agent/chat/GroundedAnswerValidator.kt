package com.aurocopilot.agent.chat

import com.aurocopilot.domain.Language
import com.aurocopilot.rag.FillerStrippingQueryRewriter
import com.aurocopilot.rag.UrduQueryBridge
import com.aurocopilot.rag.RagTokenizer

/** Why a generated answer was not shown (closed: a reason this enum does not name is not a reason). */
enum class AnswerRejection {
    EMPTY,
    NO_CITATION,
    CITATION_OUT_OF_RANGE,
    ACTION_CLAIM,
    CONTAINS_URL,
    PROMPT_LEAK,

    /** A sentence's content words are mostly absent from the passages it cites. */
    UNSUPPORTED_SENTENCE,

    /** A number in the answer appears in none of the cited passages. */
    UNSUPPORTED_NUMBER,

    /** The answer shares no substantive term with the question (it answers something else). */
    OFF_TOPIC,

    /** The answer is in a different script from the register the driver asked in. */
    REGISTER_MISMATCH,

    /** A sentence denies something ("cannot", "not"…) that none of its cited passages denies. */
    UNSUPPORTED_NEGATION,
}

/** The validator's verdict on one raw completion. */
sealed interface AnswerVerdict {
    /** Shown: [text] with the citation markers removed, [cited] the 1-based passage numbers in first-cited order. */
    data class Accepted(val text: String, val cited: List<Int>) : AnswerVerdict

    /** The model said the sources do not hold the answer. */
    data object NotInSources : AnswerVerdict

    data class Rejected(val reason: AnswerRejection) : AnswerVerdict
}

/**
 * ADR-104: the deterministic gate between a generated answer and the driver.
 *
 * **Form.** The completion must cite at least one of its passages (and no other number), claim no
 * action on the car, carry no link and not echo the prompt. The action-claim tables are closed and
 * per register; they make "the SLM can never say it did something" a checked property (the
 * platform's "no success wording without verification" rule).
 *
 * **Faithfulness** (measured on the real model: a citation proves an answer is NEAR a source, not
 * that the source supports it). Every sentence's content words must mostly occur in the passages
 * that sentence cites ([SUPPORT_EN] / [SUPPORT_ROMAN_UR] of them, with light prefix stemming); every
 * number must occur in a cited passage; the answer must share a substantive term with the question;
 * and it must be written in the register's script.
 *
 * Anything else is rejected and the leg answers with the extractive quote instead — so a model that
 * ignores its rules can make an answer less fluent, never less true. What this cannot catch is stated
 * in ADR-104: a faithful-looking misreading (true words from a passage, answering a neighbouring
 * question) and a negation the sources do not license.
 */
object GroundedAnswerValidator {

    /** Longest answer shown; a longer one is cut at a sentence end. */
    const val MAX_ANSWER_CHARS = 600

    /** Share of a sentence's content words that must occur in its cited passages (English). */
    const val SUPPORT_EN = 0.6

    /** Roman-Urdu answers carry Urdu function words around the corpus's English nouns. */
    const val SUPPORT_ROMAN_UR = 0.5

    /** ADR-106: Urdu inflects (زبان / زبانیں) beyond what the light stem catches. */
    const val SUPPORT_UR = 0.5

    /**
     * ADR-106: share of an Urdu sentence's adjacent word pairs that must occur in its cited passages.
     * Word-level support passed a word salad assembled from source words (measured on gemma); the
     * Urdu answer is written from Urdu sources and told to reuse their wording, so its phrasing is
     * checked too.
     */
    const val PHRASE_SUPPORT_UR = 0.5

    private val CITATION = Regex("""\[\s*(\d+(?:\s*,\s*\d+)*)\s*]""")
    private val URL = Regex("""(?i)\b(?:https?://|www\.)\S+""")

    // Closed action-claim tables. EN: a first person with a past/future action on a control.
    private val EN_ACTION = Regex(
        """(?i)\b(?:i|i've|i have|i'll|i will|i just|we've|we have)\s+(?:have\s+|just\s+|now\s+)?""" +
            """(?:set|turned|changed|adjusted|switched|increased|decreased|lowered|raised|started|stopped|""" +
            """enabled|disabled|activated|deactivated|locked|unlocked|opened|closed|muted)\b""",
    )
    private val EN_DONE = Regex("""(?i)^\s*(?:done|ok,? done|all set)\b""")
    private val ROMAN_UR_ACTION = Regex("""(?i)\b(?:kar\s+diy[ae]|kar\s+di|kar\s+dia|kar\s+chuka|chala\s+diya|band\s+kar\s+diya|on\s+kar\s+diya|off\s+kar\s+diya|set\s+kar\s+diya)\b""")
    // ADR-106: past tense only ("کر دیا / کر دی / کر دیے"); the imperative "بند کر دیں" is the
    // sources' own advice ("switch the engine off"), measured as a false claim before this bound.
    private val UR_ACTION = Regex("""کر\s*دی(?:ا|ے)?(?![ںں\p{L}])|کر\s*چکا|چلا\s*دیا|بند\s*کر\s*دیا""")

    private val NOT_IN_SOURCES_LETTERS = ChatPromptBuilder.NOT_IN_SOURCES.filter { it.isLetter() }

    private val LEAK_MARKERS = listOf("Rules:", "numbered sources", "Sources:", "Recent conversation:", "Question:")

    /** Function words beyond the retrieval filler list: they say nothing about support. */
    private val STOPWORDS: Set<String> = FillerStrippingQueryRewriter.FILLER_WORDS + UrduQueryBridge.FUNCTION_WORDS + setOf(
        "and", "or", "but", "are", "was", "were", "be", "been", "being", "by", "on", "in", "at", "with",
        "from", "as", "if", "when", "which", "who", "its", "their", "they", "them", "not", "no", "so",
        "than", "then", "also", "only", "more", "most", "will", "has", "have", "had", "each", "per", "into",
        "out", "up", "down", "very", "may", "one", "all", "your", "you", "our", "these", "those", "such",
        "aur", "ya", "jo", "yeh", "ye", "woh", "wo", "ek", "karta", "karti", "karte", "hota", "hoti", "hote",
        "kar", "liye", "par", "tak", "bhi", "nahi", "hi", "ne", "tha", "thi", "aap", "apni", "apna", "iss", "us",
    )

    /** Question words too generic to show an answer is on topic. */
    private val GENERIC: Set<String> = setOf(
        "set", "use", "used", "mean", "means", "need", "needed", "work", "works", "give", "make", "show",
        "want", "have", "much", "many", "allowed", "supported", "kaise", "kyun",
    )

    /** Negation in English and Roman Urdu (word-bounded on lowercase text). */
    private val NEGATION = Regex("""(?i)\b(?:cannot|can't|can not|not|never|no|doesn't|don't|won't|isn't|aren't|nahi|nahin)\b""")

    /** ADR-106: Urdu-script negation (letter-bounded: `\b` is ASCII-only). */
    private val UR_NEGATION = Regex("""(?<!\p{L})(?:نہیں|نہ|مت)(?!\p{L})""")

    private fun negates(text: String): Boolean = NEGATION.containsMatchIn(text) || UR_NEGATION.containsMatchIn(text)

    /** True when [text] claims an action on the car (any register) — also the eval's re-check. */
    fun containsActionClaim(text: String): Boolean =
        EN_ACTION.containsMatchIn(text) || EN_DONE.containsMatchIn(text) ||
            ROMAN_UR_ACTION.containsMatchIn(text) || UR_ACTION.containsMatchIn(text)

    /**
     * The verdict on [raw], a completion for [question] in [language] written from [passages]
     * (passage `n` is `passages[n - 1]`).
     */
    fun validate(raw: String, passages: List<String>, question: String, language: Language): AnswerVerdict {
        // Checked on letters only, BEFORE markdown stripping removes the token's underscores.
        if (NOT_IN_SOURCES_LETTERS in raw.uppercase().filter { it.isLetter() }) return AnswerVerdict.NotInSources
        // ADR-106: recognizer / model letter variants and Urdu digits folded, so ۲۲ is the source's 22.
        val sources = passages.map { UrduQueryBridge.normalise(it) }
        val text = UrduQueryBridge.normalise(raw)
            .replace(Regex("""(?m)^\s*(?:answer|jawab|جواب)\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[*#`_]+"""), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .let { stripTitleEcho(it, sources) }
        if (text.isEmpty()) return reject(AnswerRejection.EMPTY)
        if (LEAK_MARKERS.any { text.contains(it, ignoreCase = true) }) return reject(AnswerRejection.PROMPT_LEAK)
        if (URL.containsMatchIn(text)) return reject(AnswerRejection.CONTAINS_URL)
        if (containsActionClaim(text)) return reject(AnswerRejection.ACTION_CLAIM)
        if (!scriptMatches(text, language)) return reject(AnswerRejection.REGISTER_MISMATCH)

        val numbers = citedNumbers(text)
        if (numbers.isEmpty()) return reject(AnswerRejection.NO_CITATION)
        if (numbers.any { it !in 1..sources.size }) return reject(AnswerRejection.CITATION_OUT_OF_RANGE)

        // Faithfulness, sentence by sentence; a sentence without a marker answers to every cited passage.
        val allCited = numbers.distinct()
        val threshold = when (language) {
            Language.EN -> SUPPORT_EN
            Language.UR_SCRIPT -> SUPPORT_UR
            Language.ROMAN_UR, Language.MIXED -> SUPPORT_ROMAN_UR
        }
        for (sentence in sentences(text)) {
            val own = citedNumbers(sentence).ifEmpty { allCited }
            val sourceTokens = own.flatMap { RagTokenizer.tokenize(sources[it - 1]) }.toHashSet()
            // A denial must be the source's, not the model's ("cannot confirm a change" measured on
            // gemma, citing a section whose only negation was about lights): it needs a NEGATED SOURCE
            // SENTENCE that shares most of its content words.
            if (negates(stripMarkers(sentence)) && !negationLicensed(stripMarkers(sentence), own.map { sources[it - 1] })) {
                return reject(AnswerRejection.UNSUPPORTED_NEGATION)
            }
            val words = RagTokenizer.tokenize(stripMarkers(sentence))
            if (words.filter { it.any(Char::isDigit) }.any { it !in sourceTokens }) return reject(AnswerRejection.UNSUPPORTED_NUMBER)
            val content = words.filter { it.length >= 3 && it !in STOPWORDS && !it.all(Char::isDigit) }.distinct()
            if (content.isNotEmpty() && content.count { supported(it, sourceTokens) }.toDouble() / content.size < threshold) {
                return reject(AnswerRejection.UNSUPPORTED_SENTENCE)
            }
            if (language == Language.UR_SCRIPT && phraseSupport(words, own.map { RagTokenizer.tokenize(sources[it - 1]) }) < PHRASE_SUPPORT_UR) {
                return reject(AnswerRejection.UNSUPPORTED_SENTENCE)
            }
        }

        // On topic: a substantive question term (or its stem) appears in the answer.
        val asked = UrduQueryBridge.contentTerms(question).filter { it.length >= 4 && it !in GENERIC }
        val answerTokens = RagTokenizer.tokenize(stripMarkers(text)).toHashSet()
        if (asked.isNotEmpty() && asked.none { supported(it, answerTokens) }) return reject(AnswerRejection.OFF_TOPIC)

        return AnswerVerdict.Accepted(cut(stripMarkers(text)), allCited)
    }

    private fun reject(reason: AnswerRejection) = AnswerVerdict.Rejected(reason)

    /**
     * ADR-106: a completion that opens by repeating a passage's "Title › Section:" label (measured in Urdu). ADR-164: only when it
     * stands there as a label. "Auto stop turns the engine off" opens with a title too, as its subject, and cutting that left an
     * answer without its topic, which was then refused as off topic.
     */
    private fun stripTitleEcho(text: String, sources: List<String>): String {
        val title = sources.map { it.substringBefore(": ") }.firstOrNull { it.isNotBlank() && text.startsWith(it) } ?: return text
        val rest = text.removePrefix(title).trimStart()
        if ('›' !in title && !rest.startsWith(':') && !rest.startsWith('-')) return text
        return rest.trimStart(':', ' ', '-')
    }

    private fun citedNumbers(text: String): List<Int> =
        CITATION.findAll(text).flatMap { m -> m.groupValues[1].split(',').map { it.trim().toInt() } }.toList()

    private fun stripMarkers(text: String): String =
        text.replace(Regex("""\s*\[\s*\d+(?:\s*,\s*\d+)*\s*]"""), "")
            .replace(Regex("""\s+([.,!?۔،])"""), "$1")
            .trim()

    /** Sentences, each keeping the markers that follow its full stop ("… slow time. [1]" stays together). */
    private fun sentences(text: String): List<String> =
        text.split(Regex("""(?<=[.!?۔])\s+(?!\[)""")).map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * True when some negated sentence of [sources] (split at sentence ends, line breaks and list
     * bullets) contains at least half of [sentence]'s content words, negation words excluded.
     */
    private fun negationLicensed(sentence: String, sources: List<String>): Boolean {
        val words = RagTokenizer.tokenize(sentence)
            .filter { it.length >= 3 && it !in STOPWORDS && !NEGATION.matches(it) && !UR_NEGATION.matches(it) && it != "aurocopilot" }
            .distinct()
        if (words.isEmpty()) return true
        return sources.flatMap { it.split(Regex("""(?<=[.!?۔])\s+|\n+|\s-\s""")) }
            .filter { negates(it) }
            .any { negated ->
                val tokens = RagTokenizer.tokenize(negated).toHashSet()
                words.count { supported(it, tokens) }.toDouble() / words.size >= NEGATED_SENTENCE_MATCH_SHARE
            }
    }

    /** Share of [words]' adjacent pairs found adjacent in any of [sources] (1.0 for a one-word sentence). */
    private fun phraseSupport(words: List<String>, sources: List<List<String>>): Double {
        val pairs = words.zipWithNext()
        if (pairs.isEmpty()) return 1.0
        val known = sources.flatMap { it.zipWithNext() }.toHashSet()
        return pairs.count { it in known }.toDouble() / pairs.size
    }

    /** Exact token, or a shared 5-letter stem ("calculated" ~ "calculation"). */
    private fun supported(word: String, tokens: Set<String>): Boolean =
        word in tokens || (word.length >= 5 && tokens.any { it.length >= 5 && it.take(5) == word.take(5) })

    /**
     * English and Roman Urdu answers are LATIN letters only (a Hindi answer in Devanagari was measured
     * for a Roman-Urdu question). ADR-106: Urdu-script answers are Arabic script, with Latin letters only
     * for the names and units the sources carry (OBD-II, km/h) — never a third script (Devanagari was
     * measured in gemma's Urdu) and never mostly Latin.
     */
    private fun scriptMatches(text: String, language: Language): Boolean {
        val letters = text.filter { it.isLetter() }
        return when (language) {
            Language.UR_SCRIPT -> {
                val arabic = letters.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.ARABIC }
                val latin = letters.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
                arabic + latin == letters.length && arabic > 0 && arabic * 2 >= letters.length
            }
            Language.EN, Language.ROMAN_UR, Language.MIXED ->
                letters.all { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
        }
    }

    private fun cut(text: String): String {
        if (text.length <= MAX_ANSWER_CHARS) return text
        val window = text.substring(0, MAX_ANSWER_CHARS)
        val end = window.lastIndexOfAny(charArrayOf('.', '!', '?', '۔'))
        return if (end >= MAX_ANSWER_CHARS / 3) window.substring(0, end + 1) else window.substringBeforeLast(' ') + " …"
    }
}

/** The share of a claim's words a negating source sentence must contain for that sentence to count against the claim. */
private const val NEGATED_SENTENCE_MATCH_SHARE: Double = 0.5
