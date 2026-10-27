package com.aurocopilot.rag

/**
 * Corrective retrieval (offline-adapted CRAG), ADR-044. CRAG's published shape is:
 * evaluate whether the retrieved evidence can answer the query; if not, rewrite the query and
 * retrieve again; fall back to a broader source when both fail. The web-fallback half does not
 * exist here — the platform is fully local (ADR-005), so the corrective loop is bounded by the
 * same corpus: a weak first pass triggers ONE deterministic rewrite-and-re-retrieve, and the
 * better of the two passes wins. Whatever still fails stays an explicit NO_RESULTS /
 * LOW_RELEVANCE (Phase 0.4 §21) — the loop can change WHAT is retrieved, never whether a miss
 * is disclosed.
 *
 * Everything here is deterministic and model-free, mirroring the [QueryCoverageReranker]
 * posture: a real (model-backed) evaluator is a Phase 0.6 model-benchmark cell, not a
 * prerequisite for the loop's mechanics.
 */

/**
 * Scores whether the retrieved evidence can plausibly answer the query, in `[0, 1]`. This is
 * the CRAG "retrieval evaluator", reduced to a deterministic signal: the share of the query's
 * content terms (filler words excluded via [QueryRewriter]) that appear anywhere in the
 * evidence text. It is deliberately NOT a semantic judgment — a paraphrase with no term
 * overlap scores 0.0 — and that limitation is why the loop keeps the better pass instead of
 * trusting the evaluator absolutely.
 */
fun interface RetrievalQualityEvaluator {
    fun evaluate(query: String, evidence: List<RetrievedEvidence>): Double
}

/** The deterministic default evaluator: term coverage over the union of the evidence texts. */
class TokenCoverageQualityEvaluator : RetrievalQualityEvaluator {
    override fun evaluate(query: String, evidence: List<RetrievedEvidence>): Double {
        // ADR-106: an Urdu question is covered by an Urdu section as written, or by an English one
        // through the glossary — the better view counts (unknown Urdu words stay uncovered in both).
        if (evidence.isEmpty()) return 0.0
        val present = evidence.flatMap { UrduQueryBridge.tokensOf(it.text) }.toHashSet()
        return UrduQueryBridge.coverage(query, present)
    }
}

/**
 * Rewrites a query for a second retrieval attempt (the CRAG "query rewrite" step),
 * deterministically: interrogative/filler/social vocabulary is stripped and the content
 * terms are re-joined. Voice-style queries ("what is the tire pressure kya batao",
 * "mujhe ac filter ke bare mein kuch batao") carry a large share of tokens that neither BM25
 * nor the coverage signals can match — the rewrite removes exactly that dead weight.
 *
 * The stopword set is FROZEN a priori, like the reranker weights: chosen from the stated
 * principle (interrogatives, politeness fillers, English/Roman-Urdu function words), never
 * tuned against a benchmark set — three weights over six queries would fit the fixture, not
 * the problem. Tuning belongs to a dataset-scale measurement.
 */
fun interface QueryRewriter {
    fun rewrite(query: String): String
}

/** Corrective retrieval's rewriter: keeps only the query's content terms (drops filler words); returns the query unchanged when nothing would change. */
class FillerStrippingQueryRewriter : QueryRewriter {
    override fun rewrite(query: String): String {
        val content = contentTerms(query)
        if (content.isEmpty()) return query
        val rewritten = content.joinToString(" ")
        return if (rewritten == query.trim()) query else rewritten
    }

    companion object {
        /**
         * The frozen filler vocabulary. Deliberately small and conservative: every word here
         * is a function word whose presence in a DOCUMENT says nothing about relevance.
         * Content words ("tire", "pressure", "filter", "ac") must never land in this set —
         * stripping one would manufacture a retrieval miss.
         */
        val FILLER_WORDS: Set<String> = setOf(
            // English interrogatives / auxiliaries / politeness / vagueness.
            "what", "whats", "is", "the", "a", "an", "of", "for", "to", "how", "do", "does",
            "did", "can", "could", "would", "should", "i", "you", "my", "me", "we", "it",
            "this", "that", "there", "isnt", "dont", "please", "tell", "about", "some",
            "any", "actually", "like", "just", "go", "thing", "things",
            // Roman-Urdu / Urdu function words (voice-first languages).
            "kya", "mujhe", "batao", "bata", "zara", "kuch", "ke", "bare", "mein", "main",
            "hai", "hain", "ka", "ki", "ko", "se", "meri", "mera", "wala", "wali",
        )

        /** Query terms with filler stripped — the shared signal behind rewrite and evaluation. */
        fun contentTerms(text: String): List<String> =
            RagTokenizer.tokenize(text).filterNot { it in FILLER_WORDS }.distinct()
    }
}
