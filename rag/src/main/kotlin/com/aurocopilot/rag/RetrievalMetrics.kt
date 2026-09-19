package com.aurocopilot.rag

import kotlin.math.log2

/**
 * Phase 0.6 §8 retrieval-quality metrics — Recall@k, Precision@k, MRR, nDCG@k over binary
 * document-level relevance.
 *
 * ## Why these are in `src/main`
 *
 * They are pure functions of a ranked list and a relevance set, and they have to be reachable
 * by **both** retrieval benchmark runners: the fixture-grade one in `:rag`'s JVM tests, and
 * the model-backed one in `:app`, which is the only module permitted a network transport
 * (`:rag` is pinned to pure Kotlin — Phase 0.2 Part 27). Duplicating the metric formulas in
 * the second runner would let the two drift and make cross-runner comparison meaningless,
 * which is the one thing a benchmark harness must never allow.
 *
 * ## Semantics are PRESERVED, not improved
 *
 * These functions reproduce the Sprint-9 implementations exactly, including their two
 * boundary conventions — `recallAtK` returns 1.0 for an empty relevance set, and
 * `precisionAtK` returns 1.0 for an empty ranking. Those are deliberate: an empty ground
 * truth means *"nothing should be retrieved"*, and retrieving nothing is then correct.
 * Changing them would silently move every committed number in
 * `docs/evaluation/EVALUATION_INDEX.md`, so any change here is a dataset-version-scale event,
 * not a cleanup.
 */
object RetrievalMetrics {

    /** Fraction of the relevant chunks that appear in the top [k]. */
    fun recallAtK(ranked: List<ScoredChunk>, relevant: Set<java.util.UUID>, k: Int): Double {
        if (relevant.isEmpty()) return 1.0 // nothing was expected — retrieving none is correct
        return ranked.take(k).count { it.chunk.chunkId in relevant }.toDouble() / relevant.size
    }

    /** Fraction of the top [k] slots that are relevant. */
    fun precisionAtK(ranked: List<ScoredChunk>, relevant: Set<java.util.UUID>, k: Int): Double {
        if (ranked.isEmpty()) return 1.0
        return ranked.take(k).count { it.chunk.chunkId in relevant }.toDouble() / k
    }

    /** Reciprocal rank of the first relevant chunk; 0.0 when none is retrieved at all. */
    fun mrr(ranked: List<ScoredChunk>, relevant: Set<java.util.UUID>): Double {
        val first = ranked.indexOfFirst { it.chunk.chunkId in relevant }
        return if (first < 0) 0.0 else 1.0 / (first + 1)
    }

    /** Standard nDCG@k with binary gains and the usual `log2(i+1)` discount. */
    fun ndcgAtK(ranked: List<ScoredChunk>, relevant: Set<java.util.UUID>, k: Int): Double {
        val gains = ranked.take(k).map { if (it.chunk.chunkId in relevant) 1.0 else 0.0 }
        val dcg = gains.mapIndexed { i, g -> if (i == 0) g else g / log2((i + 1).toDouble()) }.sum()
        val idealSize = minOf(relevant.size, k)
        val idcg = (0 until idealSize).sumOf { i -> if (i == 0) 1.0 else 1.0 / log2((i + 1).toDouble()) }
        return if (idcg <= 0.0) 0.0 else dcg / idcg
    }

    /** Mean metrics over a dataset's queries under one retrieval configuration. */
    data class Aggregate(
        val label: String,
        val recallAtK: Double,
        val precisionAtK: Double,
        val mrr: Double,
        val ndcgAtK: Double,
        val perQuery: List<QueryRow>,
    )

    /** One query's metrics — kept per-query so a mean can be inspected rather than trusted. */
    data class QueryRow(
        val query: String,
        val relevantCount: Int,
        val rankedCount: Int,
        val recallAtK: Double,
        val precisionAtK: Double,
        val mrr: Double,
        val ndcgAtK: Double,
    )

    /**
     * Runs [retrieve] for every query in [dataset] against [chunks] and averages the four
     * metrics. Kept in one place so every runner reports the same statistic over the same
     * ground truth; the per-query rows are returned too, because an average over six queries
     * hides whether a difference is across-the-board or one outlier.
     */
    fun evaluate(
        dataset: RagBenchmarkDataset,
        chunks: List<Chunk>,
        k: Int,
        label: String,
        retrieve: (String, Int) -> List<ScoredChunk>,
    ): Aggregate {
        require(k > 0) { "k must be > 0" }
        val chunkIdByDocumentId = dataset.chunkIdByDocumentId()
        val knownChunkIds = chunks.map { it.chunkId }.toSet()

        val perQuery = dataset.queries.map { labeled ->
            val relevant = labeled.relevantDocumentIds
                .mapNotNull { chunkIdByDocumentId[it] }
                .filter { it in knownChunkIds }
                .toSet()
            val ranked = retrieve(labeled.query, k)
            QueryRow(
                query = labeled.query,
                relevantCount = relevant.size,
                rankedCount = ranked.size,
                recallAtK = recallAtK(ranked, relevant, k),
                precisionAtK = precisionAtK(ranked, relevant, k),
                mrr = mrr(ranked, relevant),
                ndcgAtK = ndcgAtK(ranked, relevant, k),
            )
        }
        return Aggregate(
            label = label,
            recallAtK = perQuery.map { it.recallAtK }.average(),
            precisionAtK = perQuery.map { it.precisionAtK }.average(),
            mrr = perQuery.map { it.mrr }.average(),
            ndcgAtK = perQuery.map { it.ndcgAtK }.average(),
            perQuery = perQuery,
        )
    }
}
