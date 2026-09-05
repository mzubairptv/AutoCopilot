package com.aurocopilot.rag

import kotlin.math.ln

/**
 * One retrieved chunk with its retrieval score. Retrieval-mechanism-neutral: both the
 * lexical and the vector index produce these, and fusion/reranking consume them.
 */
data class ScoredChunk(val chunk: Chunk, val score: Float)

/**
 * Local lexical index — BM25 over the corpus chunks (Phase 0.4 §5: lexical search is
 * half of the default HYBRID strategy; §5 "why both": warning-code identifiers, exact
 * property names, abbreviations, technical terminology are lexical strengths).
 *
 * Fully local and deterministic: an in-memory inverted index, no external search
 * library, no network (ADR-005; freeze rule 8).
 */
class LexicalIndex private constructor(private val docs: List<IndexedDoc>) {

    private data class IndexedDoc(val chunk: Chunk, val termFrequencies: Map<String, Int>, val length: Int)

    fun search(query: String, topK: Int): List<ScoredChunk> {
        require(topK > 0) { "topK must be > 0" }
        val queryTerms = RagTokenizer.tokenize(query)
        if (queryTerms.isEmpty() || docs.isEmpty()) return emptyList()

        val df = HashMap<String, Int>()
        for (term in queryTerms.toSet()) {
            var count = 0
            for (doc in docs) if (doc.termFrequencies.containsKey(term)) count++
            df[term] = count
        }

        val n = docs.size
        val scored = docs.mapNotNull { doc ->
            var score = 0.0
            for (term in queryTerms) {
                val tf = doc.termFrequencies[term] ?: continue
                val termDf = df[term] ?: 0
                val idf = ln(1.0 + (n - termDf + 0.5) / (termDf + 0.5))
                val tfNorm = (tf * (BM25_K1 + 1.0)) /
                    (tf + BM25_K1 * (1.0 - BM25_B + BM25_B * doc.length / avgLength))
                score += idf * tfNorm
            }
            if (score > 0.0) ScoredChunk(doc.chunk, score.toFloat()) else null
        }
        return scored.sortedByDescending { it.score }.take(topK)
    }

    val size: Int get() = docs.size

    companion object {
        private const val BM25_K1 = 1.5
        private const val BM25_B = 0.75

        fun build(chunks: List<Chunk>): LexicalIndex {
            val docs = chunks.map { chunk ->
                val terms = RagTokenizer.tokenize(chunk.text)
                val tf = HashMap<String, Int>()
                for (term in terms) tf.merge(term, 1, Int::plus)
                IndexedDoc(chunk, tf, terms.size)
            }
            return LexicalIndex(docs)
        }
    }

    private val avgLength: Double by lazy {
        if (docs.isEmpty()) 1.0 else docs.sumOf { it.length }.toDouble() / docs.size
    }
}
