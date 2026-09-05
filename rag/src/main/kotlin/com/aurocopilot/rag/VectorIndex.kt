package com.aurocopilot.rag

/**
 * Local vector index (Phase 0.4 §5 dense half): in-memory cosine-similarity search over
 * chunk embeddings. Fully local — no external vector database, no network (ADR-005;
 * Phase 0.4 §27 "OPEN — MODEL BENCHMARK: vector index performance" is about which local
 * index scales, not whether it is local).
 *
 * Fail-closed construction: [build] REQUIRES a bound [EmbeddingProvider]; an unbound
 * provider (null) raises [EmbeddingUnavailableException] — the retriever maps that onto
 * the lexical fallback (Phase 0.4 §21), never onto silent no-results-as-truth.
 */
class VectorIndex private constructor(private val entries: List<Entry>) {

    private data class Entry(val chunk: Chunk, val vector: FloatArray)

    fun search(queryEmbedding: FloatArray, topK: Int, similarityFloor: Float = SIMILARITY_FLOOR): List<ScoredChunk> {
        require(topK > 0) { "topK must be > 0" }
        require(queryEmbedding.isNotEmpty()) { "queryEmbedding must not be empty" }
        if (entries.isEmpty()) return emptyList()
        return entries
            .map { ScoredChunk(it.chunk, cosine(queryEmbedding, it.vector)) }
            // Similarity floor: sub-floor hits are embedding noise, not evidence.
            // Without it, a bag-of-words embedder "matches" unrelated text at ~0.0x cosine.
            .filter { it.score >= similarityFloor }
            .sortedByDescending { it.score }
            .take(topK)
    }

    val size: Int get() = entries.size

    companion object {
        fun build(chunks: List<Chunk>, provider: EmbeddingProvider?): VectorIndex {
            if (provider == null) {
                throw EmbeddingUnavailableException(
                    "VectorIndex.build: no embedding provider is bound — dense retrieval is " +
                        "unavailable; callers must fall back to lexical (Phase 0.4 §21)"
                )
            }
            val entries = chunks.map { chunk ->
                val embedded = chunk.embedding ?: provider.embed(chunk.text)
                require(embedded.isNotEmpty()) { "VectorIndex.build: provider returned an empty embedding" }
                Entry(chunk, embedded)
            }
            return VectorIndex(entries)
        }

        fun cosine(a: FloatArray, b: FloatArray): Float {
            require(a.size == b.size) { "cosine: dimension mismatch ${a.size} vs ${b.size}" }
            var dot = 0f
            var na = 0f
            var nb = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            if (na == 0f || nb == 0f) return 0f
            return dot / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb))
        }

        /**
         * Default dense-hit floor: cosine below this is embedding noise, not evidence.
         *
         * Calibration is PROVIDER-SPECIFIC and this default is tuned for the 256-dim
         * [HashingEmbeddingProvider] development stub, where short unrelated texts can
         * collide up to ~0.24 cosine while genuine shared vocabulary lands >= ~0.5 —
         * so 0.3 separates real overlap from stub collision noise. This is NOT a frozen
         * contract value: the floor for the PRODUCTION embedding model is part of the
         * OPEN model-benchmark decision (Phase 0.4 §27) and must be re-derived (and
         * passed via [search]'s [similarityFloor] parameter, read from config) when a
         * real embedder replaces the stub. Hardcoding a production floor here would
         * repeat the §8 tolerance-class mistake the spec explicitly forbids.
         */
        const val SIMILARITY_FLOOR = 0.3f
    }
}
