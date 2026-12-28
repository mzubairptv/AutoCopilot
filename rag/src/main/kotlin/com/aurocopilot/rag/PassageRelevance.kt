package com.aurocopilot.rag

import kotlin.math.ln

/**
 * How well one passage covers a question, both in `[0, 1]`. It says what the passage talks about, never
 * whether it is true.
 *
 * Two measures, because they answer two questions. [coverage] decides WHETHER a passage may be used at all
 * and counts every content term the same. [grade] decides WHICH passage comes first.
 */
interface PassageRelevance {
    fun coverage(question: String, passage: String): Double

    fun grade(question: String, passage: String): Double = coverage(question, passage)

    companion object {
        /** Every content term counts the same and must match exactly (the rule before ADR-161). */
        val TERM_COVERAGE: PassageRelevance = object : PassageRelevance {
            override fun coverage(question: String, passage: String): Double =
                UrduQueryBridge.coverage(question, UrduQueryBridge.tokensOf(passage))
        }
    }
}

/**
 * ADR-161: relevance measured against a corpus, deterministic and model-free.
 *
 *  - English word forms meet in both measures ([wordForm]): "range" is covered by "ranges".
 *  - In [grade] a term weighs what it tells apart (inverse document frequency), so for "what does an amber
 *    warning light mean" a passage that says "warning light" but not "amber" comes second.
 *
 * The weights stay out of [coverage] on purpose. Measured on the held-out questions: with weights in the
 * gate, one everyday word the documents never use ("worked", "zaroori") was the heaviest word of the
 * question, and questions the documents do answer were refused (27 right fell to 22).
 *
 * A diagnostic code is left out of both: no section names individual codes, and the knowledge leg already
 * turns such a question into one about the structure of codes.
 */
class CorpusRelevance(sectionTexts: List<String>) : PassageRelevance {

    private val sectionCount = sectionTexts.size
    private val documentFrequency: Map<String, Int> = HashMap<String, Int>().apply {
        sectionTexts.forEach { text -> formsOf(text).forEach { merge(it, 1, Int::plus) } }
    }

    override fun coverage(question: String, passage: String): Double = share(question, passage) { 1.0 }

    override fun grade(question: String, passage: String): Double = share(question, passage, ::weight)

    /** The better of the two views of the question (as written, or bridged to English), as ADR-106 set it. */
    private fun share(question: String, passage: String, weigh: (String) -> Double): Double {
        val present = formsOf(passage)
        return listOf(UrduQueryBridge.contentTerms(question), UrduQueryBridge.englishTerms(question)).maxOf { terms ->
            val forms = terms.filterNot { it in QUESTION_WORDS || CODE.matches(it) }.map { wordForm(it) }.distinct()
            if (forms.isEmpty()) 0.0 else forms.filter { it in present }.sumOf(weigh) / forms.sumOf(weigh)
        }
    }

    private fun weight(form: String): Double {
        val df = documentFrequency[form] ?: 0
        return ln(1.0 + (sectionCount - df + 0.5) / (df + 0.5))
    }

    companion object {
        private val CODE = Regex("[pbcu][0-3][0-9a-f]{3}")

        /** English function and question words that the frozen filler set of ADR-044 does not hold. */
        internal val QUESTION_WORDS: Set<String> = setOf(
            "which", "who", "when", "where", "why", "are", "was", "were", "be", "been", "am", "has", "have", "had", "will",
            "in", "on", "at", "by", "with", "from", "and", "or", "not", "if", "than", "then", "as", "so", "your", "our",
            "its", "mean", "means", "meaning", "s", "t", "matlab", "kaise", "kyun", "ye", "yeh",
        )

        /** The distinct word forms of [text], normalised as retrieval normalises it. */
        internal fun formsOf(text: String): Set<String> =
            UrduQueryBridge.tokensOf(text).mapTo(HashSet()) { wordForm(it) }

        /**
         * A light English plural fold: "ranges" and "range", "batteries" and "battery". Only plurals: folding
         * -ed and -ing would merge words that differ here ("setting", "set"). Urdu and short words are kept.
         */
        fun wordForm(token: String): String = when {
            token.length < 4 || !token.all { it in 'a'..'z' } -> token
            token.endsWith("ies") && token.length > 4 -> token.dropLast(3) + "y"
            token.endsWith("sses") || token.endsWith("shes") || token.endsWith("ches") || token.endsWith("xes") -> token.dropLast(2)
            token.endsWith("ss") || token.endsWith("us") || token.endsWith("is") -> token
            token.endsWith("s") -> token.dropLast(1)
            else -> token
        }
    }
}

/**
 * ADR-161: the second search's question. The content terms, each with the other forms the corpus writes it
 * in ("range" becomes "range ranges"), so the unchanged word index can find them.
 */
class WordFormQueryRewriter(sectionTexts: List<String>) : QueryRewriter {

    private val spellings: Map<String, List<String>> = sectionTexts
        .flatMapTo(HashSet()) { UrduQueryBridge.tokensOf(it) }
        .groupBy { CorpusRelevance.wordForm(it) }
        .mapValues { (_, words) -> words.sorted() }

    override fun rewrite(query: String): String {
        val terms = FillerStrippingQueryRewriter.contentTerms(query).filterNot { it in CorpusRelevance.QUESTION_WORDS }
        if (terms.isEmpty()) return query
        return terms.flatMap { listOf(it) + spellings[CorpusRelevance.wordForm(it)].orEmpty() }.distinct().joinToString(" ")
    }
}
