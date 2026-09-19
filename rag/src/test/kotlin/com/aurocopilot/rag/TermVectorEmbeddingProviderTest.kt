package com.aurocopilot.rag

import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Rung 23 (`ADR-039`) — the fitted term-vector provider, tested directly rather than only
 * through retrieval metrics.
 *
 * Why direct: a benchmark can only report that a configuration scored some number. It cannot
 * tell the difference between a provider that is doing something real and a provider that is
 * quietly returning the same vector for everything — both would produce plausible-looking
 * metrics. These tests pin the mechanism.
 */
class TermVectorEmbeddingProviderTest {

    private fun chunk(id: String, text: String) = Chunk(
        documentId = UUID.nameUUIDFromBytes("doc-$id".toByteArray()),
        chunkId = UUID.nameUUIDFromBytes("chunk-$id".toByteArray()),
        text = text,
        metadata = DocumentMetadata(
            vehicleScope = null,
            category = null,
            language = "en",
            documentVersion = "1.0",
            sourceType = "test",
            trustLevel = TrustLevel.PROJECT_AUTHORED,
            publicationDate = null,
        ),
    )

    private val corpus = listOf(
        chunk("a", "cabin temperature control panel thermostat"),
        chunk("b", "ventilated seat cushion perforations"),
        chunk("c", "media volume dial steering wheel"),
    )

    private fun norm(v: FloatArray): Double =
        kotlin.math.sqrt(v.sumOf { it.toDouble() * it })

    @Test
    fun `embeddings are deterministic and L2-normalized`() {
        val provider = TermVectorEmbeddingProvider.fit(corpus.map { it.text })

        val first = provider.embed("cabin temperature")
        val second = provider.embed("cabin temperature")

        assertTrue(first.contentEquals(second), "the same text must embed to the same vector")
        assertEquals(1.0, norm(first), 1e-5, "an in-vocabulary text must be L2-normalized")
        assertTrue(first.any { it != 0.0f }, "a text with in-vocabulary terms must not embed to zero")
    }

    @Test
    fun `out-of-vocabulary text embeds to the zero vector, never to a guess`() {
        val provider = TermVectorEmbeddingProvider.fit(corpus.map { it.text })

        val vector = provider.embed("helicopter submarine")

        assertTrue(vector.all { it == 0.0f }, "OOV terms must contribute nothing rather than being coerced")
        assertEquals(0.0, norm(vector), 1e-6)
    }

    /**
     * The idf half must be real: a term occurring in every document must weigh less than one
     * occurring in a single document. If this failed, the provider would be a plain term
     * counter wearing an embedding's clothes.
     */
    @Test
    fun `rarer terms weigh more than corpus-wide terms`() {
        val repeated = List(3) { index -> chunk("common-$index", "cabin reading $index") }
        val provider = TermVectorEmbeddingProvider.fit((repeated + chunk("once", "cabin thermostat")).map { it.text })

        // Both terms live in ONE chunk, so this compares two components of a single vector —
        // L2 normalization scales them equally and preserves the ratio. Comparing
        // `embed("cabin")` against `embed("thermostat")` would NOT work: each is a single
        // non-zero component, so each normalizes to magnitude 1.0 and the idf difference
        // becomes invisible. (The first draft of this test made exactly that mistake.)
        val document = provider.embed("cabin thermostat")
        val common = VectorIndex.cosine(provider.embed("cabin"), document)
        val rare = VectorIndex.cosine(provider.embed("thermostat"), document)

        assertTrue(
            common > 0.0f,
            "‘cabin’ must still match the document it appears in, got $common",
        )
        assertTrue(
            rare > common,
            "‘thermostat’ (df=1) must carry more idf weight than ‘cabin’ (df=4): rare=$rare common=$common",
        )
    }

    /**
     * The honest limit, asserted rather than discovered later: this provider is a lexical
     * vector-space model, so a true paraphrase shares no dimension and cosine is zero. It is
     * NOT a semantic model and must never be reported as having paraphrase capability.
     */
    @Test
    fun `a paraphrase with no shared term is orthogonal - the documented limit`() {
        val provider = TermVectorEmbeddingProvider.fit(corpus.map { it.text })

        // "make it colder in here" vs the cabin-temperature chunk: no shared content term.
        val query = provider.embed("make it colder in here")
        val target = provider.embed("cabin temperature control panel thermostat")

        assertEquals(0.0f, VectorIndex.cosine(query, target), 1e-6f)
    }

    @Test
    fun `shared vocabulary produces real similarity, and a disjoint chunk is orthogonal`() {
        val provider = TermVectorEmbeddingProvider.fit(corpus.map { it.text })

        val query = provider.embed("cabin temperature")
        // Same-length candidates, so the comparison isolates OVERLAP rather than length:
        // both have two terms, one shares two of the query's, the other shares one.
        val sharesBoth = VectorIndex.cosine(query, provider.embed("cabin temperature"))
        val sharesOne = VectorIndex.cosine(query, provider.embed("cabin ventilated"))
        val unrelated = VectorIndex.cosine(query, provider.embed("media volume"))

        assertEquals(1.0f, sharesBoth, 1e-5f, "an identical text must be the query's own direction")
        assertTrue(sharesBoth > sharesOne, "two shared terms must beat one: $sharesBoth vs $sharesOne")
        assertEquals(0.0f, unrelated, 1e-6f, "a disjoint chunk must be orthogonal, not weakly similar")
    }

    /**
     * The crash path this provider introduced, and its fix.
     *
     * With the hashing stub, `embed` always returned a fixed-length vector, so "providers
     * always produce a usable vector" was an invariant nothing had to state. A fitted provider
     * has no such guarantee: a corpus of non-word characters tokenizes to nothing, the
     * vocabulary is empty, and `VectorIndex.build`'s `require(embedded.isNotEmpty())` would turn
     * a lexical-only degradation into an exception thrown during ingestion.
     */
    @Test
    fun `fitOrNull refuses to bind a provider that could not embed anything`() {
        assertNull(
            TermVectorEmbeddingProvider.fitOrNull(listOf("...", "---", "?! ")),
            "a corpus with no tokenizable text must bind as UNBOUND, not as a provider that throws later",
        )
        assertNull(
            TermVectorEmbeddingProvider.fitOrNull(emptyList()),
            "an empty corpus must bind as unbound",
        )
        assertNotNull(
            TermVectorEmbeddingProvider.fitOrNull(listOf("cabin temperature")),
            "a corpus with real text must still bind",
        )
    }

    @Test
    fun `ingesting a corpus with no tokenizable text degrades to lexical rather than throwing`() {
        val ingested = KnowledgeCorpus.ingest(
            rawDocuments = listOf(
                RawDocument(
                    title = "punctuation only",
                    source = "local://punctuation",
                    version = "1.0",
                    vehicleScope = null,
                    language = "en",
                    trustLevelWire = "oem_docs",
                    category = null,
                    publicationDate = null,
                    sourceType = "local_corpus",
                    text = "...",
                ),
            ),
            chunker = Chunker(),
            embeddingProvider = TermVectorEmbeddingProvider.fitOrNull(listOf("...")),
        )

        assertNull(
            ingested.corpus.currentVectorIndex,
            "with an unbound provider the corpus must carry no vector index (Phase 0.4 §21 lexical fallback)",
        )
        assertEquals(1, ingested.report.acceptedDocumentIds.size, "the document itself is not corrupt — it must still be ingested")
    }

    @Test
    fun `the vocabulary cap keeps the rarest terms, deterministically`() {
        val provider = TermVectorEmbeddingProvider.fit(corpus.map { it.text }, maxVocabulary = 2)

        assertEquals(2, provider.vocabularySize, "the cap must bound the vocabulary")
        // Across the corpus, "cabin"/"control"/"panel"/"thermostat"/"ventilated"/... are all
        // df=1; ties are broken lexicographically, so the kept pair is the two smallest.
        val embedded = provider.embed("cabin control")
        assertTrue(embedded.any { it != 0.0f }, "a kept term must still embed")
    }
}
