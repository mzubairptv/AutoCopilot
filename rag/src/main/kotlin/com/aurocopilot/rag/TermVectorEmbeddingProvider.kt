package com.aurocopilot.rag

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Real, **model-free** sparse term-vector embedder (Phase 0.4 §4 "Embed" lifecycle step),
 * fitted from a corpus rather than from a model file.
 *
 * ## What this is, precisely — and what it is NOT
 *
 * This is the classic **vector-space model** (Salton): each text becomes a vector over a
 * LEARNED vocabulary, weighted `log-tf × idf` and L2-normalized, so cosine similarity is
 * well-defined. It is a real retrieval mechanism with real signal.
 *
 * It is **not a semantic embedding model**, and nothing here may be presented as one:
 *
 * - it has no notion of synonymy or paraphrase — `"cool my seat"` and
 *   `"ventilation chills the cushion"` share no term and are therefore orthogonal;
 * - its dimensionality is its **vocabulary**, so it cannot generalize past the terms it saw;
 * - because it weights the same term statistics BM25 weights, it **cannot separate from
 *   lexical retrieval by construction**. That is a mathematical property, not a tuning
 *   outcome, and it is the reason the embedding model cell stays `OPEN — MODEL BENCHMARK`
 *   after this provider is measured (Phase 0.4 §27; freeze rule 7 / roadmap §30.7: never
 *   select a production model without benchmarking).
 *
 * ## Why it exists anyway
 *
 * It replaces [HashingEmbeddingProvider] as the retrieval baseline, and the difference is
 * not cosmetic. The hashing stub maps terms to buckets with a **sign hash**, so unrelated
 * texts collide at arbitrary similarity and — as the scorecard recorded — *"hash embedder ⇒
 * lexical≈vector≈hybrid"*, i.e. the dense half of the pipeline measured nothing at all.
 * A fitted term-vector provider measures something real: term importance against the actual
 * corpus, with no collision floor. That gives the benchmark harness a **meaningful baseline**
 * to compare a real embedding candidate against, which is precisely what rung 23 needs
 * before any model can be judged.
 *
 * ## Determinism
 *
 * Fully deterministic: the vocabulary and the idf table are derived from the corpus in a
 * total order (ties broken lexicographically), and [embed] is a pure function of its input
 * and those tables. No model file, no floating-point nondeterminism beyond IEEE-754
 * arithmetic in a fixed iteration order, no network, no Android (freeze rule 8, ADR-005).
 */
class TermVectorEmbeddingProvider private constructor(
    private val vocabulary: Map<String, Int>,
    private val idf: DoubleArray,
) : EmbeddingProvider {

    val vocabularySize: Int get() = vocabulary.size

    override fun embed(text: String): FloatArray {
        val vector = FloatArray(vocabulary.size)
        val terms = RagTokenizer.tokenize(text)
        if (terms.isEmpty() || vocabulary.isEmpty()) return vector

        val termFrequencies = HashMap<String, Int>()
        for (term in terms) termFrequencies.merge(term, 1, Int::plus)

        for ((term, count) in termFrequencies) {
            val index = vocabulary[term] ?: continue // out-of-vocabulary: contributes nothing, never guessed at
            // log-tf damps repeated terms; idf is the corpus-derived importance.
            vector[index] = ((1.0 + ln(count.toDouble())) * idf[index]).toFloat()
        }

        var norm = 0.0
        for (value in vector) norm += value.toDouble() * value
        norm = sqrt(norm)
        if (norm > 0.0) for (i in vector.indices) vector[i] = (vector[i] / norm).toFloat()
        return vector
    }

    companion object {
        /**
         * Dimension ceiling. Not a tuning knob — a guard so a large corpus cannot make the
         * vector size unbounded. Reaching it drops the HIGHEST-df terms first (the least
         * discriminative, which idf already discounts), tie-broken lexicographically so the
         * result is total and reproducible.
         */
        const val DEFAULT_MAX_VOCABULARY = 20_000

        /**
         * [fit], but `null` when the corpus yields NO token at all — the fail-closed binding
         * a composition root should use.
         *
         * This exists because of a crash path this provider introduced. With
         * [HashingEmbeddingProvider], `embed` always returns a fixed-length vector, so
         * "providers always produce a usable vector" was an invariant nothing had to state.
         * A FITTED provider has no such guarantee: a corpus whose text is entirely
         * non-word characters tokenizes to nothing, the vocabulary is empty, and every vector
         * comes back empty — which `VectorIndex.build` refuses with `require(embedded.isNotEmpty())`,
         * turning a lexical-only degradation into a thrown exception during ingestion.
         *
         * Returning `null` instead hands the decision to the caller, where the design already
         * has a slot for it: `:rag` represents "no embedding provider" as `null`, and
         * `KnowledgeCorpus.ingest` answers an unbound provider by building no vector index and
         * letting retrieval degrade to lexical (Phase 0.4 §21). A provider that cannot embed
         * anything IS an unbound provider, so it should be represented the same way.
         */
        fun fitOrNull(
            texts: List<String>,
            maxVocabulary: Int = DEFAULT_MAX_VOCABULARY,
        ): TermVectorEmbeddingProvider? =
            if (texts.any { RagTokenizer.tokenize(it).isNotEmpty() }) {
                fit(texts, maxVocabulary)
            } else {
                null
            }

        /**
         * Fits vocabulary and idf from corpus [texts]. Called once per corpus at ingestion,
         * exactly where a real embedding model would be loaded once — so the wiring this
         * exercises is the wiring the production provider needs.
         *
         * Takes TEXTS rather than [Chunk]s on purpose. idf is a statistic of text; a chunk's
         * id and metadata cannot influence it, and requiring chunks would force the caller to
         * chunk before it can embed — a circular dependency, since the ingestion pipeline needs
         * the provider in order to embed the chunks it is about to produce. Callers that hold
         * chunks pass `chunks.map { it.text }`.
         *
         * One consequence, stated rather than hidden: when the caller fits from RAW document
         * text but embeds CHUNKS, the idf reflects document-level frequency while the vectors
         * are chunk-level. That is the conventional basis for idf and it keeps fitment
         * independent of a chunker's configuration; it is a choice, not an equivalence.
         */
        fun fit(
            texts: List<String>,
            maxVocabulary: Int = DEFAULT_MAX_VOCABULARY,
        ): TermVectorEmbeddingProvider {
            require(maxVocabulary > 0) { "maxVocabulary must be > 0" }

            val documentFrequency = HashMap<String, Int>()
            for (text in texts) {
                for (term in RagTokenizer.tokenize(text).toSet()) {
                    documentFrequency.merge(term, 1, Int::plus)
                }
            }

            val ordered = documentFrequency.entries
                .sortedWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
            val kept = if (ordered.size <= maxVocabulary) {
                ordered
            } else {
                // `ordered` is ascending by df, so the head is the rarest terms — keep them.
                ordered.take(maxVocabulary).sorted()
            }

            val n = texts.size
            val idf = DoubleArray(kept.size)
            kept.forEachIndexed { index, term ->
                val df = documentFrequency.getValue(term)
                // Same positive, BM25-family idf form the lexical index uses, so the two
                // dense/lexical halves weight term importance identically. The comparison
                // between them is then about MECHANISM (vector-space cosine vs BM25
                // saturation/length normalization), never about a differing idf convention.
                idf[index] = ln(1.0 + (n - df + 0.5) / (df + 0.5))
            }

            return TermVectorEmbeddingProvider(
                vocabulary = kept.withIndex().associate { (index, term) -> term to index },
                idf = idf,
            )
        }
    }
}
