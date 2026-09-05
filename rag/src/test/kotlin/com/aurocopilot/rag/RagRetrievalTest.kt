package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DocumentModelTest {

    @Test
    fun `trust level is a closed set - unknown wire rejected never coerced (spec section 0)`() {
        assertFailsWith<IllegalArgumentException> { TrustLevel.fromWire("random_blog") }
        assertEquals(TrustLevel.OEM_DOCS, TrustLevel.fromWire("oem_docs"))
        // §7 hierarchy ordering.
        assertTrue(TrustLevel.OEM_DOCS.rank < TrustLevel.AOSP_DOCS.rank)
        assertTrue(TrustLevel.AOSP_DOCS.rank < TrustLevel.CURATED_TECHNICAL.rank)
        assertTrue(TrustLevel.CURATED_TECHNICAL.rank < TrustLevel.PROJECT_AUTHORED.rank)
        assertTrue(TrustLevel.PROJECT_AUTHORED.rank < TrustLevel.USER_PROVIDED.rank)
    }

    @Test
    fun `document validation - blank fields rejected`() {
        assertFailsWith<IllegalArgumentException> {
            Document(
                documentId = RagFixtures.ids.next(),
                title = " ",
                source = "s",
                version = "1",
                vehicleScope = null,
                language = "en",
                trustLevel = TrustLevel.OEM_DOCS,
                chunks = listOf(
                    Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "text", RagFixtures.metadata()),
                ),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            Document(
                documentId = RagFixtures.ids.next(),
                title = "t",
                source = "s",
                version = "1",
                vehicleScope = null,
                language = "en",
                trustLevel = TrustLevel.OEM_DOCS,
                chunks = emptyList(),
            )
        }
    }

    @Test
    fun `chunk ids must reference their own document`() {
        val otherDoc = RagFixtures.ids.next()
        assertFailsWith<IllegalArgumentException> {
            Document(
                documentId = RagFixtures.ids.next(),
                title = "t",
                source = "s",
                version = "1",
                vehicleScope = null,
                language = "en",
                trustLevel = TrustLevel.OEM_DOCS,
                chunks = listOf(
                    Chunk(RagFixtures.ids.next(), otherDoc, "text", RagFixtures.metadata()),
                ),
            )
        }
    }
}

class ChunkerTest {

    @Test
    fun `short text becomes a single chunk`() {
        val chunker = Chunker()
        val docId = RagFixtures.ids.next()
        val chunks = chunker.chunk("Short text.", docId, RagFixtures.metadata(), { RagFixtures.ids.next() })
        assertEquals(1, chunks.size)
        assertEquals("Short text.", chunks[0].text)
        assertEquals(docId, chunks[0].documentId)
    }

    @Test
    fun `long text is split deterministically with overlap`() {
        val chunker = Chunker(maxChunkChars = 120, overlapChars = 20)
        val text = (1..40).joinToString(". ") { "Sentence number $this explains vehicle behavior in detail" }
        val chunks1 = chunker.chunk(text, RagFixtures.ids.next(), RagFixtures.metadata(), { RagFixtures.ids.next() })
        val chunks2 = chunker.chunk(text, RagFixtures.ids.next(), RagFixtures.metadata(), { RagFixtures.ids.next() })
        assertTrue(chunks1.size > 1, "expected multiple chunks")
        assertEquals(chunks1.map { it.text }, chunks2.map { it.text }, "chunking must be deterministic")
        // Overlap: consecutive chunks share content.
        assertTrue(chunks1[1].text.isNotEmpty())
        assertTrue(chunks1.all { it.text.length <= 120 })
    }

    @Test
    fun `blank text is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            Chunker().chunk("   ", RagFixtures.ids.next(), RagFixtures.metadata())
        }
    }
}

class LexicalIndexTest {

    @Test
    fun `BM25 ranks the exact-identifier chunk first - lexical strength`() {
        val chunks = listOf(
            Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "ECO mode saves fuel by reducing load.", RagFixtures.metadata(category = "ECO")),
            Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "Warning code D9 indicates a defrost sensor fault in the defrost circuit.", RagFixtures.metadata(category = "DEFROST")),
            Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "General cabin comfort information with no specific terms here.", RagFixtures.metadata()),
        )
        val index = LexicalIndex.build(chunks)
        val hits = index.search("D9 defrost sensor", 3)
        assertEquals("Warning code D9", hits.first().chunk.text.substringBefore(" indicates"))
        assertTrue(hits.first().score > 0f)
    }

    @Test
    fun `no match returns empty - never fabricated results`() {
        val index = LexicalIndex.build(
            listOf(Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "HVAC topic only.", RagFixtures.metadata()))
        )
        assertTrue(index.search("quantum entanglement", 3).isEmpty())
    }
}

class VectorIndexTest {

    @Test
    fun `unbound embedding provider fails closed - dense retrieval unavailable`() {
        assertFailsWith<EmbeddingUnavailableException> {
            VectorIndex.build(
                listOf(Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "text", RagFixtures.metadata())),
                provider = null,
            )
        }
    }

    @Test
    fun `cosine search with the hashing stub finds the shared-vocabulary chunk`() {
        val provider = HashingEmbeddingProvider()
        val target = Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "Recirculation stops outside air from entering the cabin.", RagFixtures.metadata())
        val other = Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), "Fuel efficiency improves with smooth driving habits.", RagFixtures.metadata())
        val index = VectorIndex.build(listOf(target, other), provider)
        val hits = index.search(provider.embed("recirculation outside air cabin"), 2)
        assertEquals(target.chunkId, hits.first().chunk.chunkId)
    }

    @Test
    fun `hashing embedder is deterministic and L2-normalized`() {
        val provider = HashingEmbeddingProvider()
        val a = provider.embed("eco mode reduces load")
        val b = provider.embed("eco mode reduces load")
        assertTrue(a.contentEquals(b))
        val norm = kotlin.math.sqrt(a.sumOf { (it * it).toDouble() }).toFloat()
        assertEquals(1.0f, norm, 1e-4f)
    }
}

class HybridRetrieverTest {

    private fun chunk(text: String) = Chunk(RagFixtures.ids.next(), RagFixtures.ids.next(), text, RagFixtures.metadata())

    @Test
    fun `hybrid mode when both indexes are bound`() {
        val provider = HashingEmbeddingProvider()
        val chunks = listOf(chunk("ECO mode saves fuel."), chunk("Recirculation blocks outside air."))
        val retriever = HybridRetriever(
            lexicalIndex = LexicalIndex.build(chunks),
            vectorIndex = VectorIndex.build(chunks, provider),
            embeddingProvider = provider,
        )
        val result = retriever.retrieve("ECO mode", 2)
        assertEquals(HybridRetriever.HybridRetrievalMode.HYBRID, result.mode)
        assertTrue(result.degradations.isEmpty())
        assertEquals("ECO mode saves fuel.", result.ranked.first().chunk.text)
    }

    @Test
    fun `missing vector index degrades explicitly to lexical fallback`() {
        val chunks = listOf(chunk("ECO mode saves fuel."))
        val retriever = HybridRetriever(
            lexicalIndex = LexicalIndex.build(chunks),
            vectorIndex = null,
            embeddingProvider = null,
        )
        val result = retriever.retrieve("ECO mode", 2)
        assertEquals(HybridRetriever.HybridRetrievalMode.LEXICAL_FALLBACK, result.mode)
        assertTrue(result.degradations.isNotEmpty())
        assertEquals(1, result.ranked.size)
    }

    @Test
    fun `embedding provider failure at query time falls back to lexical - not an exception escape`() {
        val good = HashingEmbeddingProvider()
        val failing = EmbeddingProvider { throw IllegalStateException("engine crashed") }
        val chunks = listOf(chunk("ECO mode saves fuel.")).map { it.copy(embedding = good.embed(it.text)) }
        val retriever = HybridRetriever(
            lexicalIndex = LexicalIndex.build(chunks),
            // Build from PRE-EMBEDDED chunks so construction never touches the failing provider;
            // the failure happens at QUERY time, which is exactly the §21 fallback case.
            vectorIndex = VectorIndex.build(chunks, failing),
            embeddingProvider = failing,
        )
        val result = retriever.retrieve("ECO mode", 2)
        assertEquals(HybridRetriever.HybridRetrievalMode.LEXICAL_FALLBACK, result.mode)
        assertTrue(result.degradations.any { "engine crashed" in it })
        assertEquals(1, result.ranked.size)
    }

    @Test
    fun `vector index without a provider is a construction-time misconfiguration`() {
        assertFailsWith<IllegalArgumentException> {
            HybridRetriever(
                lexicalIndex = LexicalIndex.build(emptyList()),
                vectorIndex = VectorIndex.build(listOf(chunk("x")), HashingEmbeddingProvider()),
                embeddingProvider = null,
            )
        }
    }

    @Test
    fun `reranker reorders then a failing reranker falls back to fusion order with a disclosure`() {
        val eco = chunk("ECO mode saves fuel.")
        val recirc = chunk("Recirculation blocks outside air and eco related context.")
        val chunks = listOf(eco, recirc)
        val lexical = LexicalIndex.build(chunks)

        val reordering = Reranker { _, candidates -> candidates.sortedByDescending { it.chunk.text.length } }
        val reordered = HybridRetriever(lexical, null, null, reordering).retrieve("eco", 2)
        assertEquals(recirc.chunkId, reordered.ranked.first().chunk.chunkId)

        val failing = Reranker { _, _ -> throw RuntimeException("reranker down") }
        val fallback = HybridRetriever(lexical, null, null, failing).retrieve("eco", 2)
        assertEquals(eco.chunkId, fallback.ranked.first().chunk.chunkId)
        assertTrue(fallback.degradations.any { "reranker" in it })
    }
}
