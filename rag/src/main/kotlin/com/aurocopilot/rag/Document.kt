package com.aurocopilot.rag

import java.util.UUID

/**
 * Document model, Phase 0.4 §6 — transcribed field-for-field:
 *
 * ```
 * Document  { documentId, title, source, version, vehicleScope?, language, trustLevel, chunks[] }
 * Chunk     { chunkId, documentId, text, metadata, embedding? }
 * ```
 *
 * Metadata supports §6's list: vehicle scope, feature/category, language, document
 * version, source type, trust level, publication date.
 *
 * These are local knowledge-model entities, not spec §0 wire-boundary objects (they do
 * not cross L3→L5/L5→L6/L6→L7/L7→L8), so they carry no schemaVersion — the wire form of
 * a retrieved chunk is spec §9's `RetrievedChunk`, pinned inside the ContextPack.
 */
enum class TrustLevel(val rank: Int, val wire: String) {
    /** §7 source hierarchy, 1 = highest trust. */
    OEM_DOCS(1, "oem_docs"),
    AOSP_DOCS(2, "aosp_docs"),
    CURATED_TECHNICAL(3, "curated_technical"),
    PROJECT_AUTHORED(4, "project_authored"),
    USER_PROVIDED(5, "user_provided");

    companion object {
        /** Closed-enum parse: unknown values REJECTED, never coerced (spec §0). */
        fun fromWire(raw: String): TrustLevel =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown TrustLevel '$raw' — closed set per Phase 0.4 §7, refusing to coerce"
                )
    }
}

/** §6 chunk/document metadata — every field §6 says metadata "should support". */
data class DocumentMetadata(
    val vehicleScope: String?,
    val category: String?,
    val language: String,
    val documentVersion: String,
    val sourceType: String,
    val trustLevel: TrustLevel,
    val publicationDate: String?,
) {
    init {
        require(language.isNotBlank()) { "DocumentMetadata.language must not be blank" }
        require(documentVersion.isNotBlank()) { "DocumentMetadata.documentVersion must not be blank" }
        require(sourceType.isNotBlank()) { "DocumentMetadata.sourceType must not be blank" }
    }
}

/** §6 Chunk. [embedding] is set by the ingestion pipeline when the embedding provider is bound. */
data class Chunk(
    val chunkId: UUID,
    val documentId: UUID,
    val text: String,
    val metadata: DocumentMetadata,
    val embedding: FloatArray? = null,
    /** Phase 0.4 §21 "prompt-injection text": detected at ingest, treated as reference material only. */
    val suspectedPromptInjection: Boolean = false,
) {
    init {
        require(text.isNotBlank()) { "Chunk.text must not be blank" }
    }

    override fun equals(other: Any?): Boolean = other is Chunk && other.chunkId == chunkId
    override fun hashCode(): Int = chunkId.hashCode()
}

/** §6 Document — the authoritative unit of the local corpus. */
data class Document(
    val documentId: UUID,
    val title: String,
    val source: String,
    val version: String,
    val vehicleScope: String?,
    val language: String,
    val trustLevel: TrustLevel,
    val chunks: List<Chunk>,
) {
    init {
        require(title.isNotBlank()) { "Document.title must not be blank" }
        require(source.isNotBlank()) { "Document.source must not be blank" }
        require(version.isNotBlank()) { "Document.version must not be blank" }
        require(language.isNotBlank()) { "Document.language must not be blank" }
        require(chunks.isNotEmpty()) { "Document.chunks must not be empty — a document with no chunks is corrupt input" }
        require(chunks.all { it.documentId == documentId }) {
            "Document.chunks contains a chunk referencing a different documentId"
        }
    }
}

/**
 * ADR-104: the OKF bundle's `vehicle_scope: generic` — a concept that applies to ANY vehicle. It is
 * "unscoped" exactly as a null scope is: it can explain a concept, never make a claim about one car.
 * Found by the grounded chat leg: the scope filter treated the literal "generic" as a different car
 * and rejected every bundle section from any scoped query (the context graph's).
 */
const val GENERIC_VEHICLE_SCOPE: String = "generic"

/** True when [scope] names one specific vehicle (neither null nor [GENERIC_VEHICLE_SCOPE]). */
fun isVehicleSpecificScope(scope: String?): Boolean = scope != null && scope != GENERIC_VEHICLE_SCOPE
