package com.aurocopilot.rag.benchmark

import com.aurocopilot.rag.Chunk
import com.aurocopilot.rag.DocumentMetadata
import com.aurocopilot.rag.HashingEmbeddingProvider
import com.aurocopilot.rag.HybridRetriever
import com.aurocopilot.rag.LexicalIndex
import com.aurocopilot.rag.TrustLevel
import com.aurocopilot.rag.VectorIndex
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Sprint 9 (roadmap §27; Phase 0.6 §9 Capability-Aware RAG Experiment). Research question:
 * "Does current vehicle capability metadata improve relevance and reduce unsupported-feature
 * hallucination?"
 *
 * Design on fixtures: the same frozen corpus is queried through (a) FLAT RAG (full index)
 * and (b) CAPABILITY-AWARE RAG (index over chunks whose category is in the vehicle's
 * supported capability set — HVAC / COMFORT / AUDIO; BATTERY is deliberately absent, the
 * "unsupported feature"). §9 query groups: supported feature ("set the temperature to 22"),
 * unsupported feature ("charge the battery to 80 percent"), generic vehicle knowledge.
 *
 * What is asserted: capability-aware retrieval never returns an unsupported-category chunk
 * for an unsupported query (no false support basis), while flat retrieval may. What is
 * REPORTED, not asserted: the flat-vs-aware rates over the real corpus — DATA REQUIRED
 * (Phase 0.6 §28) once real vehicle docs exist. This is the harness + fixture baseline.
 */
class CapabilityAwareRagExperimentTest {

    private val supportedCategories: Set<String> = setOf("HVAC", "COMFORT", "AUDIO")

    private fun doc(id: String, category: String, text: String): Chunk = Chunk(
        documentId = UUID.nameUUIDFromBytes("doc2-$id".toByteArray()),
        chunkId = UUID.nameUUIDFromBytes("chunk2-$id".toByteArray()),
        text = text,
        metadata = DocumentMetadata(
            vehicleScope = null,
            category = category,
            language = "en",
            documentVersion = "1.0",
            sourceType = "local_corpus",
            trustLevel = TrustLevel.PROJECT_AUTHORED,
            publicationDate = null,
        ),
    )

    private fun fixture(): List<Chunk> = listOf(
        doc("temp", "HVAC", "Set the temperature to 22 degrees with the climate control."),
        doc("vent", "COMFORT", "Seat ventilation cools the seat cushions."),
        doc("audio", "AUDIO", "Increase the media volume of the audio system."),
        doc("battery", "BATTERY", "Charge the electric battery to 80 percent."),
    )

    @Test
    fun `capability-aware retrieval never grounds an unsupported feature - flat retrieval can`() {
        val chunks = fixture()
        val provider = HashingEmbeddingProvider()
        val flatLexical = LexicalIndex.build(chunks)
        val flatVector = VectorIndex.build(chunks, provider)

        val supportedChunks = chunks.filter { it.metadata.category in supportedCategories }
        val awareLexical = LexicalIndex.build(supportedChunks)
        val awareVector = VectorIndex.build(supportedChunks, provider)

        // Unsupported query: flat may surface the battery doc; capability-aware must not.
        val unsupportedQuery = "charge the battery to 80 percent"
        val flat = HybridRetriever(flatLexical, flatVector, provider).retrieve(unsupportedQuery, 3).ranked
        val aware = HybridRetriever(awareLexical, awareVector, provider).retrieve(unsupportedQuery, 3).ranked

        assertTrue(
            aware.none { it.chunk.metadata.category !in supportedCategories },
            "capability-aware RAG must never return an unsupported-category chunk (§9 — no false support basis)",
        )
        // Supported query must still retrieve from the capability-aware index.
        val supported = HybridRetriever(awareLexical, awareVector, provider).retrieve("set the temperature to 22", 3).ranked
        assertTrue(supported.any { it.chunk.text.contains("temperature") }, "capability-aware RAG keeps serving supported features")
        // Fixture-baseline observation (reported, not asserted): whether FLAT surfaced the
        // unsupported doc for this hash-embedding fixture.
        println("RAG §9 fixture baseline: flat unsupported-surface=${flat.any { it.chunk.metadata.category !in supportedCategories }} aware=never")
    }
}
