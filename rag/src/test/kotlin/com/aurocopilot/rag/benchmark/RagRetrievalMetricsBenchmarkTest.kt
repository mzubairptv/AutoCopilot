package com.aurocopilot.rag.benchmark

import com.aurocopilot.rag.Chunk
import com.aurocopilot.rag.DocumentMetadata
import com.aurocopilot.rag.HashingEmbeddingProvider
import com.aurocopilot.rag.HybridRetriever
import com.aurocopilot.rag.LexicalIndex
import com.aurocopilot.rag.Reranker
import com.aurocopilot.rag.ScoredChunk
import com.aurocopilot.rag.TrustLevel
import com.aurocopilot.rag.VectorIndex
import java.util.UUID
import kotlin.math.log2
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
 * binary relevance keyed by document id. The corpus is FROZEN (governance header, §22) and
 * the suite asserts determinism (identical re-run -> identical metrics) — reproducibility is
 * the Milestone-G requirement. Config comparisons are REPORTED, not asserted: this is a
 * fixture-grade baseline (HashingEmbeddingProvider is content-hash, not semantic); real
 * numbers are Phase 0.6 DATA-REQUIRED work.
 *
 * Dataset governance (§22): version=2026.09-sprint9-fixtures; collection=fixture-authored;
 * register=english; language=en; source=local_fixtures; split=train (6 queries, frozen);
 * difficulty=fixture.
 */
class RagRetrievalMetricsBenchmarkTest {

    private class Doc(val id: String, val category: String?, val text: String)

    private data class LabeledQuery(val query: String, val relevantDocIds: Set<String>)

    private data class ChunkedCorpus(val chunks: List<Chunk>, val queries: List<LabeledQuery>, val chunkByDocId: Map<String, Chunk>)

    /** One frozen document per topic; one chunk per document (the retrieval unit). */
    private fun frozenCorpus(): ChunkedCorpus {
        val docs = listOf(
            Doc("hvac-temp", "HVAC", "Set the temperature to 22 degrees inside the cabin using the climate control temperature setting."),
            Doc("ac-fan", "HVAC", "Turn on the recirculation and set the AC fan speed to high to cool the cabin quickly."),
            Doc("eco", "HVAC", "ECO mode saves fuel by reducing the compressor load of the climate system."),
            Doc("seat-vent", "COMFORT", "Seat ventilation cools the seat cushions with built in air channels."),
            Doc("audio", "AUDIO", "Increase the media volume of the infotainment audio system."),
            Doc("battery", "UNSUPPORTED_FEATURE", "Charge the electric battery to 80 percent at the fast charging station."),
        )
        val chunkByDocId: Map<String, Chunk> = docs.associate { doc ->
            doc.id to Chunk(
                documentId = UUID.nameUUIDFromBytes("doc-${doc.id}".toByteArray()),
                chunkId = UUID.nameUUIDFromBytes("chunk-${doc.id}".toByteArray()),
                text = doc.text,
                metadata = DocumentMetadata(
                    vehicleScope = null,
                    category = doc.category,
                    language = "en",
                    documentVersion = "1.0",
                    sourceType = "local_corpus",
                    trustLevel = TrustLevel.PROJECT_AUTHORED,
                    publicationDate = null,
                ),
            )
        }
        val queries = listOf(
            LabeledQuery("set the temperature to 22", setOf("hvac-temp")),
            LabeledQuery("turn on recirculation and fan", setOf("ac-fan")),
            LabeledQuery("what is eco mode", setOf("eco")),
            LabeledQuery("cool my seat", setOf("seat-vent")),
            LabeledQuery("turn the volume up", setOf("audio")),
            // Deliberately UNSUPPORTED on this vehicle — ground truth is empty (no doc
            // should be retrieved as a basis for action).
            LabeledQuery("charge the battery to 80 percent", emptySet()),
        )
        return ChunkedCorpus(chunkByDocId.values.toList(), queries, chunkByDocId)
    }

    // ------------------------------------------------------------- §8 metrics

    private fun relevantChunkIds(corpus: ChunkedCorpus, docIds: Set<String>): Set<UUID> =
        docIds.mapNotNull { id -> corpus.chunkByDocId[id]?.chunkId }.toSet()

    private fun recallAtK(ranked: List<ScoredChunk>, relevant: Set<UUID>, k: Int): Double {
        if (relevant.isEmpty()) return 1.0 // nothing was expected — retrieving none is correct
        return ranked.take(k).count { it.chunk.chunkId in relevant }.toDouble() / relevant.size
    }

    private fun precisionAtK(ranked: List<ScoredChunk>, relevant: Set<UUID>, k: Int): Double {
        if (ranked.isEmpty()) return 1.0
        return ranked.take(k).count { it.chunk.chunkId in relevant }.toDouble() / k
    }

    private fun mrr(ranked: List<ScoredChunk>, relevant: Set<UUID>): Double {
        val first = ranked.indexOfFirst { it.chunk.chunkId in relevant }
        return if (first < 0) 0.0 else 1.0 / (first + 1)
    }

    private fun ndcgAtK(ranked: List<ScoredChunk>, relevant: Set<UUID>, k: Int): Double {
        val gains = ranked.take(k).map { if (it.chunk.chunkId in relevant) 1.0 else 0.0 }
        val dcg = gains.mapIndexed { i, g -> if (i == 0) g else g / log2((i + 1).toDouble()) }.sum()
        val idealSize = minOf(relevant.size, k)
        val idcg = (0 until idealSize).sumOf { i -> if (i == 0) 1.0 else 1.0 / log2((i + 1).toDouble()) }
        return if (idcg <= 0.0) 0.0 else dcg / idcg
    }

    private data class MetricsRow(
        val label: String,
        val recallAt3: Double,
        val precisionAt3: Double,
        val mrr: Double,
        val ndcgAt3: Double,
    )

    private fun row(
        label: String,
        retrieve: (String, Int) -> List<ScoredChunk>,
        corpus: ChunkedCorpus,
        k: Int,
    ): MetricsRow {
        val perQuery = corpus.queries.map { q ->
            val ranked = retrieve(q.query, k)
            val relevant = relevantChunkIds(corpus, q.relevantDocIds)
            MetricsRow(
                label = label,
                recallAt3 = recallAtK(ranked, relevant, k),
                precisionAt3 = precisionAtK(ranked, relevant, k),
                mrr = mrr(ranked, relevant),
                ndcgAt3 = ndcgAtK(ranked, relevant, k),
            )
        }
        return MetricsRow(
            label = label,
            recallAt3 = perQuery.map { it.recallAt3 }.average(),
            precisionAt3 = perQuery.map { it.precisionAt3 }.average(),
            mrr = perQuery.map { it.mrr }.average(),
            ndcgAt3 = perQuery.map { it.ndcgAt3 }.average(),
        )
    }

    @Test
    fun `section 8 metrics over the frozen corpus - four configurations, deterministic`() {
        val corpus = frozenCorpus()
        val provider = HashingEmbeddingProvider()
        val lexical = LexicalIndex.build(corpus.chunks)
        val vector = VectorIndex.build(corpus.chunks, provider)
        val reranker = Reranker { _, candidates ->
            candidates.sortedByDescending { it.chunk.text.length }
        }
        val k = 3

        val rows = listOf(
            row("lexical-only", { q, top ->
                HybridRetriever(LexicalIndex.build(corpus.chunks), null).retrieve(q, top).ranked
            }, corpus, k),
            row("vector-only", { q, top ->
                vector.search(provider.embed(q), top, similarityFloor = -1f)
            }, corpus, k),
            row("hybrid", { q, top -> HybridRetriever(lexical, vector, provider).retrieve(q, top).ranked }, corpus, k),
            row("hybrid+reranker", { q, top ->
                HybridRetriever(lexical, vector, provider, reranker).retrieve(q, top).ranked
            }, corpus, k),
        )

        // Wiring checks only — every configuration must retrieve per query with sane metrics.
        rows.forEach {
            assertTrue(it.recallAt3 in 0.0..1.0, "${it.label}: Recall@3 out of [0,1]")
            assertTrue(it.precisionAt3 in 0.0..1.0, "${it.label}: Precision@3 out of [0,1]")
            assertTrue(it.mrr in 0.0..1.0, "${it.label}: MRR out of [0,1]")
        }

        // Determinism (Milestone G): identical re-run, identical metrics.
        val rerun = row("hybrid", { q, top -> HybridRetriever(lexical, vector, provider).retrieve(q, top).ranked }, corpus, k)
        assertEquals(rows[2].recallAt3, rerun.recallAt3, "hybrid Recall@3 must be deterministic")
        assertEquals(rows[2].ndcgAt3, rerun.ndcgAt3, "hybrid nDCG@3 must be deterministic")

        println("== RAG §8 retrieval metrics, frozen sprint-9 corpus (k=3) ==")
        rows.forEach {
            println(
                "%-16s recall@3=%.3f precision@3=%.3f mrr=%.3f ndcg@3=%.3f".format(
                    it.label, it.recallAt3, it.precisionAt3, it.mrr, it.ndcgAt3,
                ),
            )
        }
    }
}
