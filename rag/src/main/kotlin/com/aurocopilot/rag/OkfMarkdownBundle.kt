package com.aurocopilot.rag

import java.nio.file.Files
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Compiles an Open Knowledge Format **v0.1** Markdown bundle (a directory of CommonMark files with
 * YAML frontmatter; only `type` is mandatory in the spec) into the runtime [OpenKnowledgeFormat]
 * JSON bundle that ADR-065's ingestor already consumes.
 *
 * ## Why compile instead of parsing Markdown on the device
 *
 * The runtime path stays exactly as ADR-065 left it — all-or-nothing ingestion of a JSON asset that
 * the JVM gate ingests on every run — and the device never PARSES Markdown: it reads the compiled
 * result. Humans edit Markdown in git; the build checks it. (This compiler does live in `:rag`'s
 * main source set, so it is packaged into debug builds; nothing on the device calls [compile], and
 * the R8-minified release build is free to strip it.)
 *
 * ## Mapping: one SECTION becomes one runtime document
 *
 * Each `##`/`###` section of a concept is emitted as its own [OpenKnowledgeDocument], titled
 * `Concept title › Section › Subsection`, with `source` = the concept's bundle path. A retrieved
 * passage therefore always carries the heading path a citation needs, and no corpus-model field had
 * to be added (format version stays 1). Text before the first `##` heading becomes the concept's
 * overview section, titled with the concept title alone.
 *
 * ## The project profile (validated here; the spec itself is minimally opinionated)
 *
 * Beyond the spec's `type`, every concept must carry `title`, `description`, `language` (closed:
 * `EN`/`UR`), `trust_level` (the closed [TrustLevel] wire values), `source`, `source_ref`,
 * `vehicle_scope`, `safety_critical`, `version` and `timestamp`. `type` is closed to [CONCEPT_TYPES].
 * Two content rules guard against invented specifications: a `generic` concept may not speak about
 * "this vehicle", and a concept that is not `project_authored` must name the source it came from.
 * Links must resolve to a concept inside the bundle (or be absolute http(s) URLs).
 *
 * A bundle with ANY problem compiles to nothing: [compile] returns the full problem list and no
 * output, the same all-or-nothing posture as the runtime ingestor.
 */
object OkfMarkdownBundle {

    /** The closed concept-type vocabulary of this bundle's profile. */
    val CONCEPT_TYPES: Set<String> = setOf(
        "index", "feature", "command", "help", "policy", "data_field", "control",
        "metric", "dtc", "warning", "maintenance",
    )

    /** Closed language tags of the profile — resolves the `"en"`/`"EN"` trap [OpenKnowledgeFormat] records. */
    val LANGUAGES: Set<String> = setOf("EN", "UR")

    private val REQUIRED_KEYS = listOf(
        "type", "title", "description", "language", "trust_level", "source", "source_ref",
        "vehicle_scope", "safety_critical", "version", "timestamp",
    )

    /** Upper bound on one section's text — a section past this is a document to split, not a chunk. */
    const val MAX_SECTION_CHARS: Int = 2_000

    /** A compiled result: either the bundle or every problem found. Never both. */
    sealed interface Result {
        data class Compiled(val bundle: OpenKnowledgeFormat, val conceptCount: Int) : Result
        data class Rejected(val problems: List<String>) : Result
    }

    /** A parsed concept file. */
    data class Concept(
        val conceptId: String,
        val frontmatter: Map<String, String>,
        val sections: List<Section>,
        val links: List<String>,
    )

    /** One section: its heading path below the concept title, and its body text. */
    data class Section(val headings: List<String>, val text: String)

    /** Compiles every `*.md` under [root]. */
    fun compile(root: Path): Result {
        val files = Files.walk(root).use { stream ->
            stream.filter { it.isRegularFile() && it.extension == "md" }.sorted().collect(java.util.stream.Collectors.toList())
        }
        return compileFiles(files.associate { conceptIdOf(root, it) to it.readText(Charsets.UTF_8) })
    }

    /** Compiles in-memory sources keyed by concept id (`app/features`) — the testable core. */
    fun compileFiles(sources: Map<String, String>): Result {
        val problems = mutableListOf<String>()
        val concepts = sources.toSortedMap().mapNotNull { (id, text) ->
            parseConcept(id, text).fold(
                onSuccess = { it },
                onFailure = { problems += "$id: ${it.message}"; null },
            )
        }
        if (concepts.isEmpty() && problems.isEmpty()) problems += "bundle contains no concepts"
        val ids = concepts.map { it.conceptId }.toSet()
        concepts.forEach { problems += validate(it, ids) }
        if (problems.isNotEmpty()) return Result.Rejected(problems)

        val documents = concepts.flatMap { concept -> toDocuments(concept) }
        val duplicate = documents.groupBy { it.id }.filterValues { it.size > 1 }.keys
        if (duplicate.isNotEmpty()) {
            return Result.Rejected(duplicate.map { "duplicate section identity '$it'" })
        }
        return Result.Compiled(OpenKnowledgeFormat(formatVersion = 1, documents = documents), concepts.size)
    }

    // ------------------------------------------------------------------------------- parsing

    internal fun conceptIdOf(root: Path, file: Path): String =
        root.relativize(file).invariantSeparatorsPathString.removeSuffix(".md")

    internal fun parseConcept(conceptId: String, raw: String): kotlin.Result<Concept> = runCatching {
        val text = raw.replace("\r\n", "\n")
        require(text.startsWith("---\n")) { "missing YAML frontmatter (file must start with ---)" }
        val end = text.indexOf("\n---\n", startIndex = 4)
        require(end > 0) { "unterminated YAML frontmatter" }
        val frontmatter = parseFrontmatter(text.substring(4, end))
        val body = text.substring(end + "\n---\n".length)
        Concept(conceptId, frontmatter, parseSections(body), parseLinks(body))
    }

    /**
     * The profile's frontmatter subset: `key: value` lines, values optionally quoted, and inline
     * lists `[a, b]` kept verbatim. Nested YAML is rejected rather than half-read — a parser that
     * silently dropped structure would be a data-loss surface.
     */
    internal fun parseFrontmatter(block: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        block.lines().filter { it.isNotBlank() }.forEach { line ->
            require(!line.startsWith(" ") && !line.startsWith("\t") && !line.startsWith("-")) {
                "unsupported YAML structure (nested or block list): '$line'"
            }
            val colon = line.indexOf(':')
            require(colon > 0) { "frontmatter line is not 'key: value': '$line'" }
            val key = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim().removeSurrounding("\"")
            require(key !in result) { "duplicate frontmatter key '$key'" }
            result[key] = value
        }
        return result
    }

    /** Splits the body on `#`/`##`/`###` headings; `#` is the concept title and opens the overview. */
    internal fun parseSections(body: String): List<Section> {
        val sections = mutableListOf<Section>()
        var h2: String? = null
        var h3: String? = null
        val buffer = StringBuilder()
        fun flush() {
            val content = buffer.toString().trim()
            if (content.isNotEmpty()) sections += Section(listOfNotNull(h2, h3), content)
            buffer.clear()
        }
        var inFence = false
        body.lines().forEach { line ->
            if (line.trimStart().startsWith("```")) inFence = !inFence
            when {
                inFence -> buffer.appendLine(line)
                line.startsWith("### ") -> { flush(); h3 = line.removePrefix("### ").trim() }
                line.startsWith("## ") -> { flush(); h2 = line.removePrefix("## ").trim(); h3 = null }
                line.startsWith("# ") -> { flush(); h2 = null; h3 = null }
                else -> buffer.appendLine(line)
            }
        }
        flush()
        return sections
    }

    private val LINK = Regex("""\[[^\]]*]\(([^)\s]+)\)""")

    /**
     * 2026-12-29: a sentence that only sends the reader elsewhere ("See the [driving score](…).") names the other page's
     * subject and answers nothing about it, yet the search ranked its section above the page it points to. The link is
     * still checked ([parseLinks] reads the whole body); only the compiled text leaves the sentence out.
     */
    internal fun withoutPointers(text: String): String = text.replace(POINTER, "").trim().ifEmpty { text }

    private val POINTER = Regex("""(?:\s*)(?:\bSee (?:also )?(?:the )?|دیکھیں )\[[^\]]*]\([^)\s]+\)[.۔]""")

    internal fun parseLinks(body: String): List<String> = LINK.findAll(body).map { it.groupValues[1] }.toList()

    // ---------------------------------------------------------------------------- validation

    private val THIS_VEHICLE = Regex("""\bthis vehicle\b""", RegexOption.IGNORE_CASE)

    internal fun validate(concept: Concept, conceptIds: Set<String>): List<String> {
        val id = concept.conceptId
        val fm = concept.frontmatter
        val problems = mutableListOf<String>()
        REQUIRED_KEYS.filter { fm[it].isNullOrBlank() }.forEach { problems += "$id: missing '$it'" }
        fm["type"]?.takeIf { it.isNotBlank() && it !in CONCEPT_TYPES }
            ?.let { problems += "$id: unknown type '$it' (closed set: ${CONCEPT_TYPES.sorted()})" }
        fm["language"]?.takeIf { it.isNotBlank() && it !in LANGUAGES }
            ?.let { problems += "$id: unknown language '$it' (closed set: $LANGUAGES)" }
        val trust = fm["trust_level"]?.takeIf { it.isNotBlank() }
        if (trust != null && runCatching { TrustLevel.fromWire(trust) }.isFailure) {
            problems += "$id: unknown trust_level '$trust'"
        }
        fm["safety_critical"]?.takeIf { it.isNotBlank() && it !in setOf("true", "false") }
            ?.let { problems += "$id: safety_critical must be true or false, was '$it'" }
        if (concept.sections.isEmpty()) problems += "$id: concept has no body text"
        concept.sections.filter { it.text.length > MAX_SECTION_CHARS }.forEach {
            problems += "$id: section '${it.headings.joinToString(" › ")}' exceeds $MAX_SECTION_CHARS chars — split it"
        }
        // Content rule 1: a generic concept cannot make claims about a specific vehicle.
        if (fm["vehicle_scope"] == "generic" && concept.sections.any { THIS_VEHICLE.containsMatchIn(it.text) }) {
            problems += "$id: vehicle_scope is generic but the text speaks about 'this vehicle'"
        }
        // Content rule 2: knowledge not written by the project must say where it came from.
        if (trust != null && trust != TrustLevel.PROJECT_AUTHORED.wire &&
            (fm["source"].isNullOrBlank() || fm["source_ref"].isNullOrBlank())
        ) {
            problems += "$id: trust_level '$trust' requires a named source and source_ref"
        }
        concept.links.forEach { link ->
            val resolved = resolveLink(id, link)
            if (resolved != null && resolved !in conceptIds) problems += "$id: dangling link '$link'"
        }
        return problems
    }

    /** The concept id a link points at, or null for an external URL / pure anchor. */
    internal fun resolveLink(fromConcept: String, link: String): String? {
        if (link.startsWith("http://") || link.startsWith("https://") || link.startsWith("#")) return null
        val path = link.substringBefore('#').removeSuffix(".md")
        if (path.startsWith("/")) return path.removePrefix("/")
        val base = fromConcept.substringBeforeLast('/', missingDelimiterValue = "")
        val parts = ArrayDeque<String>()
        (if (base.isEmpty()) path else "$base/$path").split('/').forEach { segment ->
            when (segment) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(segment)
            }
        }
        return parts.joinToString("/")
    }

    // ------------------------------------------------------------------------------ emission

    private fun toDocuments(concept: Concept): List<OpenKnowledgeDocument> {
        val fm = concept.frontmatter
        val title = fm.getValue("title")
        return concept.sections.map { section ->
            val body = withoutPointers(section.text)
            val sectionTitle = (listOf(title) + section.headings).joinToString(SECTION_SEPARATOR)
            val identity = (listOf(concept.conceptId) + section.headings).joinToString("#")
            OpenKnowledgeDocument(
                id = identity,
                title = sectionTitle,
                source = concept.conceptId,
                // The version identifies CONTENT, so an edited section is a new version even when
                // a human forgot to bump the frontmatter number.
                version = "${fm.getValue("version")}+${contentHash(body)}",
                vehicleScope = fm.getValue("vehicle_scope"),
                language = fm.getValue("language"),
                trustLevel = fm.getValue("trust_level"),
                category = fm.getValue("type"),
                publicationDate = fm.getValue("timestamp"),
                sourceType = if (fm["safety_critical"] == "true") SAFETY_CRITICAL_SOURCE_TYPE else fm.getValue("type"),
                // The heading path is INDEXED with the body: a section titled "Idle time" whose body
                // never repeats those words must still be found by "how is idle time calculated"
                // (measured: without it the leg cited the feature overview instead). The quoting
                // side strips this first line again — see [bodyOf].
                text = sectionTitle + TITLE_LINE_SEPARATOR + body,
            )
        }
    }

    /**
     * The compiled bundle as the shipped asset text: pretty-printed so a content change is a
     * reviewable diff, LF line endings, trailing newline — byte-stable for the golden check.
     */
    fun toJson(bundle: OpenKnowledgeFormat): String =
        PRETTY_JSON.encodeToString(OpenKnowledgeFormat.serializer(), bundle) + "\n"

    private val PRETTY_JSON = Json { prettyPrint = true; encodeDefaults = true }

    /** Separates the indexed title line from the section body in a compiled document's text. */
    const val TITLE_LINE_SEPARATOR: String = "\n\n"

    /**
     * The body of a compiled section's [text] without its indexed title line, given the document
     * [title]; text that does not start with the title (a hand-written bundle) is returned as is.
     */
    fun bodyOf(text: String, title: String): String =
        text.removePrefix(title + TITLE_LINE_SEPARATOR)

    /** Separator between heading levels in a compiled document title — also what citations show. */
    const val SECTION_SEPARATOR: String = " › "

    /** The `sourceType` a safety-critical concept's sections carry, read by the knowledge leg. */
    const val SAFETY_CRITICAL_SOURCE_TYPE: String = "safety_critical"

    private fun contentHash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .take(6).joinToString("") { "%02x".format(it) }
}
