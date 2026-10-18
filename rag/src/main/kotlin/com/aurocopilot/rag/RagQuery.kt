package com.aurocopilot.rag

/**
 * Capability-aware RAG (Phase 0.4 §9): the query may carry the CURRENT capability
 * truth so retrieval can avoid implying this vehicle possesses an absent feature.
 *
 * @property vehicleScope the vehicle identity/scope the question is about (scope-checked
 *   against document metadata — Phase 0.4 §21 "Wrong vehicle scope → reject
 *   vehicle-specific claim")
 * @property supportedFeatures feature/category ids the capability registry says this
 *   vehicle HAS (current discovery — never vehicle memory)
 * @property allKnownFeatures every feature/category id the registry knows about
 */
data class CapabilityFilter(
    val vehicleScope: String,
    val supportedFeatures: Set<String>,
    val allKnownFeatures: Set<String>,
) {
    init {
        require(vehicleScope.isNotBlank()) { "CapabilityFilter.vehicleScope must not be blank" }
        require(allKnownFeatures.containsAll(supportedFeatures)) {
            "CapabilityFilter: supportedFeatures must be a subset of allKnownFeatures"
        }
    }

    fun supports(feature: String): Boolean = feature in supportedFeatures
}

/** A knowledge query entering the RAG pipeline (Phase 0.4 §4: normalized query + filters). */
data class RagQuery(
    val text: String,
    val language: String? = null,
    val vehicleScope: String? = null,
    val capabilityFilter: CapabilityFilter? = null,
    val topK: Int = DEFAULT_TOP_K,
) {
    init {
        require(text.isNotBlank()) { "RagQuery.text must not be blank" }
        require(topK > 0) { "RagQuery.topK must be > 0" }
    }

    companion object {
        const val DEFAULT_TOP_K = 5
    }
}

/**
 * Explicit retrieval outcome (Phase 0.4 §21: every failure mode maps to a defined
 * behavior — a retrieval miss or low-confidence result DEGRADES EXPLICITLY, never
 * silently returning nothing-as-truth).
 */
enum class RagStatus {
    /** Evidence selected — usable as knowledge context. */
    EVIDENCE,

    /** No chunk matched at all → caller says knowledge is unavailable, never invents. */
    NO_RESULTS,

    /** Matches exist but below the relevance threshold → state uncertainty / ask to rephrase. */
    LOW_RELEVANCE,
}

/**
 * How a result was retrieved: HYBRID (lexical + dense), or LEXICAL_FALLBACK when the vector index is
 * absent, no embedding provider is bound, or the provider failed at query time (stated, never silent).
 */
enum class RagRetrievalMode { HYBRID, LEXICAL_FALLBACK }

/**
 * One selected piece of evidence. Note what this type deliberately LACKS: any execution
 * path. Retrieved content is reference evidence ONLY (Phase 0.4 §8: never RAG → tool
 * call → vehicle command), so the evidence model structurally cannot authorize or
 * trigger anything.
 */
data class RetrievedEvidence(
    val chunkId: java.util.UUID,
    val documentId: java.util.UUID,
    val text: String,
    val score: Float,
    val trustLevel: TrustLevel,
    val category: String?,
    val vehicleScope: String?,
    /** §9: set when this evidence describes a feature the current vehicle lacks. */
    val capabilityCaveat: String?,
    /** §21: set when the chunk text matched an injection pattern — reference material only. */
    val suspectedPromptInjection: Boolean,
)

/**
 * The retrieval result: status + evidence + every degradation disclosed. [disclosures]
 * is the explicit-degradation channel — callers surface it (or log it), they never
 * discard it silently.
 */
data class RagResult(
    val status: RagStatus,
    val evidence: List<RetrievedEvidence>,
    val retrievalMode: RagRetrievalMode,
    val disclosures: List<String>,
) {
    companion object {
        fun unavailable(mode: RagRetrievalMode, disclosures: List<String>): RagResult =
            RagResult(RagStatus.NO_RESULTS, emptyList(), mode, disclosures)
    }
}
