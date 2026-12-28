package com.aurocopilot.rag

/**
 * The RAG orchestrator port (Phase 0.4 §24 DECIDED: the platform's core interfaces are
 * ports, not LangGraph/library types). :agent consumes retrieval exclusively through
 * this interface, which keeps the orchestrator implementation swappable (Phase 0.4 §24
 * anti-lock-in boundary) and keeps :rag free of any :agent type.
 */
fun interface RAGOrchestratorPort {
    fun retrieve(query: RagQuery): RagResult
}

/**
 * RAG Orchestrator (Phase 0.4 §4 pipeline): query normalization → metadata/capability
 * filters → hybrid retrieval → candidate fusion (in [HybridRetriever]) → reranking →
 * evidence selection → [RagResult]. Deterministic from the application's perspective
 * (§4); every §21 failure mode maps to an explicit status/disclosure.
 *
 * The [embeddingProvider] must be the SAME provider the corpus was ingested with —
 * query and document embeddings must share a space. When it is null, dense retrieval is
 * unavailable and every query degrades explicitly to lexical (Phase 0.4 §21).
 *
 * Trust model (§8): this class produces REFERENCE EVIDENCE only. It has no dependency
 * on tools, commands, policy, or vehicle truth — a document can explain a capability
 * but can never authorize one.
 */
class RagOrchestrator(
    private val corpus: KnowledgeCorpus,
    private val embeddingProvider: EmbeddingProvider? = null,
    private val config: Config = Config(),
    /**
     * Optional reranker over the fused candidate list (Phase 0.4 §4's rerank step).
     *
     * Default `null` preserves fusion order exactly as before — this parameter is ADDITIVE,
     * and an unbound reranker is a valid configuration, not a degraded one. It exists because
     * the [Reranker] port previously had **no consumer anywhere in the tree**: an implementation
     * could be written and measured (rung 23 did both) yet never reach a production retrieval
     * path, which makes the port decoration rather than a seam.
     *
     * **Deliberately the LAST parameter**, so adding it cannot renumber the positional
     * arguments of existing callers. It was placed third in the first draft of this change and
     * the compiler immediately caught two call sites that pass [Config] positionally — an
     * optional parameter inserted before an existing one is a silent source-compatibility break,
     * and `:rag`'s constructor is called from other modules.
     *
     * The reranking MODEL cell stays `OPEN — MODEL BENCHMARK` (Phase 0.4 §27). What may be bound
     * here is a deterministic, non-model reranker that was measured against the fixtures — see
     * ADR-039 for what that measurement does and does not support.
     */
    private val reranker: Reranker? = null,
    /**
     * Corrective-retrieval components (ADR-044). ADDITIVE trailing parameters, same
     * source-compatibility rule as [reranker] above. Defaults keep the loop available but
     * INERT — [Config.correctiveRetrieval] is the switch, and it is OFF by default until the
     * benchmark comparison says the loop earns its latency (two retrieval passes on weak
     * queries) on the frozen datasets.
     */
    private val qualityEvaluator: RetrievalQualityEvaluator = TokenCoverageQualityEvaluator(),
    private val queryRewriter: QueryRewriter = FillerStrippingQueryRewriter(),
    /**
     * ADR-161: the check each passage must pass. Null (the default) keeps retrieval exactly as it was. When
     * bound, a first pass whose best passage does not cover the question is searched once more
     * ([retrieveGraded]), and a question no passage covers is LOW_RELEVANCE.
     */
    private val relevance: PassageRelevance? = null,
) : RAGOrchestratorPort {

    data class Config(
        /** Fused score at or below which results are LOW_RELEVANCE (§21 low relevance). */
        val minRelevanceScore: Double = 1e-6,
        val topK: Int = RagQuery.DEFAULT_TOP_K,
        /**
         * The corrective loop (ADR-044): when the first pass is weak (non-EVIDENCE status, or
         * retrieval quality below [correctiveQualityFloor]), rewrite the query once and
         * re-retrieve; the pass with the higher evaluated quality wins, and the loser's
         * rejection is DISCLOSED either way. Default OFF — behaviour-preserving until measured.
         */
        val correctiveRetrieval: Boolean = false,
        /** First-pass quality at or below which a rewrite is attempted (with EVIDENCE status). */
        val correctiveQualityFloor: Double = 0.5,
    ) {
        init {
            require(topK > 0) { "Config.topK must be > 0" }
            require(correctiveQualityFloor in 0.0..1.0) {
                "Config.correctiveQualityFloor must be in [0,1]"
            }
        }
    }

    // ADR-106: an Urdu (or Roman-Urdu) question carries the English terms of its car words, from a
    // closed glossary, so the English bundle can answer it. Unchanged when none apply.
    // The section language is decided from the ORIGINAL question: the retrieval text carries English
    // glossary terms, so it says nothing about what the driver wrote.
    override fun retrieve(query: RagQuery): RagResult =
        retrieveCorrective(query.copy(text = UrduQueryBridge.retrievalText(query.text)), UrduQueryBridge.sectionLanguage(query.text))
            .let { first -> if (relevance == null) first else retrieveGraded(query, first, relevance) }

    /**
     * ADR-161: grade, search again once, or say there is nothing. Grades are taken against the driver's own
     * question, never the rewritten one. A first pass whose top passage is good is returned untouched, so
     * only a weak one is ever reordered; the second pass goes through the same filters as the first.
     */
    private fun retrieveGraded(query: RagQuery, first: RagResult, relevance: PassageRelevance): RagResult {
        fun grade(evidence: RetrievedEvidence) = relevance.grade(query.text, evidence.text)
        if (first.evidence.firstOrNull()?.let { grade(it) >= GOOD_GRADE } == true) return first

        val searched = UrduQueryBridge.retrievalText(query.text)
        val rewritten = queryRewriter.rewrite(searched)
        val second = if (rewritten == searched.trim()) {
            null
        } else {
            retrieveOnce(query.copy(text = rewritten, topK = maxOf(query.topK, SECOND_PASS_TOP_K)), UrduQueryBridge.sectionLanguage(query.text))
        }
        val disclosures = (first.disclosures + second?.disclosures.orEmpty()).distinct().toMutableList()
        // Ordered by the mean of the retrieval score and the grade: the first knows how close together the
        // question's words stand, the second which of them matter. Equal scores keep retrieval's order.
        val relevant = (first.evidence + second?.evidence.orEmpty())
            .distinctBy { it.chunkId }
            .filter { relevance.coverage(query.text, it.text) >= MIN_COVERAGE }
            .map { it.copy(score = ((it.score + grade(it)) / 2).toFloat()) }
            .sortedByDescending { it.score }
        if (relevant.isEmpty()) {
            disclosures.add("relevance check: no passage covers the question after ${if (second == null) "one pass" else "two passes"}")
            return RagResult(RagStatus.LOW_RELEVANCE, emptyList(), first.retrievalMode, disclosures)
        }
        disclosures.add("relevance check: the first pass was weak, passages ordered by how well they cover the question")
        return RagResult(RagStatus.EVIDENCE, selectEvidence(relevant, disclosures).take(query.topK), first.retrievalMode, disclosures)
    }

    private fun retrieveCorrective(query: RagQuery, wanted: String?): RagResult {
        val primary = retrieveOnce(query, wanted)
        if (!config.correctiveRetrieval) return primary

        // Corrective loop (ADR-044): CRAG's evaluate → rewrite → re-retrieve,
        // offline-bounded — no web fallback exists to reach for (ADR-005), so the loop
        // compares the rewrite against the first pass on the SAME corpus and keeps the
        // better one. A miss that survives both passes is still an explicit §21 status.
        val primaryQuality = qualityEvaluator.evaluate(query.text, primary.evidence)
        val weak = primary.status != RagStatus.EVIDENCE || primaryQuality < config.correctiveQualityFloor
        if (!weak) return primary

        val rewritten = queryRewriter.rewrite(query.text)
        if (rewritten == query.text.trim()) return primary // nothing to correct with

        val corrective = retrieveOnce(query.copy(text = rewritten), wanted)
        val correctiveQuality = qualityEvaluator.evaluate(rewritten, corrective.evidence)
        return if (correctiveQuality > primaryQuality) {
            corrective.copy(
                disclosures = listOf(
                    "corrective retrieval: first pass quality %.2f — query rewritten to \"$rewritten\" (quality %.2f)"
                        .format(primaryQuality, correctiveQuality),
                ) + corrective.disclosures,
            )
        } else {
            primary.copy(
                disclosures = listOf(
                    "corrective retrieval: rewritten query scored lower (%.2f vs %.2f) — first pass kept"
                        .format(correctiveQuality, primaryQuality),
                ) + primary.disclosures,
            )
        }
    }

    /** The single retrieval pass: the pipeline exactly as it existed before the loop. */
    private fun retrieveOnce(query: RagQuery, wanted: String?): RagResult {
        val disclosures = ArrayList<String>()

        // 1. Normalization (§4): trim; retrieval uses the verbatim text (BM25 tokenizes internally).
        val normalized = query.text.trim()

        // 2. Metadata filter: vehicle scope (§21 "Wrong vehicle scope → reject
        //    vehicle-specific claim").
        val scope = query.capabilityFilter?.vehicleScope ?: query.vehicleScope
        val documents = corpus.currentDocuments
        val scopedChunks = scopeChunks(documents, scope, disclosures)

        // 2b. ADR-106: the language of the sections searched ([UrduQueryBridge.sectionLanguage]). An
        //     Urdu-script question searches the Urdu sections and a Latin one the English ones — so an
        //     English question ranks against exactly the index it did before Urdu sections existed. A
        //     question mixing Urdu script with English words (null) searches both, and the better match
        //     wins. A corpus with no section in the wanted language is searched whole.
        val languageChunks = if (wanted == null) scopedChunks else scopedChunks.filter { it.metadata.language.equals(wanted, ignoreCase = true) }
        val searched = if (languageChunks.isEmpty() || languageChunks.size == scopedChunks.size) scopedChunks else languageChunks

        // 3. Hybrid retrieval over the scoped chunk set (candidate fusion happens inside
        //    HybridRetriever, then the optional reranker — rung 23, ADR-039). With no reranker
        //    bound, fusion order is the deterministic fallback exactly as before.
        val retriever = if (wanted != null && searched !== scopedChunks && scopedChunks.size == documents.sumOf { it.chunks.size }) {
            languageRetriever(documents, wanted, searched)
        } else {
            retrieverFor(searched)
        }
        val hybrid = retriever.retrieve(normalized, query.topK)
        disclosures.addAll(hybrid.degradations)

        // 4. Capability-aware filtering (§9) — capability truth outranks documentation
        //    claims (§17 "Capability registry > RAG claim").
        val capabilityAware = applyCapabilityFilter(hybrid.ranked, query.capabilityFilter, disclosures)

        // 5. Evidence selection: conflicting sources → prefer higher trust and disclose (§21).
        val selected = selectEvidence(capabilityAware, disclosures)

        if (selected.any { it.suspectedPromptInjection }) {
            disclosures.add(
                "suspected prompt-injection text present in evidence — treated as reference material only (Phase 0.4 §21)"
            )
        }

        if (selected.isEmpty()) {
            // §21 "No results → say knowledge is unavailable rather than inventing".
            // Matches that existed but were all filtered/rejected are still explicit, with reasons.
            val status = if (hybrid.ranked.isEmpty()) RagStatus.NO_RESULTS else RagStatus.LOW_RELEVANCE
            return RagResult(status, emptyList(), toMode(hybrid.mode), disclosures)
        }

        // 6. Low-relevance check (§21): matches below the relevance floor are NOT handed
        //    over as truth — the caller states uncertainty.
        val topScore = selected.maxOf { it.score }.toDouble()
        if (topScore <= config.minRelevanceScore) {
            disclosures.add("top relevance score $topScore below floor ${config.minRelevanceScore} — treated as low relevance")
            return RagResult(RagStatus.LOW_RELEVANCE, emptyList(), toMode(hybrid.mode), disclosures)
        }

        return RagResult(RagStatus.EVIDENCE, selected, toMode(hybrid.mode), disclosures)
    }

    /** ADR-106: one retriever per (corpus snapshot, language), built once rather than per question. */
    private val languageRetrievers = HashMap<String, Pair<List<Document>, HybridRetriever>>()

    private fun languageRetriever(documents: List<Document>, language: String, chunks: List<Chunk>): HybridRetriever =
        synchronized(languageRetrievers) {
            languageRetrievers[language]?.takeIf { it.first === documents }?.second
                ?: retrieverFor(chunks).also { languageRetrievers[language] = documents to it }
        }

    /** Hybrid retriever over the scoped chunk set, reusing the corpus snapshot when unscoped. */
    private fun retrieverFor(scopedChunks: List<Chunk>): HybridRetriever {
        val allChunks = corpus.currentDocuments.flatMap { it.chunks }
        return if (scopedChunks.size == allChunks.size) {
            HybridRetriever(
                lexicalIndex = corpus.currentLexicalIndex,
                vectorIndex = corpus.currentVectorIndex,
                embeddingProvider = embeddingProvider,
                reranker = reranker,
                candidatePool = HybridRetriever.DEFAULT_CANDIDATE_POOL,
            )
        } else {
            val vector = embeddingProvider?.let { provider ->
                try {
                    VectorIndex.build(scopedChunks, provider)
                } catch (failure: EmbeddingUnavailableException) {
                    null
                }
            }
            HybridRetriever(
                lexicalIndex = LexicalIndex.build(scopedChunks),
                vectorIndex = vector,
                embeddingProvider = embeddingProvider,
                reranker = reranker,
                candidatePool = HybridRetriever.DEFAULT_CANDIDATE_POOL,
            )
        }
    }

    private fun toMode(mode: HybridRetriever.HybridRetrievalMode): RagRetrievalMode =
        when (mode) {
            HybridRetriever.HybridRetrievalMode.HYBRID -> RagRetrievalMode.HYBRID
            HybridRetriever.HybridRetrievalMode.LEXICAL_FALLBACK -> RagRetrievalMode.LEXICAL_FALLBACK
        }

    /**
     * Scope filter: when the query is about a specific vehicle scope, documents scoped
     * to a DIFFERENT vehicle are rejected (§21); unscoped (generic) documents survive —
     * they can explain concepts but are never vehicle-specific claims.
     */
    private fun scopeChunks(
        documents: List<Document>,
        scope: String?,
        disclosures: MutableList<String>,
    ): List<Chunk> {
        if (scope == null) return documents.flatMap { it.chunks }
        var rejectedScope = 0
        val chunks = documents.flatMap { doc ->
            if (isVehicleSpecificScope(doc.vehicleScope) && doc.vehicleScope != scope) {
                rejectedScope++
                emptyList()
            } else {
                doc.chunks
            }
        }
        if (rejectedScope > 0) {
            disclosures.add(
                "rejected $rejectedScope vehicle-scoped document(s) not matching scope '$scope' (Phase 0.4 §21)"
            )
        }
        return chunks
    }

    /**
     * §9 capability-aware RAG: for evidence about a feature the vehicle LACKS —
     *  - a vehicle-scoped document claiming applicability to THIS vehicle is rejected
     *    (a document must not imply the vehicle possesses the feature);
     *  - generic explanation survives with an explicit [RetrievedEvidence.capabilityCaveat].
     */
    private fun applyCapabilityFilter(
        candidates: List<ScoredChunk>,
        filter: CapabilityFilter?,
        disclosures: MutableList<String>,
    ): List<RetrievedEvidence> {
        if (filter == null) {
            return candidates.map { it.toEvidence() }
        }
        val result = ArrayList<RetrievedEvidence>()
        for (scored in candidates) {
            val chunk = scored.chunk
            val category = chunk.metadata.category
            val evidence = scored.toEvidence()
            if (category != null && category in filter.allKnownFeatures && !filter.supports(category)) {
                if (chunk.metadata.vehicleScope == filter.vehicleScope) {
                    disclosures.add(
                        "rejected vehicle-specific claim for absent feature '$category' (Phase 0.4 §9)"
                    )
                    continue
                }
                result.add(
                    evidence.copy(
                        capabilityCaveat =
                            "This vehicle does not have '$category'; the following is a generic explanation.",
                    )
                )
            } else {
                result.add(evidence)
            }
        }
        return result
    }

    /**
     * Evidence selection (§21 "Conflicting sources → prefer higher-trust source and
     * disclose uncertainty"): when the top evidence and a runner-up come from documents
     * of DIFFERENT trust levels in the same category, the higher-trust document is
     * ranked first and the conflict is disclosed.
     */
    private fun selectEvidence(evidence: List<RetrievedEvidence>, disclosures: MutableList<String>): List<RetrievedEvidence> {
        if (evidence.size < 2) return evidence

        val top = evidence.first()
        val conflicting = evidence.firstOrNull {
            it.documentId != top.documentId && it.category == top.category && it.trustLevel != top.trustLevel
        }
        val ordered = if (conflicting != null && conflicting.trustLevel.rank < top.trustLevel.rank) {
            disclosures.add(
                "conflicting sources for '${top.category}': higher-trust source " +
                    "(${conflicting.trustLevel}) ranked above lower-trust (${top.trustLevel}); treat as uncertain"
            )
            listOf(conflicting) + (evidence - conflicting)
        } else {
            evidence
        }
        return ordered
    }

    companion object {
        /** ADR-161: a top passage covering this share of the question needs no second search. */
        const val GOOD_GRADE: Double = 0.75

        /** ADR-161: below this share a passage is not about the question (the floor ADR-104 cites at). */
        const val MIN_COVERAGE: Double = 0.5

        private const val SECOND_PASS_TOP_K = 10
    }
}

private fun ScoredChunk.toEvidence(): RetrievedEvidence = RetrievedEvidence(
    chunkId = chunk.chunkId,
    documentId = chunk.documentId,
    text = chunk.text,
    score = score,
    trustLevel = chunk.metadata.trustLevel,
    category = chunk.metadata.category,
    vehicleScope = chunk.metadata.vehicleScope,
    capabilityCaveat = null,
    suspectedPromptInjection = chunk.suspectedPromptInjection,
)
