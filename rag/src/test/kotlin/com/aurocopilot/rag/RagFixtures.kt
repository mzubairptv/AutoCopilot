package com.aurocopilot.rag

import java.util.UUID

/** Shared deterministic fixtures for :rag tests (each subsystem independently constructible — roadmap §23). */
internal object RagFixtures {

    /** Deterministic UUID source (counter-based, unique within the process). */
    internal class SequentialIds {
        private var counter: Long = 0
        fun next(): UUID = UUID(0x5241000000000000L + counter, counter).also { counter += 1 }
    }

    val ids = SequentialIds()

    fun metadata(
        trustLevel: TrustLevel = TrustLevel.OEM_DOCS,
        category: String? = null,
        vehicleScope: String? = null,
        language: String = "en",
    ) = DocumentMetadata(
        vehicleScope = vehicleScope,
        category = category,
        language = language,
        documentVersion = "1.0",
        sourceType = "local_corpus",
        trustLevel = trustLevel,
        publicationDate = null,
    )

    fun raw(
        title: String,
        text: String,
        trustLevelWire: String = "oem_docs",
        category: String? = null,
        vehicleScope: String? = null,
    ) = RawDocument(
        title = title,
        source = "local://$title",
        version = "1.0",
        vehicleScope = vehicleScope,
        language = "en",
        trustLevelWire = trustLevelWire,
        category = category,
        publicationDate = null,
        sourceType = "local_corpus",
        text = text,
    )

    fun corpus(
        embeddingProvider: EmbeddingProvider? = HashingEmbeddingProvider(),
        documents: List<RawDocument> = defaultRawCorpus(),
        chunker: Chunker = Chunker(),
    ): KnowledgeCorpus = KnowledgeCorpus.ingest(documents, chunker, embeddingProvider, { ids.next() }).corpus

    fun defaultRawCorpus(): List<RawDocument> = listOf(
        raw(
            title = "ECO Mode",
            text = "ECO mode reduces compressor load to improve fuel efficiency. " +
                "When ECO mode is active the cabin temperature changes more slowly. " +
                "ECO mode does not affect defrost performance.",
            category = "ECO",
        ),
        raw(
            title = "Defrost and Demist",
            text = "DEFROST clears the windshield by directing warm air to the glass. " +
                "DEMIST clears the side windows and mirrors. Warning code D9 indicates a defrost sensor fault.",
            category = "DEFROST",
        ),
        raw(
            title = "Seat Ventilation Generic",
            text = "Seat ventilation pulls cabin air through perforated seats to cool the occupant.",
            category = "SEAT_VENTILATION",
            trustLevelWire = "curated_technical",
        ),
        raw(
            title = "VIN-X Seat Ventilation",
            text = "This vehicle VIN-X has factory seat ventilation with three fan levels.",
            category = "SEAT_VENTILATION",
            vehicleScope = "VIN-X",
        ),
        raw(
            title = "Recirculation",
            text = "Cabin recirculation stops outside air from entering. Recirculation improves cooling speed. " +
                "Prolonged recirculation can fog windows.",
            category = "RECIRCULATION",
        ),
    )
}
