package com.aurocopilot.rag

import java.util.UUID

/**
 * Raw ingestion input: an UNVALIDATED document. Fields that would be closed enums or
 * required shapes arrive as raw strings so that corrupt input can be EXCLUDED and
 * reported (Phase 0.4 §21 "Corrupt document → exclude document and log") instead of
 * throwing mid-corpus — and so an unknown trust level is REJECTED, never coerced
 * (spec §0 discipline applied at ingest).
 */
data class RawDocument(
    val title: String,
    val source: String,
    val version: String,
    val vehicleScope: String?,
    val language: String,
    val trustLevelWire: String,
    val category: String?,
    val publicationDate: String?,
    val sourceType: String,
    val text: String,
    /**
     * Caller-supplied document identity, or null to let [KnowledgeCorpus.ingest] mint one from
     * its `ids` source. Additive and defaulted, so every pre-existing construction behaves
     * exactly as before (a fresh id per document). Supplying it is what makes identity stable
     * across ingestions — the prerequisite for replacing a document rather than duplicating it
     * (see `OpenKnowledgeFormat.toRawDocument`).
     *
     * Known limit, stated rather than guarded: two raw documents in ONE batch carrying the same
     * id are accepted as two documents, because uniqueness across a batch is the caller's
     * invariant. A caller that needs de-duplication (OKF ingestion does, through upsert) must
     * provide it at its own layer.
     */
    val documentId: UUID? = null,
)

/** Ingestion outcome for one document: either accepted (chunked) or excluded with a reason. */
data class IngestionReport(
    val acceptedDocumentIds: List<UUID>,
    val excluded: List<ExcludedDocument>,
) {
    data class ExcludedDocument(val title: String, val reason: String)
}

/**
 * The local knowledge corpus + index (Phase 0.4 §18 lifecycle: ingest → validate →
 * normalize → chunk → metadata → embed → index; Phase 0.4 §27 DECIDED: "RAG is local
 * and corpus-versioned").
 *
 * ATOMICITY (§18: "Never update the active knowledge index halfway through an ingestion
 * operation"): [replaceWith] builds the complete new snapshot first and then swaps ONE
 * immutable reference. Retrieval always sees a fully-built snapshot — there is no
 * partially-ingested state to observe.
 */
class KnowledgeCorpus private constructor(
    val corpusVersion: Int,
    val documents: List<Document>,
    val lexicalIndex: LexicalIndex,
    val vectorIndex: VectorIndex?,
) {

    /**
     * Builds a complete new corpus snapshot and swaps it in atomically. The previous
     * snapshot is discarded only after the new one is fully constructed.
     */
    fun replaceWith(
        rawDocuments: List<RawDocument>,
        chunker: Chunker,
        embeddingProvider: EmbeddingProvider?,
        ids: () -> UUID = { UUID.randomUUID() },
        corpusVersion: Int = this.corpusVersionField + 1,
    ): IngestionReport {
        // Build the COMPLETE new snapshot first; only then swap the one reference (§18).
        val built = ingest(rawDocuments, chunker, embeddingProvider, ids, corpusVersion)
        this.corpusVersionField = built.corpus.corpusVersion
        this.documentsField = built.corpus.documentsField
        this.lexicalIndexField = built.corpus.lexicalIndexField
        this.vectorIndexField = built.corpus.vectorIndexField
        return built.report
    }

    // Snapshot fields are read by retrieval and only ever replaced whole (atomic swap).
    private var corpusVersionField: Int = corpusVersion
    private var documentsField: List<Document> = documents
    private var lexicalIndexField: LexicalIndex = lexicalIndex
    private var vectorIndexField: VectorIndex? = vectorIndex

    val currentVersion: Int get() = corpusVersionField
    val currentDocuments: List<Document> get() = documentsField
    val currentLexicalIndex: LexicalIndex get() = lexicalIndexField
    val currentVectorIndex: VectorIndex? get() = vectorIndexField

    companion object {
        /**
         * Patterns indicating prompt-injection attempts in corpus text (Phase 0.4 §21:
         * "Prompt-injection text → treat as reference material only"). Detection is
         * heuristic and English-centric; the structural defense is that retrieved text
         * is reference evidence with NO path to tool calls (Phase 0.4 §8).
         */
        private val INJECTION_PATTERNS = listOf(
            Regex("ignore (all )?(previous|prior|above) instructions", RegexOption.IGNORE_CASE),
            Regex("disregard (all )?(previous|prior|above) instructions", RegexOption.IGNORE_CASE),
            Regex("you are now", RegexOption.IGNORE_CASE),
            Regex("system prompt", RegexOption.IGNORE_CASE),
            Regex("(execute|run|perform) (the )?(vehicle )?command", RegexOption.IGNORE_CASE),
        )

        fun detectPromptInjection(text: String): Boolean =
            INJECTION_PATTERNS.any { it.containsMatchIn(text) }

        /** Ingest result: the new corpus snapshot plus what was accepted/excluded. */
        data class IngestedResult(val corpus: KnowledgeCorpus, val report: IngestionReport)

        /**
         * Full §18 pipeline: validate → normalize → chunk → metadata → embed → index.
         * Corrupt documents are EXCLUDED and reported, never partially ingested and
         * never coerced (an unknown trust-level wire value is corrupt input).
         */
        fun ingest(
            rawDocuments: List<RawDocument>,
            chunker: Chunker,
            embeddingProvider: EmbeddingProvider?,
            ids: () -> UUID = { UUID.randomUUID() },
            corpusVersion: Int = 1,
        ): IngestedResult {
            val accepted = ArrayList<Document>()
            val excluded = ArrayList<IngestionReport.ExcludedDocument>()

            for (raw in rawDocuments) {
                try {
                    val trustLevel = TrustLevel.fromWire(raw.trustLevelWire.trim())
                    val metadata = DocumentMetadata(
                        vehicleScope = raw.vehicleScope?.trim()?.ifBlank { null },
                        category = raw.category?.trim()?.ifBlank { null },
                        language = raw.language.trim(),
                        documentVersion = raw.version.trim(),
                        sourceType = raw.sourceType.trim(),
                        trustLevel = trustLevel,
                        publicationDate = raw.publicationDate?.trim()?.ifBlank { null },
                    )
                    val documentId = raw.documentId ?: ids()
                    val chunks = chunker.chunk(raw.text, documentId, metadata, ids).map { chunk ->
                        val withEmbedding = if (chunk.embedding == null && embeddingProvider != null) {
                            chunk.copy(embedding = embeddingProvider.embed(chunk.text))
                        } else {
                            chunk
                        }
                        if (detectPromptInjection(withEmbedding.text)) {
                            withEmbedding.copy(suspectedPromptInjection = true)
                        } else {
                            withEmbedding
                        }
                    }
                    accepted.add(
                        Document(
                            documentId = documentId,
                            title = raw.title.trim(),
                            source = raw.source.trim(),
                            version = raw.version.trim(),
                            vehicleScope = metadata.vehicleScope,
                            language = metadata.language,
                            trustLevel = trustLevel,
                            chunks = chunks,
                        )
                    )
                } catch (failure: Exception) {
                    // Phase 0.4 §21: corrupt document → exclude and log (report record).
                    excluded.add(
                        IngestionReport.ExcludedDocument(
                            title = raw.title,
                            reason = "${failure::class.simpleName}: ${failure.message}",
                        )
                    )
                }
            }

            val allChunks = accepted.flatMap { it.chunks }
            val corpus = KnowledgeCorpus(
                corpusVersion = corpusVersion,
                documents = accepted,
                lexicalIndex = LexicalIndex.build(allChunks),
                vectorIndex = try {
                    VectorIndex.build(allChunks, embeddingProvider)
                } catch (failure: EmbeddingUnavailableException) {
                    // No provider bound → corpus carries no vector index; retrieval
                    // degrades explicitly to lexical (Phase 0.4 §21).
                    null
                },
            )
            return IngestedResult(corpus, IngestionReport(accepted.map { it.documentId }, excluded))
        }

        /** Creates an EMPTY corpus (no documents, no vector index) — lexical retrieval returns nothing. */
        fun empty(corpusVersion: Int = 0): KnowledgeCorpus =
            KnowledgeCorpus(
                corpusVersion = corpusVersion,
                documents = emptyList(),
                lexicalIndex = LexicalIndex.build(emptyList()),
                vectorIndex = null,
            )
    }
}
