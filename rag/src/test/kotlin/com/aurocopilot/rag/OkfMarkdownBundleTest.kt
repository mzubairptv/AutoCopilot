package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Plan Phase 3: the OKF v0.1 Markdown compiler. Every profile rule has a case that breaks it, and
 * the happy path proves the section mapping a citation depends on.
 */
class OkfMarkdownBundleTest {

    private fun concept(
        type: String = "metric",
        title: String = "Trip metrics",
        trust: String = "project_authored",
        source: String = "AuroCopilot repository",
        sourceRef: String = "engine.kt",
        scope: String = "generic",
        language: String = "EN",
        safety: String = "false",
        body: String = "# Trip metrics\n\nOverview text.\n\n## Distance\n\nIntegrated speed.\n\n### Gaps\n\nIgnored past 10 s.\n",
        omit: String? = null,
    ): String {
        val fields = linkedMapOf(
            "type" to type, "title" to title, "description" to "d", "tags" to "[a, b]",
            "timestamp" to "2026-10-09", "language" to language, "trust_level" to trust,
            "source" to source, "source_ref" to sourceRef, "vehicle_scope" to scope,
            "safety_critical" to safety, "version" to "1",
        )
        omit?.let { fields.remove(it) }
        return "---\n" + fields.entries.joinToString("\n") { "${it.key}: ${it.value}" } + "\n---\n\n" + body
    }

    private fun compiled(vararg sources: Pair<String, String>): OkfMarkdownBundle.Result.Compiled =
        assertIs(OkfMarkdownBundle.compileFiles(sources.toMap()))

    private fun problems(vararg sources: Pair<String, String>): List<String> =
        assertIs<OkfMarkdownBundle.Result.Rejected>(OkfMarkdownBundle.compileFiles(sources.toMap())).problems

    @Test
    fun `each section becomes one document titled with its heading path`() {
        val result = compiled("analytics/trip-metrics" to concept())
        val titles = result.bundle.documents.map { it.title }
        assertEquals(
            listOf("Trip metrics", "Trip metrics › Distance", "Trip metrics › Distance › Gaps"),
            titles,
        )
        val ids = result.bundle.documents.map { it.id }
        assertEquals(
            listOf(
                "analytics/trip-metrics",
                "analytics/trip-metrics#Distance",
                "analytics/trip-metrics#Distance#Gaps",
            ),
            ids,
        )
        assertTrue(result.bundle.documents.all { it.source == "analytics/trip-metrics" })
        assertEquals(1, result.conceptCount)
    }

    @Test
    fun `the compiled bundle is accepted by the runtime ingestor`() {
        val bundle = compiled("analytics/trip-metrics" to concept()).bundle
        val corpus = KnowledgeCorpus.empty()
        val report = OpenKnowledgeIngestor(corpus, Chunker(), embeddingProvider = null)
            .ingestAndReplace(bundle, corpusVersion = 1)
        assertNull(report.problem)
        assertEquals(3, corpus.currentDocuments.size)
    }

    @Test
    fun `an edited section gets a new version even when the frontmatter number did not move`() {
        val before = compiled("a/b" to concept()).bundle.documents.first { it.title.orEmpty().endsWith("Distance") }
        val edited = concept(body = "# T\n\n## Distance\n\nIntegrated speed, trapezoidal.\n")
        val after = compiled("a/b" to edited).bundle.documents.first { it.title.orEmpty().endsWith("Distance") }
        assertEquals(before.id, after.id, "identity is the heading path, stable across edits")
        assertTrue(before.version != after.version, "content change must change the version")
    }

    @Test
    fun `a safety-critical concept marks its sections`() {
        val doc = compiled("w/x" to concept(type = "warning", safety = "true")).bundle.documents.first()
        assertEquals(OkfMarkdownBundle.SAFETY_CRITICAL_SOURCE_TYPE, doc.sourceType)
        assertEquals("warning", doc.category)
    }

    @Test
    fun `every required profile key is enforced`() {
        val p = problems("a/b" to concept(omit = "source_ref"))
        assertTrue(p.any { "missing 'source_ref'" in it }, p.toString())
    }

    @Test
    fun `closed vocabularies reject unknown values`() {
        assertTrue(problems("a/b" to concept(type = "recipe")).any { "unknown type" in it })
        assertTrue(problems("a/b" to concept(language = "en")).any { "unknown language" in it })
        assertTrue(problems("a/b" to concept(trust = "oem")).any { "unknown trust_level" in it })
        assertTrue(problems("a/b" to concept(safety = "yes")).any { "safety_critical" in it })
    }

    @Test
    fun `a generic concept may not speak about this vehicle`() {
        val body = "# T\n\nThe recommended pressure for this vehicle is 32 PSI.\n"
        assertTrue(problems("a/b" to concept(body = body)).any { "this vehicle" in it })
    }

    @Test
    fun `non-project knowledge must name its source`() {
        val p = problems("a/b" to concept(trust = "curated_technical", sourceRef = ""))
        assertTrue(p.any { "requires a named source" in it || "missing 'source_ref'" in it }, p.toString())
    }

    @Test
    fun `links must resolve inside the bundle`() {
        val body = "# T\n\nSee [metrics](/analytics/trip-metrics.md) and [x](missing.md) and [web](https://x.org).\n"
        val p = problems("analytics/trip-metrics" to concept(), "app/a" to concept(body = body))
        assertEquals(listOf("app/a: dangling link 'missing.md'"), p)
    }

    @Test
    fun `relative links resolve against the concept's directory`() {
        assertEquals("app/commands", OkfMarkdownBundle.resolveLink("app/features", "commands.md"))
        assertEquals("vehicle/controls", OkfMarkdownBundle.resolveLink("app/features", "../vehicle/controls.md#x"))
        assertEquals("app/features", OkfMarkdownBundle.resolveLink("index", "/app/features.md"))
        assertNull(OkfMarkdownBundle.resolveLink("index", "https://example.org/a.md"))
    }

    @Test
    fun `missing or nested frontmatter is refused, never half-read`() {
        assertTrue(problems("a/b" to "# no frontmatter\n").any { "missing YAML frontmatter" in it })
        val nested = "---\ntype: metric\nnested:\n  child: 1\n---\n# T\n\nx\n"
        assertTrue(problems("a/b" to nested).any { "unsupported YAML structure" in it })
    }

    @Test
    fun `an oversized section is refused`() {
        val body = "# T\n\n" + "word ".repeat(OkfMarkdownBundle.MAX_SECTION_CHARS) + "\n"
        assertTrue(problems("a/b" to concept(body = body)).any { "exceeds" in it })
    }

    @Test
    fun `fenced code is kept as section text, not parsed as headings`() {
        val body = "# T\n\n## Example\n\n```\n## not a heading\n```\n"
        val docs = compiled("a/b" to concept(body = body)).bundle.documents
        assertEquals(1, docs.size)
        assertTrue("## not a heading" in docs.single().text.orEmpty())
    }

    @Test
    fun `CRLF sources compile the same as LF`() {
        val lf = compiled("a/b" to concept()).bundle
        val crlf = compiled("a/b" to concept().replace("\n", "\r\n")).bundle
        assertEquals(lf, crlf)
    }
}
