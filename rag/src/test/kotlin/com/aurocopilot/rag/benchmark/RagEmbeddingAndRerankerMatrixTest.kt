package com.aurocopilot.rag.benchmark

import com.aurocopilot.rag.HashingEmbeddingProvider
import com.aurocopilot.rag.HybridRetriever
import com.aurocopilot.rag.LexicalIndex
import com.aurocopilot.rag.QueryCoverageReranker
import com.aurocopilot.rag.RagBenchmarkDataset
import com.aurocopilot.rag.RagBenchmarkDatasets
import com.aurocopilot.rag.RagTokenizer
import com.aurocopilot.rag.RetrievalMetrics
import com.aurocopilot.rag.TermVectorEmbeddingProvider
import com.aurocopilot.rag.VectorIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rung 23 (`ADR-039`) — the retrieval matrix: every configuration Phase 0.6 §8 names, over
 * **both** frozen dataset versions, with the embedding provider and the reranker each varied
 * as their own axis.
 *
 * ## Why a matrix rather than one more row
 *
 * The Sprint-9 suite ran four configurations with ONE embedding provider (a content-hash stub)
 * and ONE reranker (a length heuristic), and the scorecard recorded the consequence: *"hash
 * embedder ⇒ lexical ≈ vector ≈ hybrid"* and *"reranked config scored LOWER than unreranked"*.
 * Those four rows could not distinguish a real embedding from a fake one, because the axis
 * that mattered was held constant. A benchmark that cannot move an axis cannot measure it.
 *
 * ## Axes, named (ADR-030 §32 / ADR-034 D2: a report must name every axis that can move it)
 *
 * ```text
 * dataset version        2   sprint9-fixtures | sprint23-paraphrase
 * embedding provider     2   HashingEmbeddingProvider (fixture) | TermVectorEmbeddingProvider (fitted)
 * reranker               2   none | QueryCoverageReranker
 * retrieval config       4   lexical-only | dense-only | hybrid | hybrid+reranker
 * k                      1   3
 * ```
 *
 * The model-backed embedding candidate is a THIRD provider value, and it is measured by a
 * separate runner in `:app` — `:rag` is pinned to pure Kotlin with no network transport
 * (Phase 0.2 Part 27), so the only module that can reach a model server is the one that owns
 * the engine adapters. Both runners call [RetrievalMetrics], so their numbers are comparable.
 *
 * ## Comparisons are REPORTED, never asserted
 *
 * As in Sprint 9, this suite asserts only what must be structurally true: that every cell is a
 * valid metric, that a re-run reproduces the same values, and that each dataset still has the
 * defining property it was authored for. Whether one configuration beats another is printed,
 * not pinned — pinning a fixture-grade ordering would freeze an artefact of six queries into a
 * regression guard and make a real improvement look like a failure. The exception is the
 * dataset guards below, which are guards on the FIXTURE, not on the system.
 */
class RagEmbeddingAndRerankerMatrixTest {

    private val k = 3

    /** One reported cell of the matrix. */
    private data class Cell(
        val datasetVersion: String,
        val config: String,
        val embedding: String,
        val reranker: String,
        val metrics: RetrievalMetrics.Aggregate,
    )

    private fun cells(dataset: RagBenchmarkDataset): List<Cell> {
        val chunks = dataset.chunks()
        val lexical = LexicalIndex.build(chunks)
        val reranker = QueryCoverageReranker()

        val hash = HashingEmbeddingProvider()
        val hashVector = VectorIndex.build(chunks, hash)
        val termVector = TermVectorEmbeddingProvider.fit(chunks.map { it.text })
        val termVectorIndex = VectorIndex.build(chunks, termVector)

        fun cell(config: String, embedding: String, rerankerLabel: String, retrieve: (String, Int) -> List<com.aurocopilot.rag.ScoredChunk>) =
            Cell(
                datasetVersion = dataset.version,
                config = config,
                embedding = embedding,
                reranker = rerankerLabel,
                metrics = RetrievalMetrics.evaluate(dataset, chunks, k, "$config · $embedding · $rerankerLabel", retrieve),
            )

        return listOf(
            // Lexical baseline. The embedding and reranker axes are inert here by definition —
            // recorded as such rather than left blank, so a reader cannot mistake an empty cell
            // for a missing measurement.
            cell("lexical-only", "n/a (no dense half)", "none") { q, top ->
                HybridRetriever(LexicalIndex.build(chunks), null).retrieve(q, top).ranked
            },

            // Dense half alone, both providers, floor DISABLED (-1f: no hits filtered).
            // The production similarity floor is a provider-specific calibration that
            // VectorIndex's own KDoc leaves OPEN for the production model — inventing one here
            // would change what the ranking contains and flatter the result.
            cell("dense-only", "hash (fixture)", "none") { q, top ->
                hashVector.search(hash.embed(q), top, similarityFloor = -1f)
            },
            cell("dense-only", "term-vector (fitted)", "none") { q, top ->
                termVectorIndex.search(termVector.embed(q), top, similarityFloor = -1f)
            },

            // Hybrid, both providers.
            cell("hybrid", "hash (fixture)", "none") { q, top ->
                HybridRetriever(lexical, hashVector, hash).retrieve(q, top).ranked
            },
            cell("hybrid", "term-vector (fitted)", "none") { q, top ->
                HybridRetriever(lexical, termVectorIndex, termVector).retrieve(q, top).ranked
            },

            // Hybrid + the real reranker, both providers.
            cell("hybrid+reranker", "hash (fixture)", "query-coverage") { q, top ->
                HybridRetriever(lexical, hashVector, hash, reranker).retrieve(q, top).ranked
            },
            cell("hybrid+reranker", "term-vector (fitted)", "query-coverage") { q, top ->
                HybridRetriever(lexical, termVectorIndex, termVector, reranker).retrieve(q, top).ranked
            },
        )
    }

    @Test
    fun `the retrieval matrix over both dataset versions - all axes reported, deterministic`() {
        val all = RagBenchmarkDatasets.ALL.flatMap { cells(it) }

        // Structural sanity: every cell is a metric in range. This is the only quality-shaped
        // assertion, and it is a range check, not an ordering claim.
        all.forEach { cell ->
            val m = cell.metrics
            assertTrue(m.recallAtK in 0.0..1.0, "${cell.metrics.label}: Recall@$k out of [0,1]")
            assertTrue(m.precisionAtK in 0.0..1.0, "${cell.metrics.label}: Precision@$k out of [0,1]")
            assertTrue(m.mrr in 0.0..1.0, "${cell.metrics.label}: MRR out of [0,1]")
            assertTrue(m.ndcgAtK in 0.0..1.0, "${cell.metrics.label}: nDCG@$k out of [0,1]")
        }

        // Determinism (Milestone G): an identical re-run produces identical metrics. Checked on
        // the densest configuration, which has the most moving parts.
        RagBenchmarkDatasets.ALL.forEach { dataset ->
            val first = cells(dataset).first { it.config == "hybrid+reranker" && it.embedding.startsWith("term-vector") }
            val rerun = cells(dataset).first { it.config == "hybrid+reranker" && it.embedding.startsWith("term-vector") }
            assertEquals(first.metrics.recallAtK, rerun.metrics.recallAtK, "${dataset.version}: hybrid+reranker Recall@$k must be deterministic")
            assertEquals(first.metrics.ndcgAtK, rerun.metrics.ndcgAtK, "${dataset.version}: hybrid+reranker nDCG@$k must be deterministic")
            assertEquals(first.metrics.mrr, rerun.metrics.mrr, "${dataset.version}: hybrid+reranker MRR must be deterministic")
        }

        println()
        println("== RAG retrieval matrix — rung 23 (k=$k) ==")
        println("axes: dataset version (2) · embedding provider (2) · reranker (2) · config (4)")
        println("NOTE the model-backed embedding candidate is NOT in this table — it is measured by")
        println("     :app's opt-in runner, which is the only module allowed a network transport.")
        all.groupBy { it.datasetVersion }.forEach { (version, group) ->
            val dataset = RagBenchmarkDatasets.ALL.first { it.version == version }
            println()
            println("--- dataset $version (${dataset.documents.size} docs, ${dataset.queries.size} queries) ---")
            println("governance: ${dataset.governance}")
            println(
                "%-14s %-22s %-15s %8s %8s %8s %8s".format(
                    "config", "embedding", "reranker", "recall@$k", "prec@$k", "mrr", "ndcg@$k",
                ),
            )
            group.forEach { cell ->
                println(
                    "%-14s %-22s %-15s %8.3f %8.3f %8.3f %8.3f".format(
                        cell.config, cell.embedding, cell.reranker,
                        cell.metrics.recallAtK, cell.metrics.precisionAtK, cell.metrics.mrr, cell.metrics.ndcgAtK,
                    ),
                )
            }
        }
    }

    /**
     * Guard on the FIXTURES' defining properties — the check that keeps each dataset measuring
     * what it was authored to measure. If one of these fails, a benchmark number computed from
     * that dataset is no longer interpretable, which is worse than a failing test.
     */
    @Test
    fun `each dataset still has the defining property it was authored for`() {
        // sprint23-paraphrase exists precisely because its queries share NO content term with
        // their target. If that drifts, lexical retrieval would score it like the sprint-9 set
        // and the dense half would have no headroom again — the dataset would silently stop
        // being able to measure the thing it was built for.
        //
        // "Content term" is the property's actual meaning, not a loophole: function words recur
        // in every English sentence, so a shared `the` is not a lexical match. Production
        // tokenization deliberately keeps them (RagTokenizer is untouched, because a stopword
        // list there would move every committed BM25 number) — BM25's idf already makes them
        // near-weightless, and this assertion is about the FIXTURE, not the tokenizer.
        RagBenchmarkDatasets.SPRINT23_PARAPHRASE.let { dataset ->
            val byId = dataset.documents.associateBy { it.id }
            dataset.queries.filter { it.relevantDocumentIds.isNotEmpty() }.forEach { labeled ->
                val queryTerms = contentTerms(labeled.query)
                assertTrue(
                    queryTerms.isNotEmpty(),
                    "paraphrase dataset drift: query '${labeled.query}' has no content terms left " +
                        "once function words are removed, so it cannot test paraphrase at all",
                )
                labeled.relevantDocumentIds.forEach { documentId ->
                    val target = requireNotNull(byId[documentId])
                    val shared = queryTerms intersect contentTerms(target.text)
                    assertTrue(
                        shared.isEmpty(),
                        "paraphrase dataset drift: query '${labeled.query}' now shares $shared with its target '$documentId'. " +
                            "The dataset's defining property is zero shared content terms — a leakage fix belongs in a NEW dataset version, not in this one.",
                    )
                }
            }
        }

        // And the converse, stated as the reason the sprint-9 set has no headroom: its queries
        // DO share content terms with their targets, so lexical retrieval is already at ceiling
        // there and a dense half can only look equal or worse. Recorded as a property because
        // "lexical ≈ vector on fixtures" was previously read as an embedding result.
        RagBenchmarkDatasets.SPRINT9_FIXTURES.let { dataset ->
            val byId = dataset.documents.associateBy { it.id }
            val withSharedTerms = dataset.queries.count { labeled ->
                val queryTerms = contentTerms(labeled.query)
                labeled.relevantDocumentIds.any { id ->
                    (queryTerms intersect contentTerms(requireNotNull(byId[id]).text)).isNotEmpty()
                }
            }
            assertTrue(
                withSharedTerms >= 5,
                "the sprint-9 fixture set was authored with query/target vocabulary overlap " +
                    "($withSharedTerms of ${dataset.queries.size} queries share a term); if that changed, its committed " +
                    "EVALUATION_INDEX numbers describe a different dataset",
            )
        }
    }

    /** Tokens minus function words — the guard's definition of a content term. */
    private fun contentTerms(text: String): Set<String> =
        RagTokenizer.tokenize(text).toSet() - FUNCTION_WORDS

    private companion object {
        /**
         * English function words, for the dataset guard only.
         *
         * Deliberately NOT added to [RagTokenizer]: a stopword list inside production
         * tokenization would move every committed BM25 number in `EVALUATION_INDEX.md`, and
         * BM25 already discounts these terms through idf. The set covers the function words
         * these two fixtures actually use, and grows only with a fixture that needs more.
         */
        val FUNCTION_WORDS = setOf(
            "a", "an", "and", "are", "as", "at", "be", "by", "do", "does", "for", "from",
            "get", "gets", "has", "have", "here", "i", "in", "is", "it", "its", "my", "of",
            "on", "or", "over", "the", "to", "up", "was", "with",
        )
    }
}
