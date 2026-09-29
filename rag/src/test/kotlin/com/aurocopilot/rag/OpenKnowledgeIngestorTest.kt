package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Ingestion-boundary tests for the Open Knowledge Format.
 *
 * `:rag`'s tests bind `kotlin.test` (JUnit 4 binding on this module's classpath) — not JUnit 5.
 *
 * The load-bearing property in this file is NOT "the good bundle gets in". It is that a bundle
 * which cannot be ingested **changes nothing**: no partial corpus, no wiped corpus, no version
 * bump — and that the refusal says why.
 */
class OpenKnowledgeIngestorTest {

    private val chunker = Chunker()

    private fun document(
        id: String? = "doc-001",
        title: String? = "Title",
        trustLevel: String? = "project_authored",
        text: String? = "Content",
        sourceType: String? = "guide",
        language: String? = "EN",
    ) = OpenKnowledgeDocument(
        id = id,
        title = title,
        source = "project-authored",
        version = "1.0",
        language = language,
        trustLevel = trustLevel,
        sourceType = sourceType,
        text = text,
    )

    private fun bundle(vararg documents: OpenKnowledgeDocument, formatVersion: Int = 1) =
        OpenKnowledgeFormat(formatVersion = formatVersion, documents = documents.toList())

    private fun ingestor(corpus: KnowledgeCorpus, embeddingProvider: EmbeddingProvider? = null) =
        OpenKnowledgeIngestor(corpus, chunker, embeddingProvider)

    private fun ingested(report: OpenKnowledgeIngestionReport): IngestionReport =
        report.corpusReport ?: fail("expected an ingestion; got ${report.outcome} — ${report.problem}")

    private fun documentsOf(corpus: KnowledgeCorpus, id: String): Document =
        corpus.currentDocuments.single { it.documentId == document(id = id).resolveDocumentId() }

    /** A comparable snapshot of everything a refused ingestion must leave alone. */
    private fun snapshot(corpus: KnowledgeCorpus): Triple<Int, List<java.util.UUID>, List<List<String>>> =
        Triple(
            corpus.currentVersion,
            corpus.currentDocuments.map { it.documentId },
            corpus.currentDocuments.map { doc -> doc.chunks.map { it.text } },
        )

    // ------------------------------------------------------------- replace

    @Test
    fun `ingestAndReplace ingests every valid document`() {
        val corpus = KnowledgeCorpus.empty()
        val okf = bundle(
            document(id = "doc-001", title = "HVAC Guide", text = "Set temperature to 22°C."),
            document(id = "doc-002", title = "Audio Guide", text = "Volume range is 0-100."),
        )

        val report = ingestor(corpus).ingestAndReplace(okf, corpusVersion = 1)

        assertEquals(IngestionOutcome.INGESTED, report.outcome)
        assertNull(report.problem)
        assertTrue(report.isFullySuccessful)
        assertEquals(1, report.formatReport.formatVersion)
        assertEquals(2, report.formatReport.totalDocuments)
        assertEquals(2, report.formatReport.validDocuments)
        assertEquals(2, ingested(report).acceptedDocumentIds.size)
        assertTrue(ingested(report).excluded.isEmpty())

        assertEquals(1, corpus.currentVersion)
        assertEquals(2, corpus.currentDocuments.size)
    }

    /**
     * The refusal this rung's audit added. A bundle with one unusable document used to be
     * committed as "the survivors", so the caller's corpus silently became a SUBSET of the bundle
     * it handed over, with only a boolean to say so. Now the whole ingestion is refused and the
     * corpus is byte-identical to what it was.
     */
    @Test
    fun `a format-invalid document refuses the whole bundle and leaves a populated corpus untouched`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        ingestor.ingestAndReplace(
            bundle(
                document(id = "doc-001", title = "Kept", text = "Original content"),
                document(id = "doc-002", title = "Also kept", text = "More original content"),
            ),
            corpusVersion = 1,
        )
        val before = snapshot(corpus)

        val report = ingestor.ingestAndReplace(
            bundle(
                document(id = "doc-003", title = "Usable", text = "New content"),
                document(id = "doc-004", title = ""), // blank title — unusable
            ),
            corpusVersion = 2,
        )

        assertEquals(IngestionOutcome.REFUSED_FORMAT_INVALID, report.outcome)
        assertNull(report.corpusReport, "nothing was ingested, so there is no corpus report to show")
        assertTrue(!report.isFullySuccessful)

        val rejected = report.formatReport.documentValidations.single { !it.isValid }
        assertEquals("doc-004", rejected.bundleId)
        assertTrue(rejected.invalidFields.contains("title"))
        assertTrue(report.problem!!.contains("doc-004"))
        assertTrue(report.problem!!.contains("title"))

        assertEquals(before, snapshot(corpus), "a refused replace must not touch the corpus")
        assertEquals(1, corpus.currentVersion, "and must not bump the version")
        assertEquals(2, corpus.currentDocuments.size)
    }

    /**
     * The second half of the same refusal: an EMPTY bundle replacing a populated corpus would
     * destroy a knowledge base while reporting success over nothing.
     */
    @Test
    fun `an empty bundle cannot replace a populated corpus`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        ingestor.ingestAndReplace(bundle(document(id = "doc-001")), corpusVersion = 1)
        val before = snapshot(corpus)

        val report = ingestor.ingestAndReplace(bundle(), corpusVersion = 2)

        assertEquals(IngestionOutcome.REFUSED_EMPTY_BUNDLE, report.outcome)
        assertNull(report.corpusReport)
        assertTrue(!report.isFullySuccessful)
        assertTrue(report.problem!!.contains("no documents"))
        assertEquals(before, snapshot(corpus))
        assertEquals(1, corpus.currentVersion)
    }

    /**
     * The sanctioned route to partial ingestion: the caller filters the bundle in its own code, so
     * "I know some rows are unusable and I want the rest" is stated and auditable rather than
     * implied by a switch.
     */
    @Test
    fun `a partially-usable bundle is ingestible when the caller filters it explicitly`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        val okf = bundle(
            document(id = "doc-001", title = "Usable", text = "New content"),
            document(id = "doc-002", title = ""), // unusable
        )

        val filtered = okf.copy(documents = okf.documents.filter { it.validate().isEmpty() })
        val report = ingestor.ingestAndReplace(filtered, corpusVersion = 1)

        assertEquals(IngestionOutcome.INGESTED, report.outcome)
        assertTrue(report.isFullySuccessful)
        assertEquals(1, corpus.currentDocuments.size)
    }

    /**
     * The convention the format's own example documents: `trustLevel` is the closed-enum WIRE
     * value (`project_authored`); the enum constant's name is not an accepted spelling, and it is
     * caught at the format stage rather than silently excluding the document later.
     */
    @Test
    fun `an unknown trust level refuses the bundle`() {
        val corpus = KnowledgeCorpus.empty()

        val report = ingestor(corpus).ingestAndReplace(
            bundle(document(id = "doc-001", trustLevel = "PROJECT_AUTHORED")),
            corpusVersion = 1,
        )

        assertEquals(IngestionOutcome.REFUSED_FORMAT_INVALID, report.outcome)
        assertTrue(
            report.formatReport.documentValidations[0].invalidFields
                .contains(OpenKnowledgeDocument.TRUST_LEVEL_UNKNOWN_FIELD)
        )
        assertTrue(report.problem!!.contains(OpenKnowledgeDocument.TRUST_LEVEL_UNKNOWN_FIELD))
        assertEquals(0, corpus.currentDocuments.size)
        assertEquals(0, corpus.currentVersion, "a refused ingestion of an empty corpus is still no ingestion")
    }

    // -------------------------------------------------------------- append

    @Test
    fun `ingestAndAppend adds new documents to the existing corpus`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        ingestor.ingestAndReplace(
            bundle(document(id = "doc-001", title = "First Doc", text = "First content")),
            corpusVersion = 1,
        )

        val report = ingestor.ingestAndAppend(
            bundle(document(id = "doc-002", title = "Second Doc", text = "Second content")),
            corpusVersion = 2,
        )

        assertEquals(IngestionOutcome.INGESTED, report.outcome)
        assertEquals(2, ingested(report).acceptedDocumentIds.size)
        assertEquals(2, corpus.currentDocuments.size)
        assertEquals(2, corpus.currentVersion)
    }

    /** Append is an upsert keyed on document identity, so a re-stated document REPLACES its entry. */
    @Test
    fun `ingestAndAppend upserts by document identity`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        ingestor.ingestAndReplace(
            bundle(document(id = "doc-001", title = "First Doc", text = "First content")),
            corpusVersion = 1,
        )

        ingestor.ingestAndAppend(
            bundle(
                document(id = "doc-001", title = "First Doc", text = "First content, revised"),
                document(id = "doc-002", title = "Second Doc", text = "Second content"),
            ),
            corpusVersion = 2,
        )

        assertEquals(2, corpus.currentDocuments.size)
        assertEquals("First content, revised", documentsOf(corpus, "doc-001").chunks.single().text)
    }

    @Test
    fun `ingestAndAppend does not duplicate a re-ingested bundle`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        val okf = bundle(
            document(id = "doc-001", title = "First Doc", text = "First content"),
            document(id = "doc-002", title = "Second Doc", text = "Second content"),
        )

        ingestor.ingestAndReplace(okf, corpusVersion = 1)
        ingestor.ingestAndAppend(okf, corpusVersion = 2)

        assertEquals(2, corpus.currentDocuments.size)
    }

    /**
     * The reason append rebuilds from the ORIGINAL source text instead of reading the corpus back:
     * a `Document` is already chunked, so reconstructing its text by joining chunks re-introduces
     * the chunker's 100-char overlap as duplicated text. The first document is deliberately long
     * enough (> 800 chars) to produce several chunks, which is where that corruption would show.
     */
    @Test
    fun `ingestAndAppend leaves an existing document's text byte-identical`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        val longText = (1..40).joinToString(" ") { "Sentence $it about cabin climate control." }
        assertTrue(longText.length > Chunker.DEFAULT_MAX_CHARS, "fixture must span multiple chunks")

        ingestor.ingestAndReplace(bundle(document(id = "doc-001", text = longText)), corpusVersion = 1)
        val before = documentsOf(corpus, "doc-001")
        val chunksBefore = before.chunks.map { it.text }
        assertTrue(chunksBefore.size > 1, "fixture must produce more than one chunk")

        ingestor.ingestAndAppend(bundle(document(id = "doc-002", text = "Different content")), corpusVersion = 2)

        val after = documentsOf(corpus, "doc-001")
        assertEquals(before.documentId, after.documentId)
        assertEquals(chunksBefore, after.chunks.map { it.text })
        assertEquals(2, corpus.currentDocuments.size)
    }

    /** Same rule for append: a refused append changes no content AND no version. */
    @Test
    fun `a refused append changes nothing, including the corpus version`() {
        val corpus = KnowledgeCorpus.empty()
        val ingestor = ingestor(corpus)
        ingestor.ingestAndReplace(bundle(document(id = "doc-001")), corpusVersion = 1)
        val before = snapshot(corpus)

        val report = ingestor.ingestAndAppend(bundle(document(id = "doc-002"), document(id = "doc-003", title = null)))

        assertEquals(IngestionOutcome.REFUSED_FORMAT_INVALID, report.outcome)
        assertEquals(before, snapshot(corpus))
        assertEquals(1, corpus.currentVersion, "a refused append must not read as a version bump")
    }

    // ------------------------------------------------- report self-consistency

    /**
     * The two halves of the report must be JOINABLE. The format stage reports the corpus identity
     * it resolved, so a caller reconciles "what I sent" against "what landed" without re-deriving
     * identities itself — which, for an anonymous document, would mint a different one.
     */
    @Test
    fun `the format report's identities join against the corpus report's accepted ids`() {
        val corpus = KnowledgeCorpus.empty()
        val report = ingestor(corpus).ingestAndReplace(
            bundle(
                document(id = "doc-001", text = "First content"),
                document(id = "not-a-uuid", text = "Second content"),
                document(id = null, text = "Third content"),
            ),
            corpusVersion = 1,
        )

        val resolved = report.formatReport.documentValidations.filter { it.isValid }.map { it.documentId }

        assertEquals(3, resolved.size)
        assertEquals(resolved.toSet(), ingested(report).acceptedDocumentIds.toSet())
        assertEquals(resolved.toSet(), corpus.currentDocuments.map { it.documentId }.toSet())
    }

    /**
     * Two documents in ONE bundle resolving to the same identity is a bundle defect: the corpus
     * would hold two documents that retrieval cannot tell apart, so a citation would point at a
     * coin flip. It is caught at the format stage, which keeps the reports in agreement.
     */
    @Test
    fun `a bundle naming the same identity twice is refused`() {
        val corpus = KnowledgeCorpus.empty()

        val report = ingestor(corpus).ingestAndReplace(
            bundle(document(id = "doc-001", title = "First"), document(id = "doc-001", title = "Second")),
            corpusVersion = 1,
        )

        assertEquals(IngestionOutcome.REFUSED_FORMAT_INVALID, report.outcome)
        val rejected = report.formatReport.documentValidations.single { !it.isValid }
        assertTrue(rejected.invalidFields.contains(OpenKnowledgeDocument.DUPLICATE_IDENTITY_FIELD))
        assertTrue(report.problem!!.contains(OpenKnowledgeDocument.DUPLICATE_IDENTITY_FIELD))
        assertEquals(0, corpus.currentDocuments.size)
    }

    /**
     * The single-writer limit as an executable statement rather than prose. A second ingestor over
     * the same corpus cannot see the first one's source documents, so its append rebuilds from ITS
     * history alone and the first ingestor's documents are gone. Nothing in the corpus can observe
     * this, which is exactly why it is written down and pinned here.
     */
    @Test
    fun `a second ingestor over the same corpus appends from its own history`() {
        val corpus = KnowledgeCorpus.empty()
        ingestor(corpus).ingestAndReplace(bundle(document(id = "doc-001", text = "First content")), corpusVersion = 1)
        assertEquals(1, corpus.currentDocuments.size)

        ingestor(corpus).ingestAndAppend(bundle(document(id = "doc-002", text = "Second content")), corpusVersion = 2)

        assertEquals(
            listOf(document(id = "doc-002").resolveDocumentId()),
            corpus.currentDocuments.map { it.documentId },
            "the second ingestor rebuilds from its own history — doc-001 is dropped, and no guard can see it",
        )
    }

    // ------------------------------------------------------------- indexing

    @Test
    fun `ingest with an embedding provider builds the vector index`() {
        val corpus = KnowledgeCorpus.empty()
        val report = ingestor(corpus, HashingEmbeddingProvider())
            .ingestAndReplace(bundle(document(id = "doc-001")), corpusVersion = 1)

        assertTrue(report.isFullySuccessful)
        assertNotNull(corpus.currentVectorIndex)
    }

    // ------------------------------------------------------------- versioning

    @Test
    fun `ingest rejects an unsupported format version`() {
        val corpus = KnowledgeCorpus.empty()
        val okf = bundle(document(id = "doc-001"), formatVersion = 99)

        assertFailsWith<IllegalArgumentException> { ingestor(corpus).ingestAndReplace(okf) }
        assertFailsWith<IllegalArgumentException> { ingestor(corpus).ingestAndAppend(okf) }
    }
}
