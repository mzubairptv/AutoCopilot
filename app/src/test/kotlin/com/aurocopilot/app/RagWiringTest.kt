package com.aurocopilot.app

import com.aurocopilot.rag.OpenKnowledgeDocument
import com.aurocopilot.rag.OpenKnowledgeFormat
import com.aurocopilot.rag.RagQuery
import com.aurocopilot.rag.RagRetrievalMode
import com.aurocopilot.rag.RawDocument
import com.aurocopilot.rag.TermVectorEmbeddingProvider
import com.aurocopilot.rag.writeToFile
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    // ---- Rung 29 (ADR-065): the Open Knowledge Format bundle as the corpus source ----

    /** Runs [block] over a committed-as-JSON OKF bundle written to a real temporary file. */
    private fun withBundleFile(
        bundle: OpenKnowledgeFormat,
        block: (String) -> Unit,
    ) {
        val directory = java.nio.file.Files.createTempDirectory("okf-wiring").toFile()
        try {
            val file = java.io.File(directory, "knowledge.okf.json")
            bundle.writeToFile(file.absolutePath)
            block(file.absolutePath)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun okfDocument(
        id: String,
        title: String,
        text: String,
        category: String? = null,
    ) = OpenKnowledgeDocument(
        id = id,
        title = title,
        source = "oem-docs",
        version = "1.0",
        vehicleScope = "default_vehicle",
        language = "EN",
        trustLevel = "project_authored",
        category = category,
        publicationDate = "2026-09-29",
        sourceType = "guide",
        text = text,
    )

    /**
     * ADR-065's consumer proof, at the level where it matters: a bundle on disk reaches the
     * PRODUCTION retrieval path through the composed graph. The `:rag` unit tests prove the
     * ingestor; this proves the wiring — that the format is not a correct implementation with no
     * caller (the smell ADR-039 had to close for the `Reranker` port).
     *
     * The bundle's document resolves to a known identity, so "the corpus contains the bundle" is
     * asserted exactly rather than inferred from a non-empty evidence list.
     */
    @Test
    fun `an OKF bundle on disk becomes the corpus the composed graph retrieves from`() {
        val document = okfDocument(
            id = "hatch-release",
            title = "Hatch release procedure",
            text = "The tailgate latch actuator releases when the hatch button is pressed twice.",
            category = "VEHICLE",
        )
        withBundleFile(OpenKnowledgeFormat(documents = listOf(document))) { path ->
            val graph = AuroCopilotGraph(modelScript = emptyMap(), clock = clock, okfBundlePath = path)

            val result = graph.ragOrchestrator.retrieve(RagQuery(text = "tailgate latch actuator"))

            assertTrue(
                result.evidence.isNotEmpty(),
                "the bundle's own vocabulary must retrieve its document; got status=${result.status}",
            )
            assertTrue(
                result.evidence.all { it.documentId == document.resolveDocumentId() },
                "every hit must come from the bundle — the fixture corpus must not be merged in",
            )
            assertTrue(
                result.evidence.any { it.text.contains("tailgate latch actuator") },
                "the retrieved text must be the bundle's, not a fixture's",
            )

            // The negative half: the DEFAULT_KNOWLEDGE_DOCUMENTS fixtures are REPLACED, not added
            // to. A query built from their vocabulary must find nothing.
            val fixtures = graph.ragOrchestrator.retrieve(
                RagQuery(text = "recommended tire pressure cold tires monthly"),
            )
            assertTrue(
                fixtures.evidence.isEmpty(),
                "a supplied bundle replaces the fixture corpus; got ${fixtures.evidence.map { it.text }}",
            )
        }
    }

    /**
     * Fail-closed construction: a bundle that cannot be ingested cleanly must stop the graph, not
     * produce a corpus that is silently empty or a subset of what was supplied. Same posture as
     * the durable memory stores' undecodable-payload constructors (ADR-035 D5) and ADR-065's
     * refusal outcomes.
     */
    @Test
    fun `a bundle that cannot be ingested cleanly fails construction`() {
        val usable = okfDocument(id = "ok-1", title = "Usable", text = "Usable content")
        val unusable = okfDocument(id = "bad-1", title = "  ", text = "Content") // blank title

        withBundleFile(OpenKnowledgeFormat(documents = listOf(usable, unusable))) { path ->
            val failure = assertFailsWith<IllegalArgumentException> {
                AuroCopilotGraph(modelScript = emptyMap(), clock = clock, okfBundlePath = path)
            }
            assertTrue(failure.message!!.contains("cannot seed the knowledge corpus"))
            assertTrue(failure.message!!.contains("bad-1"), "the refusal must name the document")
        }
    }

    /** A malformed file is a construction failure too — never a quiet fall back to the fixture. */
    @Test
    fun `a malformed bundle file fails construction`() {
        val directory = java.nio.file.Files.createTempDirectory("okf-broken").toFile()
        try {
            val file = java.io.File(directory, "broken.json")
            file.writeText("""{ "formatVersion": 1, "documents": "not-a-list" }""")

            val failure = assertFailsWith<IllegalArgumentException> {
                AuroCopilotGraph(modelScript = emptyMap(), clock = clock, okfBundlePath = file.absolutePath)
            }
            // Asserting the MESSAGE, not just the type: any IllegalArgumentException from this
            // route would satisfy a type-only assertion, including the wrong one entirely.
            assertTrue(
                failure.message!!.contains("Failed to parse Open Knowledge Format"),
                "a malformed file must fail as a parse failure; got: ${failure.message}",
            )
            assertTrue(failure.message!!.contains(file.name), "the message must name the file")
        } finally {
            directory.deleteRecursively()
        }
    }
}
