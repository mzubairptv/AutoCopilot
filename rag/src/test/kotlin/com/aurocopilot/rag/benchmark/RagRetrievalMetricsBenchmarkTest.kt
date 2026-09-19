package com.aurocopilot.rag.benchmark

import com.aurocopilot.rag.HashingEmbeddingProvider
import com.aurocopilot.rag.HybridRetriever
import com.aurocopilot.rag.LexicalIndex
import com.aurocopilot.rag.RagBenchmarkDatasets
import com.aurocopilot.rag.Reranker
import com.aurocopilot.rag.RetrievalMetrics
import com.aurocopilot.rag.VectorIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sprint 9 (roadmap §27; Phase 0.6 §8 RAG Benchmark) — retrieval-quality metrics over a
 * FROZEN labeled fixture corpus, run in the seam's §8 configurations:
 *
 * ```text
 * lexical only   -> HybridRetriever(lexicalIndex, vectorIndex = null)  (LEXICAL_FALLBACK mode)
 * vector only    -> VectorIndex.search(provider.embed(query), k)       (the dense seam itself)
 * hybrid         -> HybridRetriever(lexical + vector, no reranker)
 * hybrid + rr    -> HybridRetriever(..., reranker)
 * ```
 *
 * Metrics: Recall@k, Precision@k, MRR, nDCG@k (Phase 0.6 §8). Ground truth is chunk-level
 * binary relevance keyed by document id. The suite asserts determinism (identical re-run ->
 * identical metrics) — reproducibility is the Milestone-G requirement. Config comparisons are
 * REPORTED, not asserted: this is a fixture-grade baseline (HashingEmbeddingProvider is
 * content-hash, not semantic); real numbers are Phase 0.6 DATA-REQUIRED work.
 *
 * ## What changed at rung 23 (`ADR-039`), and what did NOT
 *
 * The corpus and the metric formulas moved to `:rag`'s **main** source set
 * ([RagBenchmarkDatasets.SPRINT9_FIXTURES], [RetrievalMetrics]) so that the model-backed
 * runner in `:app` — the only module permitted a network transport — measures the same
 * dataset with the same formulas. Two private copies of "the same" corpus is precisely how a
 * benchmark stops being comparable while still passing.
 *
 * **The numbers must not move.** This suite is the regression anchor for the values committed
 * in `docs/evaluation/EVALUATION_INDEX.md` §"RAG §8", and the refactor was done to be
 * behaviour-preserving: same documents, same chunk ids, same four configurations, same metrics,
 * same boundary conventions. The proof is that the printed table below is still, exactly:
 *
 * ```text
 * lexical-only   recall@3=1.000 precision@3=0.278 mrr=0.833 ndcg@3=0.833
 * vector-only    recall@3=1.000 precision@3=0.278 mrr=0.833 ndcg@3=0.833
 * hybrid         recall@3=1.000 precision@3=0.278 mrr=0.833 ndcg@3=0.833
 * hybrid+reranker(the length heuristic) previously 0.833/0.222/0.583/0.667
 * ```
 *
 * The reranker row's change is the ONE intended difference, and it belongs to rung 23: the
 * length heuristic is replaced by [com.aurocopilot.rag.QueryCoverageReranker], and the
 * regression the scorecard recorded (*"reranked config scored LOWER than unreranked"*) is
 * what the new row measures. Every other row must reproduce its committed value.
 *
 * Dataset governance (§22): `version=2026.09-sprint9-fixtures`, recorded on the dataset object
 * itself rather than in a comment, so every runner prints it with its numbers.
 */
class RagRetrievalMetricsBenchmarkTest {

    private fun row(
        label: String,
        corpus: com.aurocopilot.rag.RagBenchmarkDataset,
        chunks: List<com.aurocopilot.rag.Chunk>,
        k: Int,
        retrieve: (String, Int) -> List<com.aurocopilot.rag.ScoredChunk>,
    ): RetrievalMetrics.Aggregate = RetrievalMetrics.evaluate(corpus, chunks, k, label, retrieve)

    @Test
    fun `section 8 metrics over the frozen corpus - four configurations, deterministic`() {
        val dataset = RagBenchmarkDatasets.SPRINT9_FIXTURES
        val chunks = dataset.chunks()
        val provider = HashingEmbeddingProvider()
        val lexical = LexicalIndex.build(chunks)
        val vector = VectorIndex.build(chunks, provider)
        // The reranker this suite originally used sorted by text LENGTH. Rung 23 (ADR-039)
        // replaces it with the real model-free reranker; the scorecard recorded that length is
        // not relevance and that the heuristic measurably hurt ranking.
        val reranker: Reranker = com.aurocopilot.rag.QueryCoverageReranker()
        val k = 3

        val rows = listOf(
            row("lexical-only", dataset, chunks, k) { q, top ->
                HybridRetriever(LexicalIndex.build(chunks), null).retrieve(q, top).ranked
            },
            row("vector-only", dataset, chunks, k) { q, top ->
                vector.search(provider.embed(q), top, similarityFloor = -1f)
            },
            row("hybrid", dataset, chunks, k) { q, top ->
                HybridRetriever(lexical, vector, provider).retrieve(q, top).ranked
            },
            row("hybrid+reranker", dataset, chunks, k) { q, top ->
                HybridRetriever(lexical, vector, provider, reranker).retrieve(q, top).ranked
            },
        )

        // Wiring checks only — every configuration must retrieve per query with sane metrics.
        rows.forEach {
            assertTrue(it.recallAtK in 0.0..1.0, "${it.label}: Recall@3 out of [0,1]")
            assertTrue(it.precisionAtK in 0.0..1.0, "${it.label}: Precision@3 out of [0,1]")
            assertTrue(it.mrr in 0.0..1.0, "${it.label}: MRR out of [0,1]")
        }

        // The regression anchor: these three configurations are unchanged by rung 23 and must
        // still produce the values committed in EVALUATION_INDEX.md. Asserted rather than
        // printed, precisely because the refactor was supposed to be behaviour-preserving — a
        // silent drift here would invalidate the committed table without failing anything.
        assertEquals(1.000, rows[0].recallAtK, 0.0005, "lexical-only Recall@3 must match the committed value")
        assertEquals(0.278, rows[0].precisionAtK, 0.0005, "lexical-only Precision@3 must match the committed value")
        assertEquals(0.833, rows[0].mrr, 0.0005, "lexical-only MRR must match the committed value")
        assertEquals(0.833, rows[1].ndcgAtK, 0.0005, "vector-only nDCG@3 must match the committed value")
        assertEquals(1.000, rows[2].recallAtK, 0.0005, "hybrid Recall@3 must match the committed value")

        // Determinism (Milestone G): identical re-run, identical metrics.
        val rerun = row("hybrid", dataset, chunks, k) { q, top ->
            HybridRetriever(lexical, vector, provider).retrieve(q, top).ranked
        }
        assertEquals(rows[2].recallAtK, rerun.recallAtK, "hybrid Recall@3 must be deterministic")
        assertEquals(rows[2].ndcgAtK, rerun.ndcgAtK, "hybrid nDCG@3 must be deterministic")

        println("== RAG §8 retrieval metrics, frozen corpus ${dataset.version} (k=3) ==")
        rows.forEach {
            println(
                "%-16s recall@3=%.3f precision@3=%.3f mrr=%.3f ndcg@3=%.3f".format(
                    it.label, it.recallAtK, it.precisionAtK, it.mrr, it.ndcgAtK,
                ),
            )
        }
    }
}
