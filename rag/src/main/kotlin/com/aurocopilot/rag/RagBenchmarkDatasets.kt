package com.aurocopilot.rag

import java.util.UUID

/**
 * One labeled benchmark query: the query text and the set of documents that are RELEVANT to
 * it. Ground truth is document-level and binary (Phase 0.6 §8); it is resolved to chunk ids by
 * [RetrievalMetrics] via the corpus's chunk map.
 *
 * An EMPTY relevance set is meaningful and is not a mistake: it is the
 * unsupported-on-this-vehicle case, where the correct retrieval result is nothing at all. A
 * retriever that surfaces a document for such a query is manufacturing a basis for action.
 */
data class LabeledQuery(val query: String, val relevantDocumentIds: Set<String>)

/** One benchmark document before chunking. [category] mirrors the corpus metadata (§6). */
data class BenchmarkDocument(val id: String, val category: String?, val text: String)

/**
 * A frozen, versioned retrieval benchmark dataset (Phase 0.6 §8; §22 dataset governance).
 *
 * ## Why this lives in `src/main` rather than a test fixture
 *
 * The metric code and the datasets have to be reachable from **two** benchmark runners, and
 * they run in different modules for a reason: the fixture-grade runner is a `:rag` JVM test,
 * while the runner that measures a real embedding model needs a network transport and
 * therefore lives in `:app` — `:rag` is pinned to pure Kotlin with no network imports
 * (Phase 0.2 Part 27, enforced by `ModuleBoundaryTest`). A dataset in `:rag`'s test source
 * set would be invisible to the only module allowed to talk to a model server.
 *
 * ## [version] is an axis, not a label
 *
 * ADR-034's lesson, paid for on the SLM eval set: *the row set moves every denominator in the
 * file without touching the prompt or the decode shape*. A report must therefore name the
 * dataset version it measured, and two datasets must never be compared as though they were
 * the same one. Every runner prints [version] and [governance] with its numbers.
 */
class RagBenchmarkDataset(
    val version: String,
    val governance: Map<String, String>,
    val documents: List<BenchmarkDocument>,
    val queries: List<LabeledQuery>,
) {
    init {
        require(version.isNotBlank()) { "RagBenchmarkDataset.version must not be blank (§22 governance)" }
        require(documents.isNotEmpty()) { "RagBenchmarkDataset needs documents" }
        require(queries.isNotEmpty()) { "RagBenchmarkDataset needs labeled queries" }
        val ids = documents.map { it.id }
        require(ids.size == ids.toSet().size) { "RagBenchmarkDataset document ids must be unique" }
        val unknown = queries.flatMap { it.relevantDocumentIds }.filterNot { it in ids.toSet() }
        require(unknown.isEmpty()) {
            "RagBenchmarkDataset labels name documents that do not exist: ${unknown.distinct()} — " +
                "a label with no document would silently depress every metric"
        }
    }

    /**
     * Deterministic chunk per document, keyed by the document's stable string id. One chunk
     * per document: the document is the retrieval unit here, which keeps ground truth
     * unambiguous (§8's binary relevance).
     *
     * The UUID scheme is `nameUUIDFromBytes` over the stable string ids, so chunk ids are
     * reproducible across runs, machines and JVMs — the property the committed metric values
     * depend on.
     */
    fun chunks(): List<Chunk> = documents.map { document ->
        Chunk(
            documentId = UUID.nameUUIDFromBytes("doc-${document.id}".toByteArray()),
            chunkId = UUID.nameUUIDFromBytes("chunk-${document.id}".toByteArray()),
            text = document.text,
            metadata = DocumentMetadata(
                vehicleScope = null,
                category = document.category,
                language = governance["language"] ?: "en",
                documentVersion = "1.0",
                sourceType = governance["source"] ?: "local_fixtures",
                trustLevel = TrustLevel.PROJECT_AUTHORED,
                publicationDate = null,
            ),
        )
    }

    /** Chunk id for each document id — the ground-truth lookup the metrics need. */
    fun chunkIdByDocumentId(): Map<String, UUID> = documents.associate { document ->
        document.id to UUID.nameUUIDFromBytes("chunk-${document.id}".toByteArray())
    }
}

/**
 * The frozen benchmark datasets. **Frozen means frozen**: a change to either one is a new
 * [RagBenchmarkDataset.version], never an in-place edit — the committed numbers in
 * `docs/evaluation/EVALUATION_INDEX.md` are only meaningful against the version that produced
 * them (ADR-034 D2).
 */
object RagBenchmarkDatasets {

    /**
     * The Sprint-9 fixture corpus, reproduced **byte-for-byte** from
     * `RagRetrievalMetricsBenchmarkTest.frozenCorpus()` so the metrics committed in
     * `EVALUATION_INDEX.md` remain reproducible. It is retained unchanged as the regression
     * baseline, not because it is a good benchmark: its queries share their vocabulary with
     * their target documents, so lexical retrieval is already at ceiling and there is no
     * headroom in which a dense half could show an advantage.
     */
    val SPRINT9_FIXTURES = RagBenchmarkDataset(
        version = "2026.09-sprint9-fixtures",
        governance = mapOf(
            "collection" to "fixture-authored",
            "register" to "english",
            "language" to "en",
            "source" to "local_fixtures",
            "split" to "train",
            "difficulty" to "fixture",
        ),
        documents = listOf(
            BenchmarkDocument("hvac-temp", "HVAC", "Set the temperature to 22 degrees inside the cabin using the climate control temperature setting."),
            BenchmarkDocument("ac-fan", "HVAC", "Turn on the recirculation and set the AC fan speed to high to cool the cabin quickly."),
            BenchmarkDocument("eco", "HVAC", "ECO mode saves fuel by reducing the compressor load of the climate system."),
            BenchmarkDocument("seat-vent", "COMFORT", "Seat ventilation cools the seat cushions with built in air channels."),
            BenchmarkDocument("audio", "AUDIO", "Increase the media volume of the infotainment audio system."),
            BenchmarkDocument("battery", "UNSUPPORTED_FEATURE", "Charge the electric battery to 80 percent at the fast charging station."),
        ),
        queries = listOf(
            LabeledQuery("set the temperature to 22", setOf("hvac-temp")),
            LabeledQuery("turn on recirculation and fan", setOf("ac-fan")),
            LabeledQuery("what is eco mode", setOf("eco")),
            LabeledQuery("cool my seat", setOf("seat-vent")),
            LabeledQuery("turn the volume up", setOf("audio")),
            // Deliberately UNSUPPORTED on this vehicle — ground truth is empty.
            LabeledQuery("charge the battery to 80 percent", emptySet()),
        ),
    )

    /**
     * Rung 23's dataset (`ADR-039`): the same corpus SIZE and shape, but the queries are
     * **paraphrases that share no content term with their target document**, with a lexical
     * decoy document alongside each target.
     *
     * ## What this is for, and what it is not
     *
     * Its purpose is to create the headroom [SPRINT9_FIXTURES] lacks. On the sprint-9 set
     * lexical retrieval scores Recall@3 = 1.000 and MRR = 0.833 — at ceiling — so a dense
     * half can only ever look equal or worse there. Here, a retriever that matches terms will
     * fail and a retriever that matches *meaning* can succeed.
     *
     * "No shared *content* term" is meant literally: function words necessarily recur, and a
     * shared `the` is not a content match. The guard in the benchmark suite excludes a
     * documented function-word set rather than pretending they are absent. That is the difference the
     * embedding cell is actually about, and without a dataset that can express it, "measuring
     * the embedding model" would be measuring nothing.
     *
     * It is **fixture-authored** and remains so: it demonstrates that the HARNESS can
     * discriminate, and says nothing about real-world retrieval quality. Phase 0.6 §22's
     * multilingual/Roman-Urdu/cabin corpora remain `DATA REQUIRED`, and this does not
     * substitute for them.
     *
     * ## A stated expectation, recorded BEFORE the run
     *
     * [TermVectorEmbeddingProvider] is a lexical vector-space model, so it must fail most of
     * these queries — as must BM25. A purely lexical system scoring at or near chance here is
     * the **expected and correct** result, and it is the baseline a real embedding candidate
     * has to beat. The decoys exist so that a lexical match, where one does occur, lands on
     * the wrong document rather than merely being absent: that distinguishes "matched the
     * wrong thing" from "matched nothing", which a bare miss cannot.
     */
    val SPRINT23_PARAPHRASE = RagBenchmarkDataset(
        version = "2026.09-sprint23-paraphrase",
        governance = mapOf(
            "collection" to "fixture-authored",
            "register" to "english",
            "language" to "en",
            "source" to "local_fixtures",
            "split" to "train",
            "difficulty" to "fixture-paraphrase",
            "note" to "no content term shared between a query and its target document",
        ),
        documents = listOf(
            BenchmarkDocument("cabin-chill", "HVAC", "Lowering the cabin air temperature is done through the climate control panel thermostat."),
            // Lexical decoy for `cabin-chill`: shares "temperature" but is not the answer.
            BenchmarkDocument("cabin-chill-decoy", "HVAC", "The thermostat housing temperature sensor is described in the service manual."),
            BenchmarkDocument("vent-seat", "COMFORT", "The ventilated seat draws air through the cushion perforations to cool the occupant."),
            // Lexical decoy for `vent-seat`.
            BenchmarkDocument("vent-seat-decoy", "COMFORT", "Seat trim removal requires a plastic pry tool and patience."),
            BenchmarkDocument("audio-level", "AUDIO", "Media loudness is adjusted with the volume dial on the steering wheel."),
            BenchmarkDocument("eco-drive", "HVAC", "Economy driving lowers fuel consumption by easing the compressor duty cycle."),
            BenchmarkDocument("defog-glass", "DEFROST", "Fogging on the windshield is cleared by warming it with directed airflow."),
            BenchmarkDocument("charge-battery", "UNSUPPORTED_FEATURE", "Replenishing the traction pack happens at a charging post."),
        ),
        queries = listOf(
            LabeledQuery("make it colder in here", setOf("cabin-chill")),
            LabeledQuery("my back gets sweaty", setOf("vent-seat")),
            LabeledQuery("turn the music louder", setOf("audio-level")),
            LabeledQuery("burn less petrol", setOf("eco-drive")),
            LabeledQuery("the glass is misting over", setOf("defog-glass")),
            // Unsupported on this vehicle — correct retrieval is nothing at all.
            LabeledQuery("where do I plug in", emptySet()),
        ),
    )

    val ALL = listOf(SPRINT9_FIXTURES, SPRINT23_PARAPHRASE)
}
