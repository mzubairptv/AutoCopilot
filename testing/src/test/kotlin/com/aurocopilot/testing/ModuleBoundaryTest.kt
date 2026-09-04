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
 * Mechanically checkable module dependency direction (Phase 0.2 Part 26 / Part 27, roadmap
 * §16 / §20):
 *
 *  1. `:domain` has ZERO Android dependency and no AI-framework (LangGraph) import — it is
 *     the pure-Kotlin bottom of the dependency graph.
 *  2. `android.car` may only ever be imported inside `:vehicle-integration` — the sole
 *     AAOS-dependent module (ADR-010).
 *
 * This is the Part 26 "build-time check" in test form: it walks the production source trees
 * on every `gradlew test` run and fails with the offending file/import list if a boundary
 * erodes. It intentionally scans `src/main` only — the `:tooling` integration tests use the
 * mock vehicle via the TEST classpath, which does not violate the dependency direction.
 */
class ModuleBoundaryTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent
        }
        dir ?: fail("Could not locate the repository root (no settings.gradle.kts above the working directory)")
    }

    /** All production .kt files under `module/src/main`, relative to the repo root. */
    private fun mainSources(module: String): List<Path> {
        val srcMain = repoRoot.resolve(module).resolve("src").resolve("main")
        if (!Files.isDirectory(srcMain)) return emptyList()
        Files.walk(srcMain).use { stream ->
            return stream.filter { !it.isDirectory() && it.extension == "kt" }
                .toList()
                .map { it.relativeTo(repoRoot) }
        }
    }

    private fun offending(files: List<Path>, regex: Regex): List<String> =
        files.flatMap { file ->
            Files.readAllLines(repoRoot.resolve(file)).mapIndexedNotNull { index, line ->
                if (regex.containsMatchIn(line)) "$file:${index + 1}: ${line.trim()}" else null
            }
        }

    @Test
    fun `domain has zero Android and zero AI-framework imports (Part 27, ADR-010)`() {
        val domainSources = mainSources("domain")
        val offenses = offending(
            domainSources,
            Regex("""^\s*import\s+(android\.|androidx\.|com\.google\.android\.)"""),
        ) + offending(
            domainSources,
            Regex("""(?i)^\s*import\s+.*\b(langgraph|langchain)\b"""),
        )
        if (offenses.isNotEmpty()) fail(
            ":domain must stay pure Kotlin (no Android, no LangGraph/LangChain imports) — " +
                "the dependency direction is frozen (Phase 0.2 Part 27). Offenses:\n" +
                offenses.joinToString("\n"),
        )
    }

    @Test
    fun `nothing outside vehicle-integration imports android-car (ADR-010)`() {
        val modules = listOf("domain", "tooling", "testing")
        val offenses = modules.flatMap { module ->
            offending(mainSources(module), Regex("""^\s*import\s+android\.car"""))
                .map { "$module: $it" }
        }
        if (offenses.isNotEmpty()) fail(
            "android.car may only be imported inside :vehicle-integration (the sole " +
                "AAOS-dependent module, ADR-010). Offenses:\n" + offenses.joinToString("\n"),
        )
    }
}
