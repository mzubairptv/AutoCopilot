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
 *  5. **The build-time-only stub source sets stay build-time-only.** `:vehicle-integration`'s
 *     `carStubs` and `:app`'s `mediaStubs` carry classes in the `android.*` namespace, so if either
 *     is ever attached to a runtime-bearing configuration it is PACKAGED and the artifact then
 *     ships a stub that shadows the platform's own class on a device. Every source scan in this
 *     file passes while that happens — the regression is visible only in a build script, which is
 *     why [ModuleBoundaryTest]'s carStubs guard and the `mediaStubs` guard below read one.
 *
 * Comment lines are skipped: a KDoc reference to the placeholder (e.g. "this replaces
 * [PlaintextPlaceholderEncryptionProvider]") is documentation, not a binding, and forbidding it
 * would push the reason for the design out of the code that depends on it. The build-script guard
 * below strips comments for the same reason — `mediaStubs` is named in prose there precisely to
 * explain why it is NOT on a runtime configuration.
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

    /**
     * The `android.media` stubs stay on a COMPILE classpath (rung 25, ADR-041).
     *
     * `AndroidAudioStubBoundaryTest` owns this property and states it plainly: *"the entire safety
     * of that mechanism is one property: the stubs are on a COMPILE classpath and on nothing
     * else."* Its first half forbids DECLARING an `android.*` class in a production source set, and
     * it says why that is the narrower of the two checks. **Its second half — the one that reads
     * `app/build.gradle.kts` — is the only assertion of the runtime half, and it fires only on the
     * literal token `mediaStubs`.**
     *
     * That leaves the hole this test closes. A stub attached under a name the token scan cannot see
     * — `val stubs = sourceSets.create("mediaStubs")` consumed as
     * `implementation(stubs.output)` — is still an `implementation` on the MAIN source set, so the
     * stubs are packaged while every existing check passes. The guard below therefore asserts the
     * property both halves were reaching for, directly and positively: **the stubs source set is
     * attached to the main COMPILE classpath, and to no runtime-bearing configuration at all.**
     *
     * Written as a violation check rather than as a second copy of the token scan, because the two
     * failure modes are not the same shape: a build script may legitimately mention `mediaStubs`
     * anywhere (its declaration, its `java.srcDirs`, this very explanation); what it may never do is
     * hand that output to a configuration that ends up in the artifact. `compileOnly` is grouped
     * with the runtime-bearing names on purpose — it is compile-scoped, and a comment above this
     * script nearly chose it for the stubs; `implementation` is the spelling actually in use, and
     * pinned the exact configuration is what makes a change to it a visible edit rather than a
     * passing test.
     *
     * **Verified by injecting the regression, and a Gradle caveat that came out of doing so.** With
     * `implementation(mediaStubs.output)` in the script this test FAILS as intended. But a build
     * script is not a declared input of this module's `test` task, so an edit to `app/build.gradle.kts`
     * alone leaves `:testing:test` UP-TO-DATE and the guard silently does not re-run — the first
     * mutation probe here reported a false pass for exactly that reason. `--rerun-tasks` (or any
     * change to this test's own sources) is what makes it run. This is inherent to reading another
     * module's file from a JVM test, and it is the same reason `ModuleBoundaryTest`'s source scans
     * only bite on a real build; it is recorded rather than papered over, because "the guard exists"
     * and "the guard ran" are different claims and only the second one protects anything.
     */
    @Test
    fun `the media stubs are attached to the main compile classpath and to nothing else (ADR-041)`() {
        val script = repoRoot.resolve("app/build.gradle.kts")
        assertTrue(Files.exists(script), "app/build.gradle.kts is missing — the audio binding's home must exist")

        val lines = Files.readAllLines(script)
        val code = lines.map { it.substringBefore("//").trim() }

        assertTrue(
            code.any { Regex("""sourceSets\.create\(\s*"mediaStubs"\s*\)""").containsMatchIn(it) },
            "The guard is looking at a build script that no longer declares the `mediaStubs` source " +
                "set. If the audio binding moved, this guard must follow it (ADR-041).",
        )

        // The four Gradle DSL configurations that end up in the artifact, plus `compileOnly`
        // (compile-scoped, never packaged — the stub mechanism's rule is compile *classpath only*,
        // and `compileOnly` is not the main compile classpath). A mention in a comment was already
        // stripped above.
        val runtimeAttachments = code.withIndex()
            .filter { (_, line) ->
                Regex("""\b(implementation|api|runtimeOnly|compileOnly|testImplementation|testRuntimeOnly)\s*\(\s*[^)]*mediaStubs""")
                    .containsMatchIn(line)
            }
            .map { (index, line) -> "app/build.gradle.kts:${index + 1}: $line" }

        assertTrue(
            runtimeAttachments.isEmpty(),
            "The `mediaStubs` source set carries classes in the `android.*` namespace. Attached to any " +
                "runtime-bearing configuration its output is PACKAGED, and on a device the stub then " +
                "shadows the platform's own android.media class — a failure that surfaces at runtime, " +
                "in a car, from a method whose body says the real platform class is not on this " +
                "classpath. It belongs on the main COMPILE classpath only (ADR-041). Offenses:\n" +
                runtimeAttachments.joinToString("\n"),
        )

        assertTrue(
            code.any { Regex("""compileClasspath\s*\+=\s*mediaStubs\.output""").containsMatchIn(it) },
            "The media stubs are no longer attached to the main COMPILE classpath, so the audio " +
                "binding should not compile at all. Either the binding was removed (and this guard " +
                "should go with it) or the attachment was renamed — and a renamed runtime attachment " +
                "is exactly what the check above cannot see by token alone (ADR-041).",
        )
    }
}
