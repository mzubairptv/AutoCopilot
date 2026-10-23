package com.aurocopilot.rag

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.io.path.writeText

/**
 * Open Knowledge Format (OKF) — a portable, JSON-serializable schema for automotive
 * knowledge documents that can be exchanged with other systems and ingested into the
 * local RAG corpus.
 *
 * The format is designed to be human-readable, language-agnostic (JSON) and extensible
 * through [formatVersion], and it maps field-for-field onto the internal [RawDocument]
 * ingestion shape.
 *
 * ## Example
 *
 * ```json
 * {
 *   "formatVersion": 1,
 *   "documents": [
 *     {
 *       "id": "doc-hvac-guide-001",
 *       "title": "Cabin Climate Quick Guide",
 *       "source": "oem-docs",
 *       "version": "2.1",
 *       "vehicleScope": "default_vehicle",
 *       "language": "EN",
 *       "trustLevel": "oem_docs",
 *       "category": "HVAC",
 *       "publicationDate": "2026-01-15",
 *       "sourceType": "guide",
 *       "text": "The recommended cabin temperature for balanced comfort and economy is 22°C..."
 *     }
 *   ]
 * }
 * ```
 *
 * ## Field conventions
 *
 * - `trustLevel` carries the **closed-enum wire value** (`oem_docs`, `aosp_docs`,
 *   `curated_technical`, `project_authored`, `user_provided`) — NOT the enum constant's
 *   name (`OEM_DOCS`). The pipeline parses it with [TrustLevel.fromWire], which REJECTS an
 *   unknown value rather than coercing it (spec §0), and [OpenKnowledgeDocument.validate]
 *   reports it *before* the corpus is touched.
 * - `language` is an **opaque, non-blank tag** — there is deliberately no closed set here and no
 *   case normalisation, because nothing in the pipeline compares a document's language yet.
 *   Known trap, declared rather than left to be discovered: the corpus fixtures spell it `"en"`
 *   (`RagFixtures`) while this format's example and the composition root's fixtures spell it
 *   `"EN"`. The first consumer that needs language matching must declare the convention FIRST;
 *   until then the two spellings are inert, and after it one of them silently matches nothing.
 *
 * ## Unknown keys are ignored, on purpose
 *
 * Parsing is lenient about *keys* (`Json { ignoreUnknownKeys = true }`): a producer may add
 * fields this version does not know, and they are dropped. That is the forward-compatibility
 * mechanism, and it is deliberately the ONLY one: the §6 corpus model has no free-form
 * metadata field, so a declared-but-unconsumed `extraMetadata` map would be a data-loss
 * surface with a test asserting the data survived. A genuinely new metadata field is a
 * [formatVersion] bump plus a corpus-model change, never a silently-ignored key.
 *
 * ## Why `formatVersion`, not `schemaVersion`
 *
 * This is a LOCAL interchange format, not a spec §0 wire-boundary object: it never crosses
 * L3→L5 / L5→L6 / L6→L7 / L7→L8. `Document.kt` records the same reasoning for the corpus
 * model entities. `formatVersion` versions the *file*, the way `MODEL_ID` and
 * `PREAMBLE_ITERATION` version the evaluation artifacts; it does not replace a wire
 * `schemaVersion`, and no wire shape is affected by a change here.
 */
@Serializable
data class OpenKnowledgeFormat(
    /** Version of the FILE format. Only version 1 is accepted ([validateFormatVersion]). */
    val formatVersion: Int = 1,

    /** The knowledge documents in this bundle. */
    val documents: List<OpenKnowledgeDocument>,
) {
    companion object {
        /** Lenient about unknown KEYS (forward compatibility); strict about field values. */
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Parses an Open Knowledge Format bundle from a JSON string.
         *
         * Structural failures are surfaced as [IllegalArgumentException] so a caller has one
         * failure type to handle; the underlying `SerializationException` is preserved as the
         * cause. Note that this parses only — [validateFormatVersion] and
         * [OpenKnowledgeDocument.validate] are what decide whether the bundle may be ingested.
         */
        @Throws(IllegalArgumentException::class)
        fun parse(jsonString: String): OpenKnowledgeFormat =
            try {
                json.decodeFromString<OpenKnowledgeFormat>(jsonString)
            } catch (e: Exception) {
                throw IllegalArgumentException("Failed to parse Open Knowledge Format: ${e.message}", e)
            }

        /**
         * Parses an OKF bundle from a file. An unreadable file is an
         * [IllegalArgumentException] like any other parse failure — never a raw `IOException`
         * escaping a method documented to throw one type.
         *
         * BOTH failure modes name the file. A caller may hold several bundles, and a parse error
         * that says only "failed to parse" leaves it guessing which one to fix.
         */
        @Throws(IllegalArgumentException::class)
        fun parseFromFile(filePath: String): OpenKnowledgeFormat {
            val content = try {
                // Strict UTF-8 (malformed bytes throw, as Files.readString did; that API is Android 36.1+, ADR-101).
                java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(filePath))))
                    .toString()
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException(
                    "Failed to read Open Knowledge Format file '$filePath': ${e.message}", e
                )
            }
            return try {
                parse(content)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException(
                    "Failed to parse Open Knowledge Format file '$filePath': ${e.message}", e
                )
            }
        }

        /**
         * Rejects a bundle whose [formatVersion] this build cannot honour (fail-closed: an
         * unknown version is refused, never best-effort parsed).
         */
        @Throws(IllegalArgumentException::class)
        fun validateFormatVersion(format: OpenKnowledgeFormat) {
            if (format.formatVersion != SUPPORTED_FORMAT_VERSION) {
                throw IllegalArgumentException(
                    "Unsupported Open Knowledge Format version: ${format.formatVersion}. " +
                        "Only version $SUPPORTED_FORMAT_VERSION is supported."
                )
            }
        }

        /** The one file-format version this build understands. */
        const val SUPPORTED_FORMAT_VERSION: Int = 1

        /** Serializes a bundle to JSON — the inverse of [parse]. */
        fun encode(format: OpenKnowledgeFormat): String =
            json.encodeToString(serializer(), format)
    }
}

/**
 * A single document in the Open Knowledge Format.
 *
 * Every field is optional in JSON so a partially-authored bundle parses instead of throwing;
 * [validate] is what decides whether the document may be ingested, and its result is reported
 * per document in [OpenKnowledgeIngestionReport.FormatValidationReport].
 *
 * Field mapping onto [RawDocument] is 1:1 for every value, plus document identity (see
 * [toRawDocument]).
 */
@Serializable
data class OpenKnowledgeDocument(
    /** Document identity. Required for stable identity; absent ⇒ the caller's id source. */
    val id: String? = null,

    /** Human-readable title. Required. */
    val title: String? = null,

    /** Source identifier (e.g. "oem-docs", "aosp-docs", "project-authored"). Required. */
    val source: String? = null,

    /** Document version string. Required. */
    val version: String? = null,

    /** Vehicle scope this document applies to (e.g. "default_vehicle"). Optional. */
    val vehicleScope: String? = null,

    /** Document language, e.g. "EN" or "UR". Required. */
    val language: String? = null,

    /** Trust level **wire** value — one of [TrustLevel.wire]. Required, and closed. */
    val trustLevel: String? = null,

    /** Category/feature this document covers (e.g. "HVAC"). Optional. */
    val category: String? = null,

    /** Publication date, ISO 8601 (YYYY-MM-DD). Optional. */
    val publicationDate: String? = null,

    /** Source type classifier (e.g. "guide", "manual", "spec", "faq"). Required. */
    val sourceType: String? = null,

    /** Full document text. Required — this is what gets chunked and embedded. */
    val text: String? = null,
) {
    /**
     * Converts this document to the corpus ingestion shape.
     *
     * **Identity.** [id] becomes the corpus `documentId`: a UUID-shaped id is used as-is, and
     * any other id is mapped through [UUID.nameUUIDFromBytes] (RFC 4122 v3) so an opaque id such
     * as `doc-hvac-guide-001` resolves to the SAME `documentId` on every ingest. That stability
     * is what lets [OpenKnowledgeIngestor.ingestAndAppend] replace a document it already holds
     * instead of duplicating it. A document with no [id] falls back to [ids] — the corpus cannot
     * know that two anonymous documents are the same one.
     *
     * Missing required fields become empty strings, which the corpus REJECTS and reports; this
     * function never repairs or invents a value. Callers that must distinguish "invalid" from
     * "valid" should consult [validate] first, as [OpenKnowledgeIngestor] does.
     */
    fun toRawDocument(ids: () -> UUID = { UUID.randomUUID() }): RawDocument =
        toRawDocument(resolveDocumentId(ids))

    /**
     * The same mapping with the corpus identity ALREADY RESOLVED.
     *
     * [OpenKnowledgeIngestor] resolves identity exactly once, in its format stage, and passes the
     * result here so that the identity it reports is the identity it ingests — resolving twice
     * would mint a different id for an anonymous document the second time and break that join.
     */
    fun toRawDocument(documentId: UUID): RawDocument = RawDocument(
        title = title.orEmptyTrimmed(),
        source = source.orEmptyTrimmed(),
        version = version.orEmptyTrimmed(),
        vehicleScope = vehicleScope.orNullIfBlank(),
        language = language.orEmptyTrimmed(),
        trustLevelWire = trustLevel.orEmptyTrimmed(),
        category = category.orNullIfBlank(),
        publicationDate = publicationDate.orNullIfBlank(),
        sourceType = sourceType.orEmptyTrimmed(),
        text = text.orEmptyTrimmed(),
        documentId = documentId,
    )

    /**
     * Resolves this document's corpus identity: the parsed [id] when it is already a UUID, a
     * deterministic RFC 4122 v3 UUID derived from [id] otherwise, or a fresh id from [ids] when
     * the bundle names no id at all.
     *
     * The production consumer is [OpenKnowledgeIngestor]'s format stage — not only the tests — and
     * it is called ONCE per document per ingestion so the reported identity and the ingested one
     * are the same value.
     */
    fun resolveDocumentId(ids: () -> UUID = { UUID.randomUUID() }): UUID {
        val raw = id?.trim().orEmpty()
        if (raw.isEmpty()) return ids()
        runCatching { UUID.fromString(raw) }.getOrNull()?.let { return it }
        return UUID.nameUUIDFromBytes(raw.toByteArray(Charsets.UTF_8))
    }

    /**
     * Reports the fields that make this document un-ingestible, as field names (empty ⇒ valid).
     *
     * Two DISTINCT failure kinds share this list: a required field that is absent/blank, and a
     * `trustLevel` that is present but is not a member of the closed wire set. The second is
     * checked here — not left to the corpus — so the format report and the corpus report cannot
     * disagree about the same document.
     */
    fun validate(): List<String> {
        val invalid = mutableListOf<String>()
        if (title.isNullOrBlank()) invalid += "title"
        if (source.isNullOrBlank()) invalid += "source"
        if (version.isNullOrBlank()) invalid += "version"
        if (language.isNullOrBlank()) invalid += "language"
        if (sourceType.isNullOrBlank()) invalid += "sourceType"
        if (text.isNullOrBlank()) invalid += "text"
        // Local copy: a smart cast does not carry into the `runCatching` closure below.
        val trust = trustLevel
        when {
            trust.isNullOrBlank() -> invalid += "trustLevel"
            runCatching { TrustLevel.fromWire(trust.trim()) }.isFailure ->
                invalid += TRUST_LEVEL_UNKNOWN_FIELD
        }
        return invalid
    }

    companion object {
        /**
         * Marker reported by [validate] for a `trustLevel` that is present but not a member of
         * the closed wire set — distinct from a missing one, so a bundle author can tell
         * "I forgot it" from "I spelled it `OEM_DOCS`".
         */
        const val TRUST_LEVEL_UNKNOWN_FIELD: String = "trustLevel(unknown-wire-value)"

        /**
         * Reported by the ingestor's format stage when two documents in ONE bundle resolve to the
         * same corpus identity — the bundle cannot say which of them a citation refers to.
         */
        const val DUPLICATE_IDENTITY_FIELD: String = "id(duplicate-identity-in-bundle)"
    }
}

/** Trailing-whitespace-trimmed value, or "" when absent. */
private fun String?.orEmptyTrimmed(): String = this?.trim().orEmpty()

/** Trimmed value when it has content, else null — for the corpus's optional fields. */
private fun String?.orNullIfBlank(): String? = this?.trim()?.takeUnless { it.isEmpty() }

/**
 * The combined outcome of an OKF ingestion: what the FORMAT stage rejected
 * ([formatReport]) and what the CORPUS stage rejected ([corpusReport]).
 *
 * Both stages are reported rather than collapsed because they answer different questions —
 * "is this a well-formed OKF bundle?" and "did the index accept it?" — and a caller that only
 * saw one of them could not tell a malformed bundle from a rejected document.
 */
data class OpenKnowledgeIngestionReport(
    val outcome: IngestionOutcome,
    val formatReport: FormatValidationReport,
    /**
     * The corpus-stage report, or `null` when NOTHING was ingested — a null here cannot be
     * mistaken for "ran and accepted nothing", which is what made a refused ingestion
     * indistinguishable from a successful one over an empty bundle.
     */
    val corpusReport: IngestionReport?,
) {
    data class FormatValidationReport(
        val formatVersion: Int,
        val totalDocuments: Int,
        val validDocuments: Int,
        val invalidDocuments: Int,
        val documentValidations: List<DocumentValidation>,
    ) {
        data class DocumentValidation(
            /** The bundle's own `id` string as authored — for a human reading the report. */
            val bundleId: String?,
            /**
             * The corpus identity this document resolved to ([OpenKnowledgeDocument.resolveDocumentId]).
             * Present even for a rejected document, and non-null, so the two halves of this report
             * can be JOINED: `documentValidations.map { it.documentId }` reconciles against
             * [IngestionReport.acceptedDocumentIds]. Without it the report's own halves spoke
             * different types — a bundle string here, [UUID]s there — and a caller could not tell
             * which of its documents landed.
             */
            val documentId: UUID,
            val isValid: Boolean,
            val invalidFields: List<String>,
        )
    }

    /**
     * A one-line, caller-facing description of anything that prevented a CLEAN ingestion, or
     * `null` when every document cleared both stages.
     *
     * This is the single definition of "went wrong": [isFullySuccessful] is `problem == null`, so
     * the flag and its explanation cannot disagree, and a caller that reports an outcome has
     * something specific to say instead of a boolean.
     */
    val problem: String?
        get() = when {
            outcome == IngestionOutcome.REFUSED_EMPTY_BUNDLE ->
                "the bundle contains no documents — refusing to rebuild the corpus from nothing"

            outcome == IngestionOutcome.REFUSED_FORMAT_INVALID -> {
                val rejected = formatReport.documentValidations.filter { !it.isValid }
                "${rejected.size} of ${formatReport.totalDocuments} document(s) failed the format " +
                    "stage and NOTHING was ingested: " + rejected.joinToString("; ") {
                        "${it.bundleId ?: "<no bundle id>"} [${it.invalidFields.joinToString(", ")}]"
                    }
            }

            corpusReport?.excluded?.isNotEmpty() == true -> {
                val excluded = corpusReport.excluded
                "the corpus stage excluded ${excluded.size} document(s): " +
                    excluded.joinToString("; ") { "${it.title} (${it.reason})" }
            }

            else -> null
        }

    /**
     * Whether an ingestion actually happened AND dropped nothing. `true` is the only outcome that
     * may be worded as a clean ingestion; anything else names the reason in [problem].
     */
    val isFullySuccessful: Boolean
        get() = problem == null
}

/**
 * What an ingestion actually did. Refusals are DATA — never an exception thrown at the caller and
 * never a silent no-op — because a façade whose whole purpose is bulk ingestion must be able to
 * say "I changed nothing, and here is why" (ADR-037 D2's rule that a refusal is counted rather
 * than silent; Phase 0.5 §20).
 */
enum class IngestionOutcome {
    /** Every document cleared the format stage, and the corpus was rebuilt from the bundle. */
    INGESTED,

    /**
     * At least one document failed the format stage, so **nothing** was ingested and the corpus
     * was left exactly as it was.
     *
     * This is the fail-closed reading of a `replace`: a bundle either replaces the corpus or does
     * not. Publishing the survivors instead would silently drop documents the caller believed it
     * had ingested, reported only by a boolean. A caller that genuinely wants partial ingestion
     * says so in its own code, by filtering the bundle first:
     *
     * ```
     * val usable = bundle.copy(documents = bundle.documents.filter { it.validate().isEmpty() })
     * ```
     *
     * An explicit filter the caller writes is auditable; a switch that silently halves a corpus
     * is the failure mode this refuses (the same reasoning ADR-040 D4 gives for shipping no
     * "disable encryption" flag).
     */
    REFUSED_FORMAT_INVALID,

    /**
     * The bundle carried no documents to ingest, so the corpus was left exactly as it was —
     * including a POPULATED one, because the dangerous case here is an empty or wholly-filtered
     * bundle REPLACING a corpus and destroying a knowledge base.
     */
    REFUSED_EMPTY_BUNDLE,
}

/**
 * Ingests Open Knowledge Format bundles into a [KnowledgeCorpus].
 *
 * The flow is: validate the format version → validate every document (format stage) → convert
 * the valid ones to [RawDocument] → rebuild the corpus atomically via
 * [KnowledgeCorpus.replaceWith] (corpus stage) → report both stages.
 *
 * **Refusals are reported, never partial.** An ingestion that cannot be done cleanly changes
 * nothing and returns an [IngestionOutcome] explaining why (see [IngestionOutcome.REFUSED_FORMAT_INVALID]
 * and [IngestionOutcome.REFUSED_EMPTY_BUNDLE]); the corpus report is `null` so a refused ingestion
 * cannot be read as a successful one over an empty bundle.
 *
 * **This object owns the corpus's source-document history.** [ingestAndAppend] rebuilds from the
 * ORIGINAL text of everything ingested so far, because a [Document] cannot be read back into its
 * pre-chunked form: joining chunks re-introduces the chunker's overlap as duplicated text and
 * loses the identity the append is supposed to preserve. The consequence is stated rather than
 * implied: **one ingestor per corpus**, and a second ingestor over the same corpus cannot be
 * detected — it would silently rebuild from its own (empty or stale) history, dropping what the
 * other one ingested. That limit is pinned by an executable test rather than a guard, because
 * nothing in the corpus can observe it (see `OpenKnowledgeIngestorTest`).
 */
class OpenKnowledgeIngestor(
    private val corpus: KnowledgeCorpus,
    private val chunker: Chunker,
    private val embeddingProvider: EmbeddingProvider?,
    private val ids: () -> UUID = { UUID.randomUUID() },
) {

    /** Source documents ingested so far, in order — the only lossless append source. */
    private val ingested = mutableListOf<RawDocument>()

    /**
     * Replaces the corpus with the bundle — but only when the WHOLE bundle is usable.
     *
     * The corpus's source history becomes exactly this bundle, so a later [ingestAndAppend]
     * appends to *this* state rather than to whatever the corpus held before.
     *
     * @return an [IngestionOutcome.INGESTED] report, or a refusal report that changed nothing.
     * @throws IllegalArgumentException if [okf]'s format version is unsupported.
     */
    fun ingestAndReplace(
        okf: OpenKnowledgeFormat,
        corpusVersion: Int = corpus.currentVersion + 1,
    ): OpenKnowledgeIngestionReport {
        OpenKnowledgeFormat.validateFormatVersion(okf)

        val stage = validateFormat(okf)
        refusal(stage.report)?.let { return it }

        ingested.clear()
        ingested += stage.toRawDocuments()

        return OpenKnowledgeIngestionReport(IngestionOutcome.INGESTED, stage.report, rebuild(corpusVersion))
    }

    /**
     * Adds the bundle's documents to the corpus, **upserting by document identity**: a document
     * whose resolved identity ([OpenKnowledgeDocument.toRawDocument]) is already held replaces
     * that entry instead of producing a second copy, so re-ingesting a bundle is idempotent
     * rather than duplicating. Documents that carry no id at all are always added.
     *
     * Refusal is the same as [ingestAndReplace]'s: a bundle with any invalid document, or with no
     * documents at all, changes nothing — including the corpus version, so a refused append is
     * never observable as a version bump with no content behind it.
     *
     * @return an [IngestionOutcome.INGESTED] report, or a refusal report that changed nothing.
     * @throws IllegalArgumentException if [okf]'s format version is unsupported.
     */
    fun ingestAndAppend(
        okf: OpenKnowledgeFormat,
        corpusVersion: Int = corpus.currentVersion + 1,
    ): OpenKnowledgeIngestionReport {
        OpenKnowledgeFormat.validateFormatVersion(okf)

        val stage = validateFormat(okf)
        refusal(stage.report)?.let { return it }

        val incoming = stage.toRawDocuments()
        val incomingIds = incoming.mapNotNull { it.documentId }.toSet()
        val kept = ingested.filterNot { it.documentId != null && it.documentId in incomingIds }
        ingested.clear()
        ingested += kept
        ingested += incoming

        return OpenKnowledgeIngestionReport(IngestionOutcome.INGESTED, stage.report, rebuild(corpusVersion))
    }

    /**
     * The refusal report for a bundle that cannot be ingested cleanly, or null when it can.
     *
     * Both refusals exist for the same reason: the corpus is only ever REPLACED by a bundle that
     * is wholly usable, so a caller can never end up with a knowledge base that is silently a
     * subset of what it asked for (or, worse, empty).
     */
    private fun refusal(formatReport: OpenKnowledgeIngestionReport.FormatValidationReport): OpenKnowledgeIngestionReport? =
        when {
            formatReport.invalidDocuments > 0 -> OpenKnowledgeIngestionReport(
                outcome = IngestionOutcome.REFUSED_FORMAT_INVALID,
                formatReport = formatReport,
                corpusReport = null,
            )

            formatReport.validDocuments == 0 -> OpenKnowledgeIngestionReport(
                outcome = IngestionOutcome.REFUSED_EMPTY_BUNDLE,
                formatReport = formatReport,
                corpusReport = null,
            )

            else -> null
        }

    /** Rebuilds the corpus from the full source history and returns the corpus-stage report. */
    private fun rebuild(corpusVersion: Int): IngestionReport = corpus.replaceWith(
        rawDocuments = ingested.toList(),
        chunker = chunker,
        embeddingProvider = embeddingProvider,
        ids = ids,
        corpusVersion = corpusVersion,
    )

    /**
     * A document that cleared the format stage, with the corpus identity it resolved to.
     */
    private data class ValidDocument(val document: OpenKnowledgeDocument, val documentId: UUID)

    /**
     * The format stage's **single pass**: it validates each document once and returns both the
     * report and the documents that cleared it.
     *
     * One pass is the point. Deriving the ingest set from a second `validate()` call would make
     * the set that was REPORTED and the set that gets INGESTED two independent judgments that
     * merely happen to agree; here they are the same objects, so they cannot diverge.
     */
    private data class FormatStage(
        val report: OpenKnowledgeIngestionReport.FormatValidationReport,
        val valid: List<ValidDocument>,
    ) {
        fun toRawDocuments(): List<RawDocument> = valid.map { it.document.toRawDocument(it.documentId) }
    }

    /**
     * Validates every document once, resolves its identity once, and rejects a bundle that names
     * the same identity twice.
     *
     * The duplicate check lives here rather than in [KnowledgeCorpus] because it is a property of
     * the BUNDLE: two documents in one bundle resolving to the same identity would put two
     * documents in the corpus that retrieval cannot tell apart — and citations would point at a
     * coin flip. Rejecting at the format stage keeps the report and the corpus in agreement, and
     * leaves [KnowledgeCorpus.ingest]'s batch-uniqueness contract to its own callers.
     */
    private fun validateFormat(okf: OpenKnowledgeFormat): FormatStage {
        val valid = mutableListOf<ValidDocument>()
        val seenIdentities = HashSet<UUID>()
        val validations = okf.documents.map { doc ->
            val invalid = doc.validate().toMutableList()
            val documentId = doc.resolveDocumentId(ids)
            if (invalid.isEmpty() && !seenIdentities.add(documentId)) {
                invalid += OpenKnowledgeDocument.DUPLICATE_IDENTITY_FIELD
            }
            if (invalid.isEmpty()) valid += ValidDocument(doc, documentId)
            OpenKnowledgeIngestionReport.FormatValidationReport.DocumentValidation(
                bundleId = doc.id,
                documentId = documentId,
                isValid = invalid.isEmpty(),
                invalidFields = invalid,
            )
        }
        return FormatStage(
            report = OpenKnowledgeIngestionReport.FormatValidationReport(
                formatVersion = okf.formatVersion,
                totalDocuments = okf.documents.size,
                // Counted from `valid` so the count and the set cannot disagree (see FormatStage).
                validDocuments = valid.size,
                invalidDocuments = validations.count { !it.isValid },
                documentValidations = validations,
            ),
            valid = valid,
        )
    }

}

/** Serializes this bundle to its JSON form — the inverse of [OpenKnowledgeFormat.parse]. */
fun OpenKnowledgeFormat.toJson(): String = OpenKnowledgeFormat.encode(this)

/** Writes this bundle to [filePath] as JSON. */
fun OpenKnowledgeFormat.writeToFile(filePath: String) {
    java.nio.file.Paths.get(filePath).writeText(toJson(), Charsets.UTF_8)
}
