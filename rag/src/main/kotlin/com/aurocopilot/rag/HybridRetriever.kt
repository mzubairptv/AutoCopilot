package com.aurocopilot.rag

/**
 * Hybrid retrieval (Phase 0.4 §5): lexical (BM25) + dense (embeddings) in parallel,
 * candidate fusion via Reciprocal Rank Fusion, then the optional reranker. Default
 * strategy per §5 / §27 DECIDED ("Hybrid lexical + dense retrieval is the default
 * architectural direction").
 *
 * Degradation is explicit (Phase 0.4 §21): when the vector index is absent, no
 * embedding provider is bound, or the provider fails at query time, retrieval continues
 * LEXICAL-ONLY and reports [HybridRetrievalMode.LEXICAL_FALLBACK] — never a silent
 * partial result.
 */
class HybridRetriever(
    private val lexicalIndex: LexicalIndex,
    private val vectorIndex: VectorIndex?,
    private val embeddingProvider: EmbeddingProvider? = null,
    private val reranker: Reranker? = null,
    private val candidatePool: Int = DEFAULT_CANDIDATE_POOL,
) {
    init {
        require(candidatePool > 0) { "candidatePool must be > 0" }
        // A vector index is useless without a provider — refuse the misconfiguration
        // instead of silently degrading at first query (fail-closed construction).
        require(vectorIndex == null || embeddingProvider != null) {
            "HybridRetriever: vectorIndex bound without an embeddingProvider — bind both or neither"
        }
    }

    enum class HybridRetrievalMode { HYBRID, LEXICAL_FALLBACK }

    data class HybridResult(
        val ranked: List<ScoredChunk>,
        val mode: HybridRetrievalMode,
        val degradations: List<String>,
    )

    fun retrieve(query: String, topK: Int): HybridResult {
        require(topK > 0) { "topK must be > 0" }
        val degradations = ArrayList<String>()

        val lexical = lexicalIndex.search(query, candidatePool)

        val dense: List<ScoredChunk> = when {
            vectorIndex == null -> {
                degradations.add("dense retrieval unavailable: no vector index bound — lexical-only retrieval")
                emptyList()
            }
            else -> {
                try {
                    val provider = requireNotNull(embeddingProvider) { "provider unbound" }
                    vectorIndex.search(provider.embed(query), candidatePool)
                } catch (failure: Exception) {
                    // Phase 0.4 §21: "Embedding failure → fall back to lexical retrieval".
                    degradations.add(
                        "dense retrieval unavailable (${failure::class.simpleName}: ${failure.message}) — " +
                            "lexical fallback per Phase 0.4 §21"
                    )
                    emptyList()
                }
            }
        }

        val mode = if (dense.isEmpty() && degradations.isNotEmpty()) {
            HybridRetrievalMode.LEXICAL_FALLBACK
        } else {
            HybridRetrievalMode.HYBRID
        }

        val fused = fuse(lexical, dense)
        val reranked = if (reranker != null && fused.isNotEmpty()) {
            try {
                reranker.rerank(query, fused)
            } catch (failure: Exception) {
                degradations.add("reranker failed (${failure::class.simpleName}) — fusion order kept")
                fused
            }
        } else {
            fused
        }
        return HybridResult(reranked.take(topK), mode, degradations)
    }

    /**
     * Reciprocal Rank Fusion: fused score = Σ 1/(RRF_K + rank_i) over each list the
     * chunk appears in. Deterministic; ties broken by chunk id for reproducibility.
     */
    private fun fuse(lexical: List<ScoredChunk>, dense: List<ScoredChunk>): List<ScoredChunk> {
        val scores = HashMap<java.util.UUID, Double>()
        val byId = HashMap<java.util.UUID, Chunk>()
        lexical.forEachIndexed { index, scored ->
            val id = scored.chunk.chunkId
            byId[id] = scored.chunk
            scores.merge(id, 1.0 / (RRF_K + index + 1), Double::plus)
        }
        dense.forEachIndexed { index, scored ->
            val id = scored.chunk.chunkId
            byId[id] = scored.chunk
            scores.merge(id, 1.0 / (RRF_K + index + 1), Double::plus)
        }
        return scores.entries
            .sortedWith(
                compareByDescending<Map.Entry<java.util.UUID, Double>> { it.value }
                    .thenBy { it.key }
            )
            .map { ScoredChunk(requireNotNull(byId[it.key]), it.value.toFloat()) }
    }

    companion object {
        const val DEFAULT_CANDIDATE_POOL = 20
        private const val RRF_K = 60
    }
}
