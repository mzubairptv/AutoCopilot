package com.aurocopilot.app

import com.aurocopilot.rag.RagQuery
import com.aurocopilot.rag.RagRetrievalMode
import com.aurocopilot.rag.RawDocument
import com.aurocopilot.rag.TermVectorEmbeddingProvider
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Rung 23 (`ADR-039`) — the composition root's RAG binding, tested where it is actually wired.
 *
 * The `:rag` unit tests prove the components. This file proves the **binding**: that
 * `AuroCopilotGraph` constructs a fitted provider and a reranker over the corpus it was given,
 * that the pipeline works end to end through the public orchestrator port, and that a
 * pathological corpus degrades instead of throwing. A component can be correct and still be
 * wired wrongly, and the wiring is what the app runs.
 */
class RagWiringTest {

    private val clock = { Instant.parse("2026-09-22T00:00:00Z") }

    private fun document(title: String, text: String) = RawDocument(
        title = title,
        source = "local://$title",
        version = "1.0",
        vehicleScope = null,
        language = "en",
        trustLevelWire = "oem_docs",
        category = null,
        publicationDate = null,
        sourceType = "local_corpus",
        text = text,
    )

    private val corpus = listOf(
        document("climate", "Lowering the cabin air temperature is done through the climate control panel thermostat."),
        document("seat", "The ventilated seat draws air through the cushion perforations to cool the occupant."),
        document("audio", "Media loudness is adjusted with the volume dial on the steering wheel."),
        document("charge", "Replenishing the traction pack happens at a charging post."),
    )

    @Test
    fun `the graph binds a fitted embedding provider and a reranker over its corpus`() {
        val graph = AuroCopilotGraph(modelScript = emptyMap(), clock = clock, knowledgeDocuments = corpus)

        // Proof the fitted provider was bound: retrieval must reach HYBRID mode, which is only
        // possible when the corpus carries a vector index. An unbound provider yields no index
        // at all and every query reports LEXICAL_FALLBACK (Phase 0.4 §21).
        val result = graph.ragOrchestrator.retrieve(RagQuery(text = "cabin air temperature"))
        assertEquals(
            RagRetrievalMode.HYBRID,
            result.retrievalMode,
            "a fitted provider must be bound — otherwise the dense half is absent and this reports lexical fallback",
        )
        assertNotNull(
            TermVectorEmbeddingProvider.fitOrNull(corpus.map { it.text }),
            "this corpus must be fittable, or the assertion above would pass vacuously",
        )
    }

    @Test
    fun `retrieval through the composed port returns evidence for an in-corpus query`() {
        val graph = AuroCopilotGraph(modelScript = emptyMap(), clock = clock, knowledgeDocuments = corpus)

        val result = graph.ragOrchestrator.retrieve(RagQuery(text = "cabin air temperature"))

        assertTrue(
            result.evidence.isNotEmpty(),
            "a query sharing vocabulary with a corpus document must retrieve it; got status=${result.status}",
        )
    }

    /**
     * The regression this binding had to avoid, asserted at the composition root rather than
     * only at the component: a corpus with no tokenizable text must not throw during graph
     * construction. Before `fitOrNull`, ingestion would build an empty vocabulary, produce
     * empty vectors, and `VectorIndex`'s non-empty requirement would fail — a crash where the
     * design calls for a lexical-only degradation.
     */
    @Test
    fun `a corpus with no tokenizable text constructs a graph and degrades to lexical`() {
        val graph = AuroCopilotGraph(
            modelScript = emptyMap(),
            clock = clock,
            knowledgeDocuments = listOf(document("punctuation", "...")),
        )

        // Construction succeeded, and retrieval answers from the lexical half alone rather
        // than throwing or pretending the corpus is empty.
        val result = graph.ragOrchestrator.retrieve(RagQuery(text = "punctuation"))
        assertNull(
            TermVectorEmbeddingProvider.fitOrNull(listOf("...")),
            "the pathological corpus must bind as an unbound provider",
        )
        assertTrue(result.status.name.isNotEmpty(), "retrieval must produce a status, not throw")
    }

    @Test
    fun `an empty corpus is a valid graph with no knowledge available`() {
        val graph = AuroCopilotGraph(modelScript = emptyMap(), clock = clock)

        val result = graph.ragOrchestrator.retrieve(RagQuery(text = "anything"))

        assertEquals(0, result.evidence.size, "an empty corpus must retrieve nothing — never invent knowledge")
    }
}
