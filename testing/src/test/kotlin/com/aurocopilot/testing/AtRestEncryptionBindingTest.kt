package com.aurocopilot.testing

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.relativeTo
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Sprint 24 (ADR-040): the at-rest-encryption BINDING guard — the Part 26 "build-time check" in
 * test form, joining the machinery [ModuleBoundaryTest] already uses for module edges.
 *
 * The Sprint 8 audit classified real crypto as `OPEN — EXPERIMENT REQUIRED` and shipped a
 * loudly-named [com.aurocopilot.safety.PlaintextPlaceholderEncryptionProvider] so nothing could
 * mistake it for protection. Sprint 24 closes that item; these assertions are what keeps it
 * closed. Every one of them is a way the project could silently regress to fail-open:
 *
 *  1. **The placeholder escapes the test source set.** A pass-through codec bound in production
 *     satisfies every type in the graph and protects nothing. No production source may name it
 *     except the file that declares it.
 *  2. **A second cipher appears.** An implementation of the port outside `:safety` is a second
 *     answer to "how is this protected", with its own bugs and no owner. There is exactly one.
 *  3. **A test double reaches production.** `TestPayloadCodec` (masking, no integrity) and
 *     `ThrowingPayloadCodec` exist to probe failure paths. Bound in production they are the
 *     worst outcome available: the shape of encryption with none of its properties.
 *  4. **The composition root stops sealing.** The durable binding must put the cipher between
 *     the medium and the stores. `MemoryEncryptionAtRestWiringTest` proves this BEHAVIOURALLY at
 *     the composed rung; the check here is the cheap one that fails first and points straight at
 *     the deletion.
 *
 * Comment lines are skipped: a KDoc reference to the placeholder (e.g. "this replaces
 * [PlaintextPlaceholderEncryptionProvider]") is documentation, not a binding, and forbidding it
 * would push the reason for the design out of the code that depends on it.
 */
class AtRestEncryptionBindingTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent
        }
        dir ?: fail("Could not locate the repository root (no settings.gradle.kts above the working directory)")
    }

    /** All production `.kt` files under every `<module>/src/main`, relative to the repo root. */
    private fun moduleMainSources(): List<Path> =
        Files.list(repoRoot).use { it.toList() }
            .filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }
            .filter { Files.isDirectory(it.resolve("src").resolve("main")) }
            .flatMap { module ->
                Files.walk(module.resolve("src").resolve("main")).use { walk ->
                    walk.filter { Files.isRegularFile(it) && it.extension == "kt" }.toList()
                }
            }
            .map { it.relativeTo(repoRoot) }

    /** `file:line: text` for every non-comment line in [files] matching [regex]. */
    private fun offendingCode(files: List<Path>, regex: Regex): List<String> =
        files.flatMap { file ->
            Files.readAllLines(repoRoot.resolve(file)).mapIndexedNotNull { index, line ->
                val code = line.trim()
                val isComment = code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")
                if (!isComment && regex.containsMatchIn(line)) "$file:${index + 1}: $code" else null
            }
        }

    private fun moduleOf(file: Path): String = file.getName(0).toString()

    /**
     * `file: declaration` for every class/object whose SUPERTYPE list names [typeName].
     *
     * Line matching is not good enough here, and the first version of this guard proved it: it
     * flagged `AuroCopilotGraph`'s own adapter for mentioning the port as a constructor PARAMETER
     * (`private val provider: AtRestEncryptionProvider`) — taking a cipher is not being one.
     *
     * So the check reads the whole file with comments and parenthesised groups removed: stripping
     * the parameter list is what makes `class X(a: Y) : Port {` and `class X : Port {` the same
     * shape, and the `[^{}]` bounds stop the match from wandering out of one declaration into the
     * next. It is still a heuristic — a supertype expressed through an unusual construct would be
     * missed, which is why the behavioural proof lives in `:app` ([EncryptingMemoryStorage] in the
     * composition root is asserted there on real bytes).
     */
    private fun implementationsOf(files: List<Path>, typeName: String): List<String> =
        files.flatMap { file ->
            val stripped = stripCommentsAndParameters(Files.readString(repoRoot.resolve(file)))
            Regex("""\b(class|object)\s+\w+[^{}]*?:\s*[^{}]*?\b$typeName\b""")
                .findAll(stripped)
                .map { "$file: ${it.value.replace(Regex("\\s+"), " ").trim()}" }
                .toList()
        }

    private fun stripCommentsAndParameters(text: String): String {
        val out = StringBuilder()
        var i = 0
        var depth = 0
        var blockComment = false
        while (i < text.length) {
            val c = text[i]
            when {
                blockComment -> if (c == '*' && text.getOrNull(i + 1) == '/') { blockComment = false; i++ }
                c == '/' && text.getOrNull(i + 1) == '*' -> { blockComment = true; i++ }
                c == '/' && text.getOrNull(i + 1) == '/' -> { while (i < text.length && text[i] != '\n') i++ }
                c == '(' -> depth++
                c == ')' -> if (depth > 0) depth--
                depth == 0 -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private fun assertClean(offenses: List<String>, explanation: String) {
        if (offenses.isNotEmpty()) {
            fail(explanation + "\nOffenses:\n" + offenses.joinToString("\n"))
        }
    }

    @Test
    fun `the fail-open placeholder is bound in no production source (ADR-040)`() {
        val sources = moduleMainSources()
        val placeholder = "PlaintextPlaceholderEncryptionProvider"

        // The declaration itself is allowed to name the class; find that file rather than
        // hard-coding its path, so moving the placeholder does not silently widen the guard.
        val declaring = sources.filter { file ->
            Files.readAllLines(repoRoot.resolve(file)).any { Regex("""^\s*(class|object)\s+$placeholder\b""").containsMatchIn(it) }
        }
        assertTrue(declaring.size == 1, "expected exactly one declaration of $placeholder, found: $declaring")

        assertClean(
            offendingCode(sources - declaring.toSet(), Regex("\\b$placeholder\\b")),
            "At-rest encryption must not regress to plaintext: the placeholder is a test/ compile-time " +
                "stand-in only (Phase 0.5 §21, ADR-040).",
        )
    }

    @Test
    fun `there is exactly one cipher - no AtRestEncryptionProvider implementation outside safety`() {
        val sources = moduleMainSources().filter { moduleOf(it) != "safety" }

        assertClean(
            implementationsOf(sources, "AtRestEncryptionProvider"),
            "A second AtRestEncryptionProvider implementation is a second, unowned answer to how data is " +
                "protected at rest (ADR-021 D1, ADR-040).",
        )
    }

    @Test
    fun `test-only payload codecs stay out of production`() {
        val sources = moduleMainSources()

        assertClean(
            offendingCode(sources, Regex("\\b(TestPayloadCodec|ThrowingPayloadCodec)\\b")),
            "These doubles exist to probe failure paths (masking without integrity, or always failing). " +
                "Bound in production they are encryption's shape with none of its properties (ADR-040).",
        )
    }

    @Test
    fun `the composition root seals its durable medium`() {
        val graph = repoRoot.resolve("app/src/main/kotlin/com/aurocopilot/app/AuroCopilotGraph.kt")
        assertTrue(Files.exists(graph), "the composition root moved; this guard must follow it")
        val code = Files.readAllLines(graph).filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") }

        assertTrue(
            code.any { it.contains("FileMemoryStorage") },
            "the guard is looking at a file that no longer builds the medium",
        )
        assertTrue(
            code.any { it.contains("EncryptingMemoryStorage") },
            "The composition root builds a durable memory medium without sealing it. A durable directory " +
                "in this app is encrypted at rest or it does not exist (ADR-040).",
        )
    }
}
