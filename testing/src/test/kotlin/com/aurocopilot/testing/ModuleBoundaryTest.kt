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
 *  3. The L4 halves (`:memory`, `:rag`) depend on `:domain` only and are Android/AI-framework
 *     free, and `:agent`'s project dependency set is exactly { :domain, :tooling, :memory,
 *     :rag } (Part 27 — `:agent` is the only module allowed to depend on BOTH L4 halves,
 *     and never on `:vehicle-integration`).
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
        val modules = listOf("domain", "tooling", "testing", "agent", "memory", "rag", "voice")
        val offenses = modules.flatMap { module ->
            offending(mainSources(module), Regex("""^\s*import\s+android\.car"""))
                .map { "$module: $it" }
        }
        if (offenses.isNotEmpty()) fail(
            "android.car may only be imported inside :vehicle-integration (the sole " +
                "AAOS-dependent module, ADR-010). Offenses:\n" + offenses.joinToString("\n"),
        )
    }

    /**
     * carStubs containment (Sprint 3; feasibility §13-14): the build-time-only android.car
     * stub source set may exist in exactly one place and be wired by exactly one module.
     *
     * Why this is the right level of check here: the COMPILE-level guarantee is structural —
     * the `carStubs` source set is created only in :vehicle-integration's build script, so
     * Gradle makes it impossible for another module to resolve it; and the stubs sit on
     * compileClasspath only, so they are never packaged into any module jar. What a plain
     * source scan adds is protection against someone copying stub classes into a module's
     * `src/main` tree or wiring `carStubs` into another module's build script — both of
     * which would silently erode the ADR-010 boundary this test suite exists to guard.
     */
    @Test
    fun `carStubs exist only in vehicle-integration and are wired by no other module (ADR-010, Sprint 3)`() {
        // 1. No module build script other than :vehicle-integration's may reference carStubs.
        val modules = listOf("domain", "tooling", "testing", "agent", "memory", "rag", "voice", "vehicle-integration")
        val buildScriptOffenses = modules.filter { it != "vehicle-integration" }
            .map { repoRoot.resolve(it).resolve("build.gradle.kts") }
            .filter { Files.exists(it) }
            .flatMap { script ->
                Files.readAllLines(script).withIndex()
                    .filter { (_, line) -> line.contains("carStubs") }
                    .map { (index, line) -> "${script.fileName}: ${index + 1}: ${line.trim()}" }
            }
        if (buildScriptOffenses.isNotEmpty()) fail(
            "The carStubs source set may only be wired inside :vehicle-integration's build " +
                "script (build-time-only android.car stubs, ADR-010). Offenses:\n" +
                buildScriptOffenses.joinToString("\n"),
        )

        // 2. No module's PRODUCTION sources may declare an `android.*` package — the only
        //    place such a package may exist is :vehicle-integration's carStubs source set.
        val stubPackageOffense = Regex("""^\s*package\s+android\.""")
        val packageOffenses = modules.flatMap { module ->
            val srcMain = repoRoot.resolve(module).resolve("src").resolve("main")
            if (!Files.isDirectory(srcMain)) return@flatMap emptyList<String>()
            Files.walk(srcMain).use { stream ->
                stream.filter { !it.isDirectory() && it.extension == "kt" }
                    .toList()
                    .flatMap { file ->
                        Files.readAllLines(file).withIndex()
                            .filter { (_, line) -> stubPackageOffense.containsMatchIn(line) }
                            .map { (index, _) ->
                                "${module}/src/main: ${file.fileName}: ${index + 1}: package android.*"
                            }
                    }
            }
        }
        if (packageOffenses.isNotEmpty()) fail(
            "android.* package declarations may exist ONLY in :vehicle-integration's " +
                "carStubs source set (src/carStubs), never in any module's production " +
                "sources (ADR-010). Offenses:\n" + packageOffenses.joinToString("\n"),
        )
    }

    /**
     * Sprint 4 (roadmap §22): :agent (L3) is Android-free and must never reach the vehicle
     * side directly — the vehicle is reached only through :domain's VehicleAdapter port
     * (Phase 0.2 Part 27: ":agent ... never depends on :vehicle-integration").
     */
    @Test
    fun `agent is Android-free and never imports vehicle-integration (Part 27, Sprint 4)`() {
        val agentSources = mainSources("agent")
        val offenses = offending(
            agentSources,
            Regex("""^\s*import\s+(android\.|androidx\.|com\.google\.android\.)"""),
        ) + offending(
            agentSources,
            Regex("""^\s*import\s+com\.aurocopilot\.vehicleintegration"""),
        )
        if (offenses.isNotEmpty()) fail(
            ":agent must stay Android-free and reach the vehicle only through :domain " +
                "ports (Phase 0.2 Part 27). Offenses:\n" + offenses.joinToString("\n"),
        )
    }

    /**
     * Sprint 5 (roadmap §23): :agent's PROJECT dependency set is { :domain, :tooling, :memory,
     * :rag } — Part 27 draws :agent → :tooling/:memory/:rag, and :memory/:rag joined the
     * classpath in Sprint 5 (:agent is the only module allowed to depend on BOTH L4 halves).
     * The import scan above catches source-level drift; this test catches the build-script edge
     * itself — e.g. an added `implementation(project(":vehicle-integration"))` — which would
     * otherwise only surface at review.
     */
    @Test
    fun `agent build script depends only on domain tooling memory and rag (Part 27, Sprint 5)`() {
        val script = repoRoot.resolve("agent").resolve("build.gradle.kts")
        if (!Files.exists(script)) fail("agent/build.gradle.kts is missing — the :agent module must exist")
        val declaredModuleDeps = Files.readAllLines(script).mapNotNull { line ->
            Regex("""project\("(:[\w-]+)"\)""").find(line)?.groupValues?.get(1)
        }.distinct()
        val allowed = setOf(":domain", ":tooling", ":memory", ":rag")
        val forbidden = declaredModuleDeps.filterNot { it in allowed }
        if (forbidden.isNotEmpty()) fail(
            ":agent's Gradle dependency set is pinned to $allowed (Phase 0.2 Part 27: L3 " +
                "reaches the vehicle only through :domain ports; the two L4 halves arrived in " +
                "Sprint 5; :vehicle-integration is never allowed). Forbidden declared project " +
                "dependencies: $forbidden",
        )
        if (declaredModuleDeps.isEmpty()) fail(
            "agent/build.gradle.kts declares no project dependencies — :agent must depend " +
                "on :domain, :tooling, :memory, and :rag (Part 27).",
        )
    }

    /**
     * Sprint 5 (roadmap §23): the L4 halves each declare :domain as their ONLY project
     * dependency (Phase 0.2 Part 27: ":rag / :memory — L4 → :domain only"). Catches a
     * sideways edge (e.g. :rag depending on :memory, or either reaching into :tooling)
     * that would let the L4 knowledge/memory split collapse into one undifferentiated store.
     */
    @Test
    fun `memory and rag build scripts depend only on domain (Part 27, Sprint 5)`() {
        for (module in listOf("memory", "rag")) {
            val script = repoRoot.resolve(module).resolve("build.gradle.kts")
            if (!Files.exists(script)) fail("$module/build.gradle.kts is missing — the :$module module must exist")
            val declaredModuleDeps = Files.readAllLines(script).mapNotNull { line ->
                Regex("""project\("(:[\w-]+)"\)""").find(line)?.groupValues?.get(1)
            }.distinct()
            val forbidden = declaredModuleDeps.filterNot { it == ":domain" }
            if (forbidden.isNotEmpty()) fail(
                ":$module's Gradle dependency set is pinned to { :domain } (Phase 0.2 Part 27: " +
                    "L4 depends on :domain only — memory is NOT RAG and the two halves stay " +
                    "separate; both are wired together only in :agent). Forbidden declared " +
                    "project dependencies: $forbidden",
            )
        }
    }

    /**
     * Sprint 5 (roadmap §23): :memory and :rag production sources are pure Kotlin — no
     * Android and no AI-framework (LangGraph) imports, mirroring the :domain guard. L4's
     * local stores/indices are their own code (Phase 0.4 §17/§27); a vector or graph
     * framework sneaking in here would be a silent dependency-direction erosion.
     */
    @Test
    fun `memory and rag are pure Kotlin with no AI-framework imports (Part 27, Sprint 5)`() {
        val offenses = listOf("memory", "rag").flatMap { module ->
            offending(
                mainSources(module),
                Regex("""^\s*import\s+(android\.|androidx\.|com\.google\.android\.)"""),
            ) + offending(
                mainSources(module),
                Regex("""(?i)^\s*import\s+.*\b(langgraph|langchain)\b"""),
            )
        }
        if (offenses.isNotEmpty()) fail(
            ":memory and :rag must stay pure Kotlin (no Android, no LangGraph/LangChain imports) " +
                "— the dependency direction is frozen (Phase 0.2 Part 27, Sprint 5). Offenses:\n" +
                offenses.joinToString("\n"),
        )
    }

    /**
     * Sprint 6 (roadmap §24, ADR-020): :voice (L2) declares :agent as its ONLY project
     * dependency (Phase 0.2 Part 27: ":voice — L2, depends on :agent's turn API only").
     * `:agent` api-exposes :domain/:tooling/:memory/:rag, so the compile classpath reaches
     * :domain's Language enum and spec §12's Flow type without any direct edge. Catches a
     * sideways edge (e.g. :voice reaching for :rag, :tooling, or :memory directly) or — far
     * worse — :voice touching :vehicle-integration, which would give the Voice layer a path
     * to vehicle execution that Phase 0.3 §2.1 explicitly forbids ("The Voice layer never
     * directly invokes vehicle tools").
     */
    @Test
    fun `voice build script depends only on agent (Part 27, Sprint 6)`() {
        val script = repoRoot.resolve("voice").resolve("build.gradle.kts")
        if (!Files.exists(script)) fail("voice/build.gradle.kts is missing — the :voice module must exist")
        val declaredModuleDeps = Files.readAllLines(script).mapNotNull { line ->
            Regex("""project\("(:[\w-]+)"\)""").find(line)?.groupValues?.get(1)
        }.distinct()
        val allowed = setOf(":agent")
        val forbidden = declaredModuleDeps.filterNot { it in allowed }
        if (forbidden.isNotEmpty()) fail(
            ":voice's Gradle dependency set is pinned to $allowed (Phase 0.2 Part 27: L2 " +
                "depends on :agent's turn API only — ADR-020 D1/D2; the Voice layer never " +
                "touches vehicle execution). Forbidden declared project dependencies: $forbidden",
        )
        if (declaredModuleDeps.isEmpty()) fail(
            "voice/build.gradle.kts declares no project dependencies — :voice must depend " +
                "on :agent's turn API (Part 27, ADR-020).",
        )
    }

    /**
     * Sprint 6 (roadmap §24): :voice production sources are pure Kotlin — no Android, no
     * AI-framework (LangGraph) imports, and no :vehicle-integration import (mirroring the
     * :agent guard; ADR-020). Engine bindings (sherpa-onnx-class ASR/TTS/VAD) sit behind the
     * provider ports and are chosen by benchmark later — they must never land here as a
     * hardcoded dependency or an android.media import ahead of the app/UI phase.
     */
    @Test
    fun `voice is pure Kotlin and never imports vehicle-integration (Part 27, Sprint 6)`() {
        val voiceSources = mainSources("voice")
        val offenses = offending(
            voiceSources,
            Regex("""^\s*import\s+(android\.|androidx\.|com\.google\.android\.)"""),
        ) + offending(
            voiceSources,
            Regex("""(?i)^\s*import\s+.*\b(langgraph|langchain)\b"""),
        ) + offending(
            voiceSources,
            Regex("""^\s*import\s+com\.aurocopilot\.vehicleintegration"""),
        )
        if (offenses.isNotEmpty()) fail(
            ":voice must stay pure Kotlin, Android-free, and must never import " +
                ":vehicle-integration (Phase 0.2 Part 27 / Phase 0.3 §2.1: the Voice layer " +
                "never invokes vehicle tools). Offenses:\n" + offenses.joinToString("\n"),
        )
    }

    /**
     * ADR-019 D3 pinned test-classpath edges ONLY between :tooling and :vehicle-integration;
     * :agent's test classpath gets none — its L3 fixtures (e.g. FakeVehicleAdapter) are
     * declared inside :agent's own test sources, never imported from the vehicle module.
     * This keeps the Part 26 "Agent Tests" rung physically independent of :vehicle-integration.
     */
    @Test
    fun `agent test sources never import vehicle-integration (ADR-019 D3 - no test edge for agent)`() {
        val srcTest = repoRoot.resolve("agent").resolve("src").resolve("test")
        if (!Files.isDirectory(srcTest)) return
        val offenses = Files.walk(srcTest).use { stream ->
            stream.filter { !it.isDirectory() && it.extension == "kt" }
                .toList()
                .flatMap { file ->
                    Files.readAllLines(file).withIndex()
                        .filter { (_, line) -> line.contains("import com.aurocopilot.vehicleintegration") }
                        .map { (index, _) -> "${file.fileName}: ${index + 1}" }
                }
        }
        if (offenses.isNotEmpty()) fail(
            ":agent's TEST classpath must not depend on :vehicle-integration (ADR-019 D3 " +
                "pins test edges to :tooling/:vehicle-integration only; :agent tests declare " +
                "their own fixtures). Offenses:\n" + offenses.joinToString("\n"),
        )
    }
}
