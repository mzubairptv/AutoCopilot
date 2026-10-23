package com.aurocopilot.app.eval

import com.aurocopilot.app.engine.LlamaServerEmbeddingProvider
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.rag.EmbeddingProvider
import com.aurocopilot.rag.HashingEmbeddingProvider
import com.aurocopilot.rag.HybridRetriever
import com.aurocopilot.rag.LexicalIndex
import com.aurocopilot.rag.QueryCoverageReranker
import com.aurocopilot.rag.RagBenchmarkDataset
import com.aurocopilot.rag.RagBenchmarkDatasets
import com.aurocopilot.rag.RetrievalMetrics
import com.aurocopilot.rag.TermVectorEmbeddingProvider
import com.aurocopilot.rag.VectorIndex
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.writeText
import kotlin.system.exitProcess
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * `ADR-039` (rung 23): the **model-backed** retrieval benchmark — it measures a real embedding
 * candidate against the JVM baselines on the same frozen datasets, and writes a report naming
 * every axis.
 *
 * ## Why a `main` and not a test
 *
 * The SLM eval harness made this choice first (`RealSlmEvalMain`, ADR-028 → ADR-034) for a
 * reason that applies unchanged: a benchmark that needs a **local server holding a multi-GB
 * model** cannot be part of a CI gate. `./gradlew test` must stay hermetic and offline — the
 * `ModuleBoundaryTest` offline guard is a promise to the whole freeze that the core runtime
 * needs no network. So this runs on demand, from the command line, and its numbers land in
 * `build/eval/` as a report rather than in the test count.
 *
 * The whole JVM-baseline half of the matrix is measured by `:rag`'s test suite, which needs no
 * server. This runner repeats those baselines **deliberately**: a candidate's number is only
 * meaningful beside the baseline it ran with that day, on that dataset version, with that
 * reranker. Reading a model's score out of a different report is how a comparison quietly
 * stops being one.
 *
 * ## Fail-closed
 *
 * If the server is unreachable, this prints the failure and exits non-zero **without writing a
 * report**. A report that exists must mean the candidate was actually measured; a partial or
 * silent-zero file is worse than no file, because it can be quoted later as a result.
 *
 * ## Provenance — every axis the SLM harness paid to learn
 *
 * The filename and the report body carry the provider, the reranker, the dataset VERSION and
 * `k`. ADR-032 lost a whole iteration's report to a filename that did not name the configuration
 * that produced it; ADR-034 then found the row set itself moves every denominator. Both lessons
 * are applied here up front rather than after the same mistake costs another run.
 */
class RagEmbeddingEvalMain(
    /** Which datasets to measure. Both by default — the candidate is scored where headroom exists. */
    private val datasets: List<RagBenchmarkDataset> = RagBenchmarkDatasets.ALL,
) {

    private data class Config(val label: String, val embedding: String, val reranker: String)

    /**
     * Runs the matrix against [datasets] and writes one report per dataset version.
     *
     * @return process exit code — 0 when every requested dataset was measured.
     */
    fun run(reportsDir: Path, baseUrl: String, k: Int = DEFAULT_K): Int {
        val candidate = LlamaServerEmbeddingProvider(baseUrl = baseUrl)

        // Probe BEFORE building anything. One embed call answers "is the server up, started
        // with --embeddings, and serving the model this run declares" — and it fails closed,
        // so no report is written for a candidate that was never reached.
        val probe = try {
            val vector = candidate.embed("retrieval probe")
            println("== RAG embedding benchmark — candidate reached ==")
            println("baseUrl : $baseUrl")
            println("model   : ${LlamaServerInference.MODEL_ID}")
            println("dims    : ${vector.size}")
            vector.size
        } catch (failure: Exception) {
            System.err.println(
                "FAIL-CLOSED: the embedding candidate at $baseUrl could not be probed.\n" +
                    "  ${failure.message}\n" +
                    "Start it first:\n" +
                    "  llama-server -m <path>/gemma-2-2b-it-Q4_K_M.gguf --port 8082 --embeddings --pooling mean\n" +
                    "No report was written: an unmeasured candidate must not leave a file behind.",
            )
            return 2
        }

        Files.createDirectories(reportsDir)
        datasets.forEach { dataset ->
            val configs = configsFor(dataset)
            val rows = configs.map { config -> measure(dataset, config, candidate, k) }
            printTable(dataset, rows, k)
            val out = reportsDir.resolve(reportFileName(dataset, k))
            out.writeText(renderReport(dataset, rows, baseUrl, probe, k), Charsets.UTF_8)
            println("wrote $out")
        }

        // The harness measures; it does not gate. Exit 0 with whatever the numbers are.
        return 0
    }

    /**
     * The configurations measured. The candidate appears at dense-only, hybrid and
     * hybrid+reranker so a reader can see WHERE a difference enters — a single hybrid number
     * cannot distinguish "the embedding is better" from "fusion made it better".
     */
    private fun configsFor(dataset: RagBenchmarkDataset): List<Config> = listOf(
        Config("lexical-only", "n/a (no dense half)", "none"),
        Config("dense-only", "hash (fixture)", "none"),
        Config("dense-only", "term-vector (fitted)", "none"),
        Config("dense-only", CANDIDATE_LABEL, "none"),
        Config("hybrid", "term-vector (fitted)", "none"),
        Config("hybrid", CANDIDATE_LABEL, "none"),
        Config("hybrid+reranker", "term-vector (fitted)", "query-coverage"),
        Config("hybrid+reranker", CANDIDATE_LABEL, "query-coverage"),
    )

    private fun measure(
        dataset: RagBenchmarkDataset,
        config: Config,
        candidate: EmbeddingProvider,
        k: Int,
    ): RetrievalMetrics.Aggregate {
        val chunks = dataset.chunks()
        val lexical = LexicalIndex.build(chunks)
        val reranker = QueryCoverageReranker()

        // Provider instances are per-configuration so the dimension latch and any provider
        // state cannot leak between the rows of one report.
        val hash = HashingEmbeddingProvider()
        val termVector = TermVectorEmbeddingProvider.fit(chunks.map { it.text })
        val hashIndex = VectorIndex.build(chunks, hash)
        val termVectorIndex = VectorIndex.build(chunks, termVector)
        val candidateIndex = VectorIndex.build(chunks, candidate)

        val retrieve: (String, Int) -> List<com.aurocopilot.rag.ScoredChunk> = when {
            config.label == "lexical-only" ->
                { q, top -> HybridRetriever(LexicalIndex.build(chunks), null).retrieve(q, top).ranked }

            config.label == "dense-only" -> when (config.embedding) {
                "hash (fixture)" -> { q, top -> hashIndex.search(hash.embed(q), top, similarityFloor = -1f) }
                "term-vector (fitted)" -> { q, top -> termVectorIndex.search(termVector.embed(q), top, similarityFloor = -1f) }
                else -> { q, top -> candidateIndex.search(candidate.embed(q), top, similarityFloor = -1f) }
            }

            config.reranker == "none" -> when (config.embedding) {
                "term-vector (fitted)" -> { q, top -> HybridRetriever(lexical, termVectorIndex, termVector).retrieve(q, top).ranked }
                else -> { q, top -> HybridRetriever(lexical, candidateIndex, candidate).retrieve(q, top).ranked }
            }

            else -> when (config.embedding) {
                "term-vector (fitted)" -> { q, top ->
                    HybridRetriever(lexical, termVectorIndex, termVector, reranker).retrieve(q, top).ranked
                }
                else -> { q, top ->
                    HybridRetriever(lexical, candidateIndex, candidate, reranker).retrieve(q, top).ranked
                }
            }
        }

        val label = "${config.label} · ${config.embedding} · ${config.reranker}"
        return RetrievalMetrics.evaluate(dataset, chunks, k, label, retrieve)
    }

    private fun printTable(dataset: RagBenchmarkDataset, rows: List<RetrievalMetrics.Aggregate>, k: Int) {
        println()
        println("--- dataset ${dataset.version} (${dataset.documents.size} docs, ${dataset.queries.size} queries) ---")
        val candidateHead = rows.filter { it.label.contains(CANDIDATE_LABEL) }.map { it.mrr }.maxOrNull()
        val baselineHead = rows.filter { it.label.startsWith("lexical-only") }.map { it.mrr }.maxOrNull()
        println("comparison marker: lexical-only MRR=$baselineHead · candidate best MRR=$candidateHead")
        println(
            "%-14s %-24s %-15s %8s %8s %8s %8s".format(
                "config", "embedding", "reranker", "recall@$k", "prec@$k", "mrr", "ndcg@$k",
            ),
        )
        rows.forEach {
            println(
                "%-14s %-24s %-15s %8.3f %8.3f %8.3f %8.3f".format(
                    it.label.substringBefore(" · "),
                    it.label.substringAfter(" · ").substringBefore(" · "),
                    it.label.substringAfterLast(" · "),
                    it.recallAtK, it.precisionAtK, it.mrr, it.ndcgAtK,
                ),
            )
        }
    }

    private fun renderReport(
        dataset: RagBenchmarkDataset,
        rows: List<RetrievalMetrics.Aggregate>,
        baseUrl: String,
        dimensions: Int,
        k: Int,
    ): String = buildJsonObject {
        putJsonObject("provenance") {
            put("harness", "rag_embedding_eval")
            put("candidate_provider", CANDIDATE_LABEL)
            put("candidate_model", LlamaServerInference.MODEL_ID)
            put("candidate_base_url", baseUrl)
            put("candidate_dimensions", dimensions)
            put("candidate_artifact", "Q4_K_M GGUF, instruction-tuned GENERATION model used as an embedding candidate")
            put("selection_status", "NOT A SELECTION — embedding cell remains OPEN — MODEL BENCHMARK (Phase 0.4 §27, roadmap §30.7)")
            put("k", k)
            put("reranker", "QueryCoverageReranker (coverage ${QueryCoverageReranker.COVERAGE_WEIGHT}, proximity ${QueryCoverageReranker.PROXIMITY_WEIGHT}, prior ${QueryCoverageReranker.PRIOR_WEIGHT})")
            put("reranker_selection_status", "NOT A SELECTION — reranker cell remains OPEN — MODEL BENCHMARK")
            put("dataset_version", dataset.version)
            put("dataset_documents", dataset.documents.size)
            put("dataset_queries", dataset.queries.size)
            putJsonObject("governance") { dataset.governance.forEach { (key, value) -> put(key, value) } }
            putJsonArray("axes") {
                add("embedding_provider"); add("reranker"); add("dataset_version"); add("retrieval_config"); add("k")
            }
        }
        putJsonArray("rows") {
            rows.forEach { row ->
                add(
                    buildJsonObject {
                        put("label", row.label)
                        put("recall_at_k", row.recallAtK)
                        put("precision_at_k", row.precisionAtK)
                        put("mrr", row.mrr)
                        put("ndcg_at_k", row.ndcgAtK)
                        putJsonArray("per_query") {
                            row.perQuery.forEach { q ->
                                add(
                                    buildJsonObject {
                                        put("query", q.query)
                                        put("relevant", q.relevantCount)
                                        put("ranked", q.rankedCount)
                                        put("recall_at_k", q.recallAtK)
                                        put("precision_at_k", q.precisionAtK)
                                        put("mrr", q.mrr)
                                        put("ndcg_at_k", q.ndcgAtK)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        }
        putJsonArray("unmeasured") {
            // Named rather than left absent, so nobody reads this file as covering them.
            add("§22 multilingual / Roman-Urdu / cabin corpora — DATA REQUIRED; the datasets here are fixture-authored")
            add("model selection for the embedding or reranker ports — both cells stay OPEN")
            add("env B (AAOS emulator) and env D (hardware) — separate rungs")
        }
    }.toString()

    companion object {
        const val DEFAULT_K: Int = 3

        /** Candidate identity as it appears in labels and filenames. */
        val CANDIDATE_LABEL: String = "llama-server ${LlamaServerInference.MODEL_ID}"

        /**
         * Report filename — provider, reranker and dataset VERSION, all three (ADR-032 D2,
         * ADR-034 D2). Sanitized because a dataset version contains dots.
         */
        fun reportFileName(
            dataset: RagBenchmarkDataset,
            k: Int,
            candidateLabel: String = CANDIDATE_LABEL,
        ): String {
            fun slug(raw: String) = raw.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '-' }
                .joinToString("")
                .replace(Regex("-+"), "-")
            return "rag_eval_provider-${slug(candidateLabel)}_rr-query-coverage_" +
                "${dataset.version}_k$k.json"
        }

    }
}

/** CLI entry: `--base-url=... --reports-dir=... --k=N` */
fun main(args: Array<String>) {
    var reportsDir: Path = Paths.get("build/eval")
    var baseUrl: String = LlamaServerEmbeddingProvider.DEFAULT_BASE_URL
    var k: Int = RagEmbeddingEvalMain.DEFAULT_K
    for (arg in args) {
        when {
            arg.startsWith("--reports-dir=") -> reportsDir = Paths.get(arg.substringAfter('='))
            arg.startsWith("--base-url=") -> baseUrl = arg.substringAfter('=')
            arg.startsWith("--k=") -> k = arg.substringAfter('=').toInt()
        }
    }
    exitProcess(RagEmbeddingEvalMain().run(reportsDir, baseUrl, k))
}
