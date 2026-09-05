package com.aurocopilot.rag

/**
 * Embedding provider port (Phase 0.4 §4 "Embed" lifecycle step). The embedding MODEL is
 * an OPEN decision (Phase 0.4 §27 "OPEN — MODEL BENCHMARK": embedding model; freeze
 * rule 7: never select a production model without benchmarking) — so the model lives
 * behind this port and NOTHING in :rag names a concrete model.
 *
 * Fail-closed pattern (same as :agent's OnDeviceLlmInference): an UNBOUND provider is
 * represented by `null` at construction sites; the vector index treats "no provider" as
 * "dense retrieval unavailable" and the hybrid retriever falls back to lexical-only
 * (Phase 0.4 §21: "Embedding failure → fall back to lexical retrieval"). Nothing here
 * ever calls a network endpoint (ADR-005: fully local; freeze rule 8).
 */
fun interface EmbeddingProvider {
    /** Embeds [text] into the provider's fixed-dimensional vector. */
    fun embed(text: String): FloatArray
}

/** Raised when an operation requires an embedding provider and none is bound (fail-closed). */
class EmbeddingUnavailableException(message: String) : IllegalStateException(message)

/**
 * Deterministic feature-hashing embedder — a DEVELOPMENT/TEST STUB, NOT a production
 * embedding model (production selection is Phase 0.6's benchmark decision, Phase 0.4
 * §27). Tokens are hashed into [dimensions] buckets with a sign hash; the vector is
 * L2-normalized. Deterministic across runs and devices (pure Kotlin, no model file),
 * which makes dense-retrieval tests reproducible on the JVM.
 *
 * It gives real (if crude) semantic-ish overlap for shared vocabulary; it does NOT
 * embed paraphrase similarity. Any production claim must wait for the benchmarked model.
 */
class HashingEmbeddingProvider(private val dimensions: Int = DEFAULT_DIMENSIONS) : EmbeddingProvider {
    init {
        require(dimensions > 0) { "dimensions must be > 0" }
    }

    override fun embed(text: String): FloatArray {
        val vector = FloatArray(dimensions)
        for (token in RagTokenizer.tokenize(text)) {
            val bucket = (token.hashCode() % dimensions + dimensions) % dimensions
            val sign = if (token.hashCode().rem(2) == 0) 1.0f else -1.0f
            vector[bucket] += sign
        }
        var norm = 0.0f
        for (v in vector) norm += v * v
        norm = kotlin.math.sqrt(norm)
        if (norm > 0f) {
            for (i in vector.indices) vector[i] /= norm
        }
        return vector
    }

    companion object {
        const val DEFAULT_DIMENSIONS = 256
    }
}
