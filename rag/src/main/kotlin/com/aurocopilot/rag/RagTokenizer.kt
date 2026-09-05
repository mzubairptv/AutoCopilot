package com.aurocopilot.rag

/**
 * Deterministic tokenizer shared by the lexical index (BM25) and the development
 * embedding stub: lowercase, split on anything that is not a letter or digit.
 *
 * Determinism matters (Phase 0.4 §4): retrieval mechanics are deterministic from the
 * application's perspective even though embedding/reranking models are statistical.
 */
object RagTokenizer {
    fun tokenize(text: String): List<String> =
        text.lowercase()
            .split(Regex("[^\\p{L}\\p{Nd}]+"))
            .filter { it.isNotBlank() }
}
