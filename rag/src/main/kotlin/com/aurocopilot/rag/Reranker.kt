package com.aurocopilot.rag

/**
 * Reranker port (Phase 0.4 §4 pipeline step). The reranking MODEL is OPEN (Phase 0.4
 * §27 "OPEN — MODEL BENCHMARK: reranker") — the port exists so the pipeline shape is
 * real while the model decision stays unmade. An UNBOUND reranker (null) is a valid
 * configuration: candidate-fusion order is the deterministic fallback, and a reranker
 * that THROWS at runtime is likewise mapped back to fusion order with a disclosure
 * (Phase 0.4 §21 degradation discipline).
 */
fun interface Reranker {
    fun rerank(query: String, candidates: List<ScoredChunk>): List<ScoredChunk>
}
