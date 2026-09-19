package com.aurocopilot.rag

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rung 27 (ADR-044): the offline-adapted CRAG corrective loop. The loop's MECHANICS are
 * proven here against injected fakes (the orchestrator's evaluator/rewriter are constructor
 * seams precisely so this stays deterministic); its VALUE is measured, not asserted, over the
 * frozen datasets at the bottom — reported numbers, recorded in ADR-044.
 */
class RagCorrectiveRetrievalTest {

    // ------------------------------------------------------------- rewriter + evaluator units

    @Test
    fun `rewriter strips interrogative and roman-urdu filler and keeps content terms`() {
        val rewritten = FillerStrippingQueryRewriter().rewrite("what is the tire pressure kya batao")
        assertEquals("tire pressure", rewritten)
        val rewrittenUrdu = FillerStrippingQueryRewriter().rewrite("mujhe ac filter ke bare mein kuch batao")
        assertEquals("ac filter", rewrittenUrdu)
    }

    @Test
    fun `rewriter never blanks a query - all-filler input returns the original`() {
        val original = "kya batao mujhe please"
        assertEquals(original, FillerStrippingQueryRewriter().rewrite(original))
    }

    @Test
    fun `evaluator scores full coverage high and unrelated evidence at zero`() {
        val evaluator = TokenCoverageQualityEvaluator()
        val evidence = listOf(
            "The recommended tire pressure is 32 psi for this vehicle.",
            "Tire pressure sensors report to the instrument cluster.",
        ).map { text ->
            // A minimal evidence row: only the fields the evaluator reads matter.
            val id = RagFixtures.ids.next()
            RetrievedEvidence(
                chunkId = id,
                documentId = id,
                text = text,
                score = 1.0f,
                trustLevel = TrustLevel.OEM_DOCS,
                category = null,
                vehicleScope = null,
                capabilityCaveat = null,
                suspectedPromptInjection = false,
            )
        }
        assertEquals(1.0, evaluator.evaluate("what is the tire pressure", evidence))
        assertEquals(0.0, evaluator.evaluate("how does the seat ventilation work", evidence))
        assertEquals(0.0, evaluator.evaluate("tire pressure", emptyList()))
    }

    // ------------------------------------------------------------- loop mechanics (injected fakes)

    /** Evaluator scoring by the query's first word — enough to steer the loop deterministically. */
    private class FirstWordEvaluator : RetrievalQualityEvaluator {
        override fun evaluate(query: String, evidence: List<RetrievedEvidence>): Double =
            when (query.trim().split(" ").first()) {
                "strong" -> 0.9
                "weak" -> 0.1
                else -> 0.0
            }
    }

    private class MapRewriter(private val mapping: Map<String, String>) : QueryRewriter {
        var calls: Int = 0
            private set
        override fun rewrite(query: String): String {
            calls++
            return mapping[query] ?: query
        }
    }

    private fun orchestrator(
        corpus: KnowledgeCorpus,
        corrective: Boolean,
        evaluator: RetrievalQualityEvaluator = FirstWordEvaluator(),
        rewriter: QueryRewriter = MapRewriter(emptyMap()),
    ): RagOrchestrator =
        RagOrchestrator(
            corpus = corpus,
            embeddingProvider = HashingEmbeddingProvider(),
            config = RagOrchestrator.Config(correctiveRetrieval = corrective),
            reranker = QueryCoverageReranker(),
            qualityEvaluator = evaluator,
            queryRewriter = rewriter,
        )

    @Test
    fun `weak pass with nothing to rewrite returns the first pass unchanged`() {
        val corpus = RagFixtures.corpus()
        // Corrective on, but the rewriter has no mapping for this query: one attempt, and the
        // result comes back identical to the corrective-off behaviour.
        val rewriter = MapRewriter(emptyMap())
        val query = RagQuery(text = "weak recirculation")
        assertEquals(
            orchestrator(corpus, corrective = false).retrieve(query),
            orchestrator(corpus, corrective = true, rewriter = rewriter).retrieve(query),
            "a rewrite attempt whose output equals the input must be a no-op",
        )
        assertEquals(1, rewriter.calls)
    }

    @Test
    fun `weak first pass triggers one rewrite and the better pass wins with a disclosure`() {
        val corpus = RagFixtures.corpus()
        val rewriter = MapRewriter(mapOf("weak recirculation fog" to "strong recirculation fog"))
        val result = orchestrator(corpus, corrective = true, rewriter = rewriter)
            .retrieve(RagQuery(text = "weak recirculation fog"))
        assertEquals(1, rewriter.calls, "the loop attempts exactly ONE rewrite")
        assertTrue(
            result.disclosures.first().contains("query rewritten to"),
            "the winning rewrite must be disclosed: ${result.disclosures.first()}",
        )
        assertEquals(RagStatus.EVIDENCE, result.status)
        assertTrue(result.evidence.isNotEmpty())
    }

    @Test
    fun `rewrite that scores lower is rejected and the rejection is disclosed`() {
        val corpus = RagFixtures.corpus()
        // The rewriter maps weak→strong, but the evaluator scores the REWRITE lower — the
        // first pass is weak enough to attempt (0.4 < the 0.5 floor) yet still wins.
        val rewriter = MapRewriter(mapOf("weak recirculation" to "strong recirculation"))
        val evaluator = RetrievalQualityEvaluator { query, _ ->
            if (query.startsWith("weak")) 0.4 else 0.3
        }
        val result = orchestrator(corpus, corrective = true, evaluator = evaluator, rewriter = rewriter)
            .retrieve(RagQuery(text = "weak recirculation"))
        assertEquals(1, rewriter.calls)
        assertTrue(
            result.disclosures.first().contains("first pass kept"),
            "the rejected rewrite must be disclosed: ${result.disclosures.first()}",
        )
        assertEquals(RagStatus.EVIDENCE, result.status)
    }

    @Test
    fun `strong first pass never invokes the rewriter`() {
        val corpus = RagFixtures.corpus()
        val rewriter = MapRewriter(emptyMap())
        orchestrator(corpus, corrective = true, rewriter = rewriter)
            .retrieve(RagQuery(text = "strong recirculation"))
        assertEquals(0, rewriter.calls, "no rewrite attempt on an already-strong pass")
    }

    // ------------------------------------------------------------- measured, over the frozen datasets

    /**
     * Corrective-on vs corrective-off over BOTH frozen datasets, at k=3, in the ADR-039
     * production configuration (hybrid + QueryCoverageReranker). The aggregates are PRINTED
     * for ADR-044 and asserted only for non-regression: the loop must never make a dataset
     * measurably worse, and where it helps, the per-query rows say which queries moved.
     */
    @Test
    fun `corrective loop vs baseline over both frozen datasets - reported and non-regressing`() {
        for (dataset in RagBenchmarkDatasets.ALL) {
            val chunks = dataset.chunks()
            val chunkById = chunks.associateBy { it.chunkId }
            val k = 3

            // A KnowledgeCorpus over the DATASET's documents with the dataset's own
            // deterministic id scheme (the same name-UUID derivation chunks() uses), so
            // ground truth lines up with what the orchestrator retrieves. Ingest assigns
            // ids in document order: one for the document, then one per chunk — the
            // interleaved queue below mirrors that, and the post-ingest assertion turns any
            // drift (e.g. a dataset text growing past one chunk) into a loud failure.
            val expectedChunks = dataset.chunks()
            val rawDocuments = dataset.documents.map {
                RagFixtures.raw(title = it.id, text = it.text, category = it.category)
            }
            fun orchestratorFor(corrective: Boolean): RagOrchestrator {
                val ids = ArrayDeque<UUID>()
                dataset.documents.forEachIndexed { index, doc ->
                    ids.add(UUID.nameUUIDFromBytes("doc-${doc.id}".toByteArray()))
                    ids.add(expectedChunks[index].chunkId)
                }
                val corpus = KnowledgeCorpus.ingest(
                    rawDocuments,
                    Chunker(),
                    HashingEmbeddingProvider(),
                    ids = { ids.removeFirst() },
                ).corpus
                assertEquals(
                    expectedChunks.map { it.chunkId }.sorted(),
                    corpus.currentDocuments.flatMap { it.chunks }.map { it.chunkId }.sorted(),
                    "${dataset.version}: corpus chunk ids must line up with the dataset's ground truth",
                )
                return RagOrchestrator(
                    corpus = corpus,
                    embeddingProvider = HashingEmbeddingProvider(),
                    config = RagOrchestrator.Config(correctiveRetrieval = corrective),
                    reranker = QueryCoverageReranker(),
                )
            }

            fun aggregate(corrective: Boolean): RetrievalMetrics.Aggregate = RetrievalMetrics.evaluate(
                dataset,
                chunks,
                k,
                label = if (corrective) "corrective" else "baseline",
            ) { q, top ->
                orchestratorFor(corrective).retrieve(RagQuery(text = q, topK = top)).evidence.map {
                    ScoredChunk(chunkById.getValue(it.chunkId), it.score)
                }
            }

            val baseline = aggregate(corrective = false)
            val corrective = aggregate(corrective = true)
            println(
                "${dataset.version} [baseline]   recall@3=%.3f precision@3=%.3f mrr=%.3f ndcg@3=%.3f"
                    .format(baseline.recallAtK, baseline.precisionAtK, baseline.mrr, baseline.ndcgAtK),
            )
            println(
                "${dataset.version} [corrective] recall@3=%.3f precision@3=%.3f mrr=%.3f ndcg@3=%.3f"
                    .format(corrective.recallAtK, corrective.precisionAtK, corrective.mrr, corrective.ndcgAtK),
            )
            baseline.perQuery.zip(corrective.perQuery).forEach { (b, c) ->
                if (b.ndcgAtK != c.ndcgAtK) {
                    println("  moved: \"${b.query}\" ndcg@3 ${b.ndcgAtK} -> ${c.ndcgAtK}")
                }
            }

            // Non-regression: the loop may not measurably worsen a frozen dataset.
            assertTrue(
                corrective.recallAtK >= baseline.recallAtK - 0.001,
                "${dataset.version}: corrective recall@3 regressed (${corrective.recallAtK} < ${baseline.recallAtK})",
            )
            assertTrue(
                corrective.ndcgAtK >= baseline.ndcgAtK - 0.001,
                "${dataset.version}: corrective nDCG@3 regressed (${corrective.ndcgAtK} < ${baseline.ndcgAtK})",
            )

            // Determinism (Milestone G): identical re-run, identical metrics.
            val rerun = aggregate(corrective = true)
            assertEquals(corrective.recallAtK, rerun.recallAtK, "corrective recall@3 must be deterministic")
            assertEquals(corrective.ndcgAtK, rerun.ndcgAtK, "corrective nDCG@3 must be deterministic")
        }
    }
}
