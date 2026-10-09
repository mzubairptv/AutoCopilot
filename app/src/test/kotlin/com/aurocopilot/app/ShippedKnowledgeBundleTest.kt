package com.aurocopilot.app

import com.aurocopilot.rag.Chunker
import com.aurocopilot.rag.IngestionOutcome
import com.aurocopilot.rag.KnowledgeCorpus
import com.aurocopilot.rag.OkfMarkdownBundle
import com.aurocopilot.rag.OpenKnowledgeFormat
import com.aurocopilot.rag.OpenKnowledgeIngestor
import com.aurocopilot.rag.RagOrchestrator
import com.aurocopilot.rag.RagQuery
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * **Packaging guard** (rung 29, ADR-065 D7 as amended): the Open Knowledge Format bundle that
 * `:aaos-shell` actually ships is a real, ingestible corpus.
 *
 * The delivery decision moved the corpus out of Kotlin and into an asset, which introduced a
 * failure mode the JVM gate could not otherwise see: an asset that is malformed, names an unknown
 * trust level, is refused by the ingestor, or simply holds no documents would fail **on the
 * device**, at launch, with a driver in front of it — while every `:rag` unit test and every wiring
 * test went on passing, because they build their own bundles in memory.
 *
 * So the app's own corpus is checked the way the app gets it: the file is read from the module that
 * packages it, parsed by the production parser, ingested by the production ingestor, and queried
 * through the production retrieval port. A broken bundle fails `gradlew test`, not a launch.
 *
 * `:app`'s test source set is the right home rather than `:testing` (where the structural guards
 * live): `:testing` declares `:domain` only, and this guard has to NAME `:rag` types to be anything
 * other than a hand-rolled JSON check that could disagree with the real parser.
 */
class ShippedKnowledgeBundleTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent
        }
        dir ?: fail("Could not locate the repository root (no settings.gradle.kts above the working directory)")
    }

    /** The one asset path, mirrored from `AuroCopilotActivity.KNOWLEDGE_BUNDLE_ASSET`. */
    private val bundleFile: Path
        get() = repoRoot.resolve("aaos-shell").resolve("src").resolve("main").resolve("assets")
            .resolve("okf").resolve("knowledge.okf.json")

    private fun shippedBundleJson(): String {
        if (!Files.exists(bundleFile)) {
            fail(
                "the shell ships no knowledge bundle at $bundleFile — either the asset was deleted " +
                    "or its path moved away from AuroCopilotActivity.KNOWLEDGE_BUNDLE_ASSET"
            )
        }
        return Files.readString(bundleFile)
    }

    @Test
    fun `the shipped knowledge bundle parses and ingests cleanly`() {
        val bundle = OpenKnowledgeFormat.parse(shippedBundleJson())
        assertEquals(
            OpenKnowledgeFormat.SUPPORTED_FORMAT_VERSION,
            bundle.formatVersion,
            "the shipped bundle must be at the format version this build understands",
        )

        val corpus = KnowledgeCorpus.empty()
        val report = OpenKnowledgeIngestor(corpus, Chunker(), embeddingProvider = null)
            .ingestAndReplace(bundle, corpusVersion = 1)

        assertEquals(
            IngestionOutcome.INGESTED,
            report.outcome,
            "the app's own corpus was refused: ${report.problem}",
        )
        assertTrue(report.isFullySuccessful, "the shipped bundle must be clean: ${report.problem}")
        assertTrue(
            corpus.currentDocuments.isNotEmpty(),
            "an empty shipped bundle would start the app with no knowledge at all",
        )
    }

    /**
     * Identity must be STABLE, which is why the shipped documents carry explicit ids rather than
     * relying on a random source: an anonymous document would resolve to a fresh identity on every
     * launch, so a citation could not be compared across sessions.
     */
    @Test
    fun `the shipped documents carry stable identities`() {
        val bundle = OpenKnowledgeFormat.parse(shippedBundleJson())

        val first = bundle.documents.map { it.resolveDocumentId() }
        val second = OpenKnowledgeFormat.parse(shippedBundleJson()).documents.map { it.resolveDocumentId() }

        assertEquals(first, second, "re-reading the shipped bundle must resolve the same identities")
        assertEquals(
            bundle.documents.size,
            first.toSet().size,
            "two shipped documents resolving to one identity would be refused at ingest",
        )
        assertTrue(
            bundle.documents.all { !it.id.isNullOrBlank() },
            "every shipped document must name its own id rather than depend on the caller's id source",
        )
    }

    /**
     * Plan Phase 3: the shipped asset IS the compiled `knowledge/okf/` OKF v0.1 Markdown bundle —
     * byte for byte. Editing the Markdown without regenerating, or hand-editing the asset, fails
     * here. A bundle the profile rejects fails here too, with every problem listed.
     *
     * Regenerate after a content edit with:
     * `OKF_REGENERATE=1 ./gradlew :app:test --tests '*ShippedKnowledgeBundleTest*' --rerun-tasks`
     */
    @Test
    fun `the shipped asset is the compiled knowledge bundle`() {
        val source = repoRoot.resolve("knowledge").resolve("okf")
        val compiled = when (val result = OkfMarkdownBundle.compile(source)) {
            is OkfMarkdownBundle.Result.Compiled -> OkfMarkdownBundle.toJson(result.bundle)
            is OkfMarkdownBundle.Result.Rejected ->
                fail("knowledge/okf does not compile:\n" + result.problems.joinToString("\n"))
        }
        if (System.getenv("OKF_REGENERATE") == "1") {
            Files.writeString(bundleFile, compiled)
            return
        }
        assertEquals(
            compiled,
            shippedBundleJson().replace("\r\n", "\n"),
            "the shipped asset is stale — regenerate it (see this test's KDoc)",
        )
    }

    /** The shipped corpus is reachable through the real retrieval port — not merely ingestible. */
    @Test
    fun `the shipped corpus answers a query through the retrieval port`() {
        val corpus = KnowledgeCorpus.empty()
        OpenKnowledgeIngestor(corpus, Chunker(), embeddingProvider = null)
            .ingestAndReplace(OpenKnowledgeFormat.parse(shippedBundleJson()), corpusVersion = 1)

        val result = RagOrchestrator(corpus, embeddingProvider = null)
            .retrieve(RagQuery(text = "recommended tire pressure"))

        assertTrue(
            result.evidence.isNotEmpty(),
            "a question the shipped corpus is supposed to answer must retrieve; got status=${result.status}",
        )
    }
}
