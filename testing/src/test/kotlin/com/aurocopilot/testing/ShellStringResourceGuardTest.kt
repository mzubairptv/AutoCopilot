package com.aurocopilot.testing

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.relativeTo
import kotlin.test.Test
import kotlin.test.fail

/**
 * P2 (ADR-049): the shell's strings are RESOURCES, and that is asserted rather than reviewed.
 *
 * ## Why a guard and not a review
 *
 * The gap this rung closes was invisible to the compiler and to every existing test: `:aaos-shell`
 * had no `res/` directory at all, so every driver-facing string was a Kotlin literal. Nothing was
 * broken — the surface rendered exactly the English it was written with — which is precisely why
 * it survived: a hardcoded string is only a defect once the product claims to be bilingual, and by
 * then the "did we get them all?" question has no mechanical answer.
 *
 * Review cannot answer it either, at this size and over time. A new `Text("…")` added next sprint
 * would compile, pass, render English under Urdu chrome, and be found only by a person reading the
 * file in the right language. So the answer is a guard with the same shape as
 * [SlmEngineBoundaryTest]: scan the shell's production sources and fail on the pattern.
 *
 * ## What this proves, and what it does not
 *
 * It proves: (1) no Compose text or accessibility sink in `:aaos-shell`'s production sources
 * renders a string literal; (2) the two locales declare exactly the same keys, so a string added
 * in one and forgotten in the other is a failure rather than a silent English fallback; (3) no
 * declared string is dead, so the extraction cannot leave half-migrated residue behind.
 *
 * It does NOT prove that every string a human reads came from `res/`. A literal handed to a sink
 * this scan does not know about would escape it. That residual is real and is stated here rather
 * than papered over: the scan covers the sinks this surface actually uses, and a new sink is a
 * reason to extend [BANNED_SINKS], not a reason to trust the guard less.
 */
class ShellStringResourceGuardTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent
        }
        dir ?: fail("Could not locate the repository root (no settings.gradle.kts above the working directory)")
    }

    private val shellMain: Path get() = repoRoot.resolve("aaos-shell").resolve("src").resolve("main")

    private fun shellMainFiles(extension: String): List<Path> {
        if (!Files.isDirectory(shellMain)) return emptyList()
        Files.walk(shellMain).use { stream ->
            return stream.filter { !it.isDirectory() && it.extension == extension }
                .toList()
                .map { it.relativeTo(repoRoot) }
        }
    }

    /**
     * The sinks that put a string in front of the driver. Each is matched as
     * `<sink>(` or `<sink> =` followed by a string literal, allowing whitespace and newlines
     * between — a literal on its own line is still a literal.
     */
    private fun bannedSinkPattern(sink: String): Regex =
        Regex("""\b$sink\s*[(=]\s*"""")

    private val bannedSinks = listOf("Text", "contentDescription", "stateDescription", "label")

    /**
     * 1. No Compose text or accessibility sink renders a hardcoded literal.
     */
    @Test
    fun `no shell surface renders a hardcoded string literal (ADR-049)`() {
        val offenses = shellMainFiles("kt").flatMap { file ->
            val source = Files.readString(repoRoot.resolve(file))
            bannedSinks.flatMap { sink ->
                bannedSinkPattern(sink).findAll(source).map { match ->
                    val line = source.substring(0, match.range.first).count { it == '\n' } + 1
                    "$file:$line: ${match.value.trim()}"
                }.toList()
            }
        }
        if (offenses.isNotEmpty()) fail(
            "Every driver-facing string in :aaos-shell must resolve from res/ (ADR-049). A " +
                "literal here renders English under Urdu chrome and is invisible to the " +
                "compiler. Offenses:\n" + offenses.joinToString("\n"),
        )
    }

    /**
     * 2. The two locales are key-complete with respect to each other.
     *
     * The failure this catches is the quiet one: a string added to `values/` and not to
     * `values-ur/` does not error — Android falls back to the default locale — so a Urdu surface
     * silently shows one English label, and the only witness is a reader of Urdu.
     */
    @Test
    fun `the english and urdu string sets are identical (ADR-049)`() {
        val english = declaredStringNames("values")
        val urdu = declaredStringNames("values-ur")

        if (english.isEmpty()) fail("aaos-shell declares no strings at all — the extraction did not happen")
        val missingInUrdu = (english - urdu).sorted()
        val missingInEnglish = (urdu - english).sorted()
        if (missingInUrdu.isNotEmpty() || missingInEnglish.isNotEmpty()) fail(
            "res/values/strings.xml and res/values-ur/strings.xml must declare the same keys " +
                "(ADR-049).\n  only in values/: ${missingInUrdu}\n  only in values-ur/: $missingInEnglish",
        )
    }

    /**
     * 3. No declared string is dead.
     *
     * A string declared and never referenced is the residue of a half-finished extraction — the
     * text was moved out of Kotlin and nothing was moved in to read it. The reference may be from
     * Kotlin (`R.string.x`) or from the manifest (`@string/x`), so both are searched.
     */
    @Test
    fun `every declared string is referenced somewhere in the shell (ADR-049)`() {
        val referenced = shellMainFiles("kt").joinToString("\n") {
            Files.readString(repoRoot.resolve(it))
        } + shellMainFiles("xml").joinToString("\n") {
            Files.readString(repoRoot.resolve(it))
        }

        val dead = declaredStringNames("values").filter { name ->
            !referenced.contains("R.string.$name") && !referenced.contains("@string/$name")
        }.sorted()

        if (dead.isNotEmpty()) fail(
            "These strings are declared but never read — residue of an incomplete extraction " +
                "(ADR-049), or a name that drifted: $dead",
        )
    }

    /** The `name` attributes declared by one locale's `strings.xml`. */
    private fun declaredStringNames(localeDir: String): Set<String> {
        val file = shellMain.resolve("res").resolve(localeDir).resolve("strings.xml")
        if (!Files.exists(file)) return emptySet()
        return Regex("""<string\s+name="([^"]+)"""")
            .findAll(Files.readString(file))
            .map { it.groupValues[1] }
            .toSet()
    }
}
