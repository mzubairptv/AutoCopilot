package com.aurocopilot.rag

/**
 * Deterministic **lexical** reranker (Phase 0.4 §4's rerank step) that scores by evidence
 * BM25 and vector cosine both ignore: how much of the QUERY'S CONTENT TERMS the candidate actually
 * covers, and whether the matched terms sit near each other. Function words are not terms to cover
 * (ADR-149): the filter is [FillerStrippingQueryRewriter.FILLER_WORDS], the same frozen set corrective
 * retrieval and the knowledge leg's citation gate already score with.
 *
 * ## Why these two signals
 *
 * Fusion order is produced by Reciprocal Rank Fusion over a lexical and a dense list. That
 * order is rank-based, so it is blind to two things a reader would notice immediately:
 *
 * - **Coverage** — a chunk matching all four query terms is a different answer from one
 *   matching a single high-idf term, and RRF cannot see the difference.
 * - **Proximity** — `"seat ventilation"` as adjacent words is stronger evidence than the two
 *   words landing in unrelated sentences, and neither BM25 nor cosine is positional.
 *
 * ## What this is NOT
 *
 * This is not the OPEN reranker cell being filled. Phase 0.4 §27's reranker entry stays
 * `OPEN — MODEL BENCHMARK`: a real reranker is a cross-encoder that scores query and passage
 * *jointly*, and no lexical signal can substitute for that. What this provides is the same
 * thing [TermVectorEmbeddingProvider] provides for the dense half — a real, honest
 * **baseline** with actual signal (the fixture it replaces scored by text LENGTH, which is
 * anti-correlated with relevance and measurably made ranking worse).
 *
 * ## The weights are fixed a priori, deliberately
 *
 * [COVERAGE_WEIGHT], [PROXIMITY_WEIGHT] and [PRIOR_WEIGHT] were chosen from the stated
 * principle above — coverage dominates, proximity refines, the incoming fusion order breaks
 * near-ties — and were **not** tuned against any benchmark set. Tuning three weights over a
 * six-query fixture would fit the fixture, not the problem, and the resulting numbers would
 * be uninterpretable. Any tuning belongs to the model-benchmark work, on a real corpus. The term
 * filter is likewise not tuned: it reuses the existing frozen filler set unchanged (ADR-149).
 */
class QueryCoverageReranker(
    private val coverageWeight: Double = COVERAGE_WEIGHT,
    private val proximityWeight: Double = PROXIMITY_WEIGHT,
    private val priorWeight: Double = PRIOR_WEIGHT,
) : Reranker {

    init {
        require(coverageWeight >= 0.0 && proximityWeight >= 0.0 && priorWeight >= 0.0) {
            "QueryCoverageReranker weights must be non-negative"
        }
        require(coverageWeight + proximityWeight + priorWeight > 0.0) {
            "QueryCoverageReranker needs at least one non-zero weight"
        }
    }

    override fun rerank(query: String, candidates: List<ScoredChunk>): List<ScoredChunk> {
        if (candidates.isEmpty()) return candidates
        // ADR-149: coverage and proximity are measured over the question's CONTENT terms. A function word
        // ("the", "is", "how") says nothing about relevance (FillerStrippingQueryRewriter's frozen set), yet it
        // counted as a term to cover: "How is the idle time calculated?" ranked the app overview first while
        // "How is idle time calculated?" ranked trip metrics first (CI 44873110562, clip mix-q-idle).
        // A question of filler words only keeps every term, as before.
        val queryTerms = FillerStrippingQueryRewriter.contentTerms(query).ifEmpty { RagTokenizer.tokenize(query).distinct() }
        if (queryTerms.isEmpty()) return candidates

        // Normalize the incoming score by the best one IN THIS CANDIDATE SET, so the prior is
        // comparable across fusion (tiny RRF values) and BM25 (unbounded) alike.
        val maxPrior = candidates.maxOf { it.score.toDouble() }
        val priorScale = if (maxPrior > 0.0) maxPrior else 1.0

        return candidates
            .map { candidate ->
                val textTerms = RagTokenizer.tokenize(candidate.chunk.text)
                val coverage = coverage(queryTerms, textTerms)
                val proximity = proximity(queryTerms, textTerms)
                val prior = candidate.score.toDouble() / priorScale
                candidate.copy(
                    score = (
                        coverageWeight * coverage +
                            proximityWeight * proximity +
                            priorWeight * prior
                        ).toFloat(),
                )
            }
            // Total order: score, then chunk id. Without the id tiebreak two equal-scoring
            // chunks would keep input order, which is deterministic but not reproducible from
            // the values alone.
            .sortedWith(compareByDescending<ScoredChunk> { it.score }.thenBy { it.chunk.chunkId })
    }

    /** Share of the distinct content terms (ADR-149) present in the candidate: 1.0 = every term matched. */
    private fun coverage(queryTerms: List<String>, textTerms: List<String>): Double {
        val present = textTerms.toHashSet()
        return queryTerms.count { it in present }.toDouble() / queryTerms.size
    }

    /**
     * Proximity of the matched query terms: `matched / window`, where `window` is the length of
     * the SMALLEST span of the candidate containing all matched query terms. Adjacent matches
     * in a short phrase therefore score near 1.0, and matches scattered across a long chunk
     * score low. Returns 0.0 when fewer than two query terms are present — one term has no
     * span to be near anything.
     */
    private fun proximity(queryTerms: List<String>, textTerms: List<String>): Double {
        val wanted = queryTerms.toHashSet()
        val positions = HashMap<String, MutableList<Int>>()
        textTerms.forEachIndexed { index, term ->
            if (term in wanted) positions.getOrPut(term) { mutableListOf() }.add(index)
        }
        val matched = positions.keys.size
        if (matched < 2) return 0.0

        // Smallest window containing at least one occurrence of every matched term. Sliding
        // window over the positions of all matched terms: O(n log n), deterministic.
        val allPositions = positions.entries
            .flatMap { (term, at) -> at.map { it to term } }
            .sortedBy { it.first }
        val needed = matched
        val counts = HashMap<String, Int>()
        var best: Int? = null
        var left = 0
        for (right in allPositions.indices) {
            counts.merge(allPositions[right].second, 1, Int::plus)
            while (counts.size == needed) {
                val window = allPositions[right].first - allPositions[left].first + 1
                if (best == null || window < best) best = window
                val leftTerm = allPositions[left].second
                val remaining = counts.getValue(leftTerm) - 1
                if (remaining == 0) counts.remove(leftTerm) else counts[leftTerm] = remaining
                left += 1
            }
        }
        val window = best ?: return 0.0
        return matched.toDouble() / window.toDouble()
    }

    companion object {
        /** Coverage dominates: an answer that misses query terms is wrong before it is distant. */
        const val COVERAGE_WEIGHT = 0.6
        /** Proximity refines: adjacency is evidence, but weaker than coverage. */
        const val PROXIMITY_WEIGHT = 0.3
        /** The fusion order breaks near-ties; it must not outvote lexical evidence. */
        const val PRIOR_WEIGHT = 0.1
    }
}
