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
 *     AAOS-dependent module (ADR-010). The scan covers `:aaos-shell` too (Sprint 16): the
 *     Android entry module holds no android.car dependency, so the guard must be able to
 *     prove it rather than assume it.
 *  3. The L4 halves (`:memory`, `:rag`) depend on `:domain` only and are Android/AI-framework
 *      free, and `:agent`'s project dependency set is exactly { :domain, :tooling, :safety,
 *      :memory, :rag } (Part 27 + ADR-021 D3 — `:agent` is the only module allowed to depend
 *      on BOTH L4 halves, and never on `:vehicle-integration`).
 *  4. `:safety` (L6, Sprint 8 / ADR-021) depends on `:domain` only; `:tooling` depends on
 *      { :domain, :safety }; both are pure Kotlin and never touch `:vehicle-integration`.
 *  5. The core runtime is OFFLINE by construction (Phase 0.7 §11): no network-client imports
 *      in any core module's production sources, and no network-capable library declared in
 *      their build scripts. `:voice` additionally never imports IO/persistence sinks — raw
 *      audio stays transient (Phase 0.5 §19).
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
        // Sprint 16 (ADR-029): `aaos-shell` is the Android entry module and is the module
        // MOST tempted to reach for android.car directly — it was omitted from this list
        // when the module landed, so an `import android.car.*` there would have compiled
        // and passed the gate. It is scanned here (and holds no android.car dependency at
        // all: the CarService binding goes through `:vehicle-integration`'s factory, which
        // returns the :domain VehicleAdapter port).
        val modules = listOf(
            "domain", "tooling", "testing", "agent", "memory", "rag", "voice", "safety",
            "aaos-shell", "domain-analytics", "agent-analytics", "ui-analytics",
            "vehicle-integration-analytics",
        )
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
        val modules = listOf(
            "domain", "tooling", "testing", "agent", "memory", "rag", "voice", "safety",
            "vehicle-integration", "aaos-shell", "domain-analytics", "agent-analytics",
            "ui-analytics", "vehicle-integration-analytics",
        )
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
     * Sprint 5 (roadmap §23) + Sprint 8 (roadmap §26, ADR-021 D3): :agent's PROJECT
     * dependency set is { :domain, :tooling, :safety, :memory, :rag } — Part 27 draws
     * :agent → :tooling/:memory/:rag; :memory/:rag joined in Sprint 5 (:agent is the only
     * module allowed to depend on BOTH L4 halves); :safety joined in Sprint 8 (the §23
     * emitters at the L3 decode/model/graph boundaries, ADR-021 D2). The import scan above
     * catches source-level drift; this test catches the build-script edge itself — e.g. an
     * added `implementation(project(":vehicle-integration"))` — which would otherwise only
     * surface at review.
     */
    @Test
    fun `agent build script depends only on domain tooling safety memory and rag (Part 27, Sprint 5 and 8)`() {
        val script = repoRoot.resolve("agent").resolve("build.gradle.kts")
        if (!Files.exists(script)) fail("agent/build.gradle.kts is missing — the :agent module must exist")
        val declaredModuleDeps = Files.readAllLines(script).mapNotNull { line ->
            Regex("""project\("(:[\w-]+)"\)""").find(line)?.groupValues?.get(1)
        }.distinct()
        val allowed = setOf(":domain", ":tooling", ":safety", ":memory", ":rag")
        val forbidden = declaredModuleDeps.filterNot { it in allowed }
        if (forbidden.isNotEmpty()) fail(
            ":agent's Gradle dependency set is pinned to $allowed (Phase 0.2 Part 27: L3 " +
                "reaches the vehicle only through :domain ports; the two L4 halves arrived in " +
                "Sprint 5; :safety arrived in Sprint 8 per ADR-021 D2/D3; :vehicle-integration " +
                "is never allowed). Forbidden declared project dependencies: $forbidden",
        )
        if (declaredModuleDeps.isEmpty()) fail(
            "agent/build.gradle.kts declares no project dependencies — :agent must depend " +
                "on :domain, :tooling, :safety, :memory, and :rag (Part 27, ADR-021).",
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
     * Every dependency declaration in one module's build script, as `scope to reference-as-written`.
     *
     * Scans the file TEXT with `(?m)^[ \t]*` rather than line by line, so a declaration wrapped
     * across lines is still seen — a line-based scan is exactly how a dependency hides from a
     * guard, and a guard that can be evaded by reformatting is worse than none. A commented-out
     * declaration cannot match, because `//` is not leading whitespace.
     */
    private fun declaredDependencyRefs(module: String): List<Pair<String, String>> {
        val script = repoRoot.resolve(module).resolve("build.gradle.kts")
        if (!Files.exists(script)) fail("$module/build.gradle.kts is missing — the module must exist")
        val regex = Regex(
            """(?m)^[ \t]*(api|implementation|compileOnly|runtimeOnly|testImplementation|testCompileOnly|testRuntimeOnly|androidTestImplementation)[ \t]*\([ \t\r\n]*(project\("[^"]+"\)|libs\.[\w.]+)""",
        )
        return regex.findAll(Files.readString(script))
            .map { it.groupValues[1] to it.groupValues[2] }
            .toList()
    }

    /**
     * Rung 29 (ADR-065 D8): the L4 halves' **declared** dependency sets are pinned, not just their
     * imports.
     *
     * Why this exists: the purity guard above matches import NAMES and never reads the build script
     * — so when `:rag` gained `kotlinx-serialization-json` for the OKF codec, **no guard saw it**,
     * while that guard's own KDoc claims it stops "a silent dependency-direction erosion". An
     * addition riding in unobserved is the failure this closes: it must now be a deliberate edit to
     * an allow-list, which is the difference between a decision and a side effect of a diff.
     *
     * The rules it enforces (Phase 0.2 Part 27):
     *  - `:memory` and `:rag` declare **exactly** `project(":domain")` — L4 is `:domain` plus
     *    nothing, so a sideways edge to another module fails here even if it never shows up as an
     *    import.
     *  - test scope names `libs.kotlin.test` and nothing else (a test-scope framework is how a
     *    production-looking dependency usually sneaks in).
     *  - production scope names only the allow-list below. `kotlinx.*` is the sanctioned pure-Kotlin
     *    family (Part 27); `:rag` names its JSON runtime because the OKF codec is a real
     *    serialization concern, and `:memory` names no library at all.
     */
    @Test
    fun `the L4 halves declare only Part 27's dependencies, not just Part 27's imports (ADR-065 D8)`() {
        val allowedProductionLibraries = mapOf(
            "memory" to emptySet<String>(),
            "rag" to setOf("libs.kotlinx.serialization.json"),
        )
        val problems = mutableListOf<String>()

        for ((module, allowed) in allowedProductionLibraries) {
            val declared = declaredDependencyRefs(module)
            if (declared.isEmpty()) problems += "$module: the build script declares no dependencies at all"

            val projectEdges = declared.mapNotNull { (_, ref) ->
                Regex("""^project\("(:[\w-]+)"\)$""").find(ref)?.groupValues?.get(1)
            }.toSet()
            if (projectEdges != setOf(":domain")) {
                problems += "$module: project edges are $projectEdges, expected exactly [:domain] (Part 27)"
            }

            declared.forEach { (scope, ref) ->
                if (ref.startsWith("project(")) return@forEach
                val problem = when {
                    scope.startsWith("test") && ref != "libs.kotlin.test" ->
                        "$module: test scope names $ref — only libs.kotlin.test is allowed"

                    !scope.startsWith("test") && ref !in allowed ->
                        "$module: production scope names $ref — allowed: " +
                            "${allowed.ifEmpty { "(nothing)" }}"

                    else -> null
                }
                if (problem != null) problems += problem
            }
        }

        if (problems.isNotEmpty()) fail(
            "The L4 halves' declared dependency sets moved (Phase 0.2 Part 27 / ADR-065 D8). " +
                "A new dependency is a DECISION, so it belongs in this guard's allow-list with its " +
                "reason — not in a diff that no check reads:\n" + problems.joinToString("\n"),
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
     * Sprint 8 (roadmap §26, ADR-021 D1/D3): :safety's PROJECT dependency set is { :domain }
     * (Phase 0.2 Part 27's frozen module map) and its production sources are pure Kotlin — no
     * Android, no AI-framework, no :vehicle-integration. This is the frozen L6 boundary; the
     * audit/privacy machinery must never reach upward or sideways.
     */
    @Test
    fun `safety build script depends only on domain and sources are pure Kotlin (Part 27, Sprint 8)`() {
        val script = repoRoot.resolve("safety").resolve("build.gradle.kts")
        if (!Files.exists(script)) fail("safety/build.gradle.kts is missing — the :safety module must exist (ADR-021)")
        val declaredModuleDeps = Files.readAllLines(script).mapNotNull { line ->
            Regex("""project\("(:[\w-]+)"\)""").find(line)?.groupValues?.get(1)
        }.distinct()
        val forbidden = declaredModuleDeps.filterNot { it == ":domain" }
        if (forbidden.isNotEmpty()) fail(
            ":safety's Gradle dependency set is pinned to { :domain } (Phase 0.2 Part 27: L6 " +
                "— the frozen module map ADR-021 built; :safety is the audit/privacy home and " +
                "must stay below everything it audits). Forbidden declared project dependencies: $forbidden",
        )
        if (declaredModuleDeps.isEmpty()) fail(
            "safety/build.gradle.kts declares no project dependencies — :safety must depend on :domain (Part 27).",
        )

        val offenses = offending(
            mainSources("safety"),
            Regex("""^\s*import\s+(android\.|androidx\.|com\.google\.android\.)"""),
        ) + offending(
            mainSources("safety"),
            Regex("""(?i)^\s*import\s+.*\b(langgraph|langchain)\b"""),
        ) + offending(
            mainSources("safety"),
            Regex("""^\s*import\s+com\.aurocopilot\.vehicleintegration"""),
        )
        if (offenses.isNotEmpty()) fail(
            ":safety must stay pure Kotlin, Android-free, and never import :vehicle-integration " +
                "(Phase 0.2 Part 27, ADR-021). Offenses:\n" + offenses.joinToString("\n"),
        )
    }

    /**
     * Sprint 8 (roadmap §26, ADR-021 D3): :tooling's PROJECT dependency set is
     * { :domain, :safety } — CommandLifecycleTracker gained the §23 audit sink at the gate
     * (ADR-021 D2), which makes :safety a legal consumer edge for the tooling layer. Nothing
     * else: no :memory/:rag/:agent/:vehicle-integration.
     */
    @Test
    fun `tooling build script depends only on domain and safety (Part 27, Sprint 8)`() {
        val script = repoRoot.resolve("tooling").resolve("build.gradle.kts")
        if (!Files.exists(script)) fail("tooling/build.gradle.kts is missing — the :tooling module must exist")
        // PRODUCTION dependencies only: the pinned TEST-only edge to :vehicle-integration
        // (ADR-019 D3) is legal and must not be counted — scan lines outside testImplementation.
        val declaredModuleDeps = Files.readAllLines(script)
            .filterNot { it.trimStart().startsWith("testImplementation") }
            .mapNotNull { line ->
                Regex("""project\("(:[\w-]+)"\)""").find(line)?.groupValues?.get(1)
            }.distinct()
        val allowed = setOf(":domain", ":safety")
        val forbidden = declaredModuleDeps.filterNot { it in allowed }
        if (forbidden.isNotEmpty()) fail(
            ":tooling's Gradle dependency set is pinned to $allowed (Phase 0.2 Part 27, ADR-021 " +
                "D2/D3: the deterministic gates may consume :safety's audit port; nothing else). " +
                "Forbidden declared project dependencies: $forbidden",
        )
    }

    /**
     * Sprint 8 (roadmap §26; Phase 0.7 §11 Offline Audit; Phase 0 Refinement §452): the core
     * runtime is OFFLINE by construction — freeze §13: "Network use is non-load-bearing and
     * limited to optional update mechanisms." No core module's production sources may import a
     * network client (java.net, java.net.http, okhttp, retrofit, ktor-client), and no core
     * build script may declare a network-capable library. Phase 0 Refinement §452 calls for
     * exactly this lint: "flag any HTTP/socket call appearing in Layer 1 or Layer 2 code paths
     * — catch an accidentally-added analytics SDK or a library that silently phones home."
     */
    @Test
    fun `core modules are offline - no network imports and no network libraries (Phase 07 section 11, Sprint 8)`() {
        val coreModules = listOf(
            "domain", "safety", "tooling", "testing", "agent", "memory", "rag", "voice",
            "domain-analytics", "agent-analytics", "ui-analytics", "vehicle-integration-analytics",
        )
        val sourceOffenses = coreModules.flatMap { module ->
            offending(
                mainSources(module),
                Regex("""(?i)^\s*import\s+(java\.net|okhttp|retrofit2|io\.ktor\.client|org\.apache\.http|com\.squareup\.okhttp)"""),
            ).map { "$module: $it" }
        }
        if (sourceOffenses.isNotEmpty()) fail(
            "The core runtime is OFFLINE by construction (Phase 0.7 §11 / freeze §13): a network " +
                "client import appeared in a core module. Offenses:\n" + sourceOffenses.joinToString("\n"),
        )

        val buildScriptOffenses = coreModules.map { repoRoot.resolve(it).resolve("build.gradle.kts") }
            .filter { Files.exists(it) }
            .flatMap { script ->
                Files.readAllLines(script).withIndex()
                    .filter { (_, line) -> Regex("(?i)\\b(okhttp|retrofit|ktor-client|httpclient)\\b").containsMatchIn(line) }
                    .map { (index, line) -> "${script.fileName}: ${index + 1}: ${line.trim()}" }
            }
        if (buildScriptOffenses.isNotEmpty()) fail(
            "A network-capable library is declared in a core module's build script — the core " +
                "runtime must stay offline (Phase 0.7 §11). Offenses:\n" + buildScriptOffenses.joinToString("\n"),
        )
    }

    /**
     * Sprint 8 (roadmap §26; Phase 0.5 §19 Raw Audio Policy): raw audio is transient and its
     * persistence is OFF by default. `:voice` may hold audio only in per-session memory, so its
     * production sources must never import IO/persistence sinks (java.io / java.nio). A future
     * diagnostic-recording feature requires explicit user control + visible status + bounded
     * retention + a deletion path (§19) and belongs behind a seam, not here.
     */
    @Test
    fun `voice never imports IO or persistence sinks - raw audio stays transient (Phase 05 section 19, Sprint 8)`() {
        val offenses = offending(
            mainSources("voice"),
            Regex("""^\s*import\s+java\.(io|nio)\."""),
        )
        if (offenses.isNotEmpty()) fail(
            ":voice must never import IO/persistence sinks (java.io / java.nio) — Phase 0.5 §19: " +
                "raw audio is transient, persistence OFF by default. Offenses:\n" +
                offenses.joinToString("\n"),
        )
    }

    /**
     * Sprint 16 close-out (ADR-029 D3 amendment; ADR-010 / Phase 0.2 Part 27): the Android
     * entry module `:aaos-shell` must hold NO android.car classpath entry.
     *
     * Why a build-script assertion is required rather than relying on the import scan above:
     * the exact regression this guards against — re-adding
     * `compileOnly(files("libs/android.car.jar"))` to `aaos-shell/build.gradle.kts` —
     * introduces neither an `import android.car` nor the literal string "carStubs", so both
     * existing scans would pass while the module silently regained an android.car dependency.
     * The boundary was violated this way once already (found in the Sprint 16 guardian audit);
     * this test is what makes the fix enforceable instead of merely documented.
     *
     * Comment lines are stripped before matching, so the explanatory `//` comments that
     * record WHY there is no dependency do not trip the check.
     */
    @Test
    fun `aaos-shell declares no android-car classpath entry (ADR-029 D3 amendment, ADR-010)`() {
        val script = repoRoot.resolve("aaos-shell").resolve("build.gradle.kts")
        if (!Files.exists(script)) return
        val offenses = Files.readAllLines(script).withIndex()
            .filter { (_, line) ->
                val code = line.substringBefore("//")
                code.contains("android.car") || code.contains("androidCar")
            }
            .map { (index, line) -> "${script.fileName}: ${index + 1}: ${line.trim()}" }
        if (offenses.isNotEmpty()) fail(
            ":aaos-shell must not declare an android.car classpath entry — " +
                ":vehicle-integration is the ONLY module allowed to depend on android.car " +
                "(Phase 0.2 Part 27, ADR-010, freeze principle 8). The shell binds the " +
                "CarService rung through :vehicle-integration's factory, which returns the " +
                ":domain VehicleAdapter port, so no android.car type is ever needed here " +
                "(ADR-029 D3 amendment). Offenses:\n" + offenses.joinToString("\n"),
        )
    }

    /**
     * Post-Sprint-27 analytics rung (ADR-070 ACR-A/ACR-E pathway): the four analytics
     * modules declare exactly the project edges their layering allows.
     *
     * Why a declared-edge guard rather than only the import scans: these modules were added
     * after the frozen module map, so without a pin their dependency sets are whatever a
     * diff happens to write — the same gap ADR-065 D8 closed for L4. The split is deliberate:
     *  - `:domain-analytics` (ports/models) → { :domain } only;
     *  - `:vehicle-integration-analytics` (engines) → { :domain, :domain-analytics } in
     *    production, with the `:vehicle-integration` edge pinned to TEST scope (it proves the
     *    provider against the real adapter, mirroring :tooling's own test edge, ADR-019 D3);
     *  - `:agent-analytics` (the agent-facing query+narration surface) → { :agent, :tooling,
     *    :domain, :domain-analytics }; never `:vehicle-integration`;
     *  - `:ui-analytics` (the dashboard) → { :domain-analytics, :ui }; never `:agent` and
     *    never `:vehicle-integration` — the cards read analytics ports, not the agent.
     */
    @Test
    fun `analytics modules declare exactly their pinned project edges (post-Sprint-27 analytics rung)`() {
        val allowedProductionEdges = mapOf(
            "domain-analytics" to setOf(":domain"),
            "vehicle-integration-analytics" to setOf(":domain", ":domain-analytics"),
            "agent-analytics" to setOf(":agent", ":tooling", ":domain", ":domain-analytics"),
            "ui-analytics" to setOf(":domain-analytics", ":ui"),
        )
        val allowedTestEdges = mapOf(
            "vehicle-integration-analytics" to setOf(":vehicle-integration"),
        )
        val problems = mutableListOf<String>()
        for ((module, production) in allowedProductionEdges) {
            val declared = declaredDependencyRefs(module)
            if (declared.isEmpty()) {
                problems += "$module: the build script declares no dependencies at all"
                continue
            }
            declared.forEach { (scope, ref) ->
                val edge = Regex("""project\(\"(:[\w-]+)\"\)""").find(ref)?.groupValues?.get(1)
                    ?: return@forEach
                val allowed = if (scope.startsWith("test")) {
                    allowedTestEdges[module].orEmpty()
                } else {
                    production
                }
                if (edge !in allowed) {
                    problems += "$module: $scope edge $edge is outside the pinned " +
                        (if (scope.startsWith("test")) "test set" else "production set") +
                        " $allowed"
                }
            }
        }
        if (problems.isNotEmpty()) fail(
            "An analytics module's declared project edges moved (the post-Sprint-27 analytics " +
                "rung's layering: ports → :domain; engines → ports; the agent surface → " +
                ":agent/:tooling; the dashboard → :domain-analytics/:ui; :vehicle-integration " +
                "is never a production edge, and test-only only where pinned). A new edge is " +
                "a DECISION, so it belongs here with its reason:\n" + problems.joinToString("\n"),
        )
    }

    /**
     * ACR-P1 (ADR-116, accepted by the owner 2026-10-30): `:vehicle-integration` (L8) may depend on
     * `:domain-analytics` for ONE purpose — the ELM327 command policy and reply cleaner, ACR-O1's hard
     * line written once. Two halves, because either alone is passable:
     *  - the production project edges are exactly { :domain, :domain-analytics } (a sideways edge to
     *    :tooling, :agent or an analytics engine fails here);
     *  - the only `com.aurocopilot.domain.analytics` names its sources import are `Obd*` — the
     *    adapter must not start reading analytics models, trips or repositories through this edge.
     */
    @Test
    fun `vehicle-integration reaches domain-analytics for the OBD policy only (ACR-P1)`() {
        val problems = mutableListOf<String>()
        val edges = declaredDependencyRefs("vehicle-integration")
            .filter { (scope, _) -> !scope.startsWith("test") }
            .mapNotNull { (_, ref) -> Regex("""project\(\"(:[\w-]+)\"\)""").find(ref)?.groupValues?.get(1) }
            .toSet()
        if (edges != setOf(":domain", ":domain-analytics")) {
            problems += "vehicle-integration: production project edges are $edges, expected exactly [:domain, :domain-analytics]"
        }
        val analyticsImport = Regex("""^\s*import\s+com\.aurocopilot\.domain\.analytics\.(?!Obd)""")
        problems += offending(mainSources("vehicle-integration"), analyticsImport)
            .map { "vehicle-integration imports a non-OBD analytics name: $it" }
        // Guardian (ADR-116 follow-up): a fully-qualified reference needs no import — scan code lines too
        // (comments are skipped; the KDoc names the canonical copies by their full path).
        val qualifiedUse = Regex("""com\.aurocopilot\.domain\.analytics\.(?!Obd)[A-Za-z]""")
        val commentLine = Regex("""^\s*(//|\*|/\*)""")
        problems += mainSources("vehicle-integration").flatMap { file ->
            Files.readAllLines(repoRoot.resolve(file)).mapIndexedNotNull { index, line ->
                if (!commentLine.containsMatchIn(line) && !line.trimStart().startsWith("import ") && qualifiedUse.containsMatchIn(line)) {
                    "vehicle-integration names a non-OBD analytics type: $file:${index + 1}: ${line.trim()}"
                } else {
                    null
                }
            }
        }
        if (problems.isNotEmpty()) fail(
            "ACR-P1 allows :vehicle-integration -> :domain-analytics for the ELM327 policy only " +
                "(ObdCommandPolicy, ObdReply, ObdTransport...). Anything wider is a new decision:\n" +
                problems.joinToString("\n"),
        )
    }

    /**
     * ACR-S1 (ADR-117, guardian follow-up): the spoken-write waiver has exactly two inputs, and only
     * the code the ACR names may set them. `calibratedWriteGate` is produced only by
     * `OnDeviceAsrProvider` (from the recorded `AsrCalibrations` table) and forwarded only by
     * `VoiceSession`; `confirmSpokenWrites` is passed only by `VoiceTurnProcessor`, after the
     * calibrated-gate comparison. A new production setter elsewhere is a new way to skip a
     * confirmation — a decision, so it fails here.
     */
    @Test
    fun `only the named code sets the spoken-write waiver inputs (ACR-S1)`() {
        val allowed = mapOf(
            // `=` but not `==`: an assignment or named argument, never a comparison.
            Regex("""calibratedWriteGate\s*=(?!=)""") to setOf("OnDeviceAsrProvider.kt", "VoiceSession.kt"),
            Regex("""confirmSpokenWrites\s*=(?!=)""") to setOf("VoiceTurnProcessor.kt"),
        )
        val modules = listOf(
            "domain", "tooling", "agent", "memory", "rag", "voice", "safety", "ui", "app", "aaos-shell",
            "vehicle-integration", "domain-analytics", "agent-analytics", "ui-analytics", "vehicle-integration-analytics",
        )
        val declaration = Regex("""^\s*(val|var)\s|^\s*(//|\*|/\*)|confirmSpokenWrites: Boolean|calibratedWriteGate: Float""")
        val offenses = modules.flatMap { module -> mainSources(module) }.flatMap { file ->
            Files.readAllLines(repoRoot.resolve(file)).mapIndexedNotNull { index, line ->
                if (declaration.containsMatchIn(line)) return@mapIndexedNotNull null
                allowed.entries.firstOrNull { (pattern, files) ->
                    pattern.containsMatchIn(line) && file.fileName.toString() !in files
                }?.let { "$file:${index + 1}: ${line.trim()}" }
            }
        }
        if (offenses.isNotEmpty()) fail(
            "A spoken-write waiver input is set outside the code ACR-S1 names (ADR-117):\n" + offenses.joinToString("\n"),
        )
    }

    /**
     * ADR-129: routing narrows and stops; it decides nothing else. Nothing under `agent/routing` may reach the
     * executor, policy, confirmation or the vehicle, so a verdict can never loosen what follows it. And the
     * MCP surface holds no route to a confirmation, nor any transport of its own.
     */
    @Test
    fun `tool routing and the MCP surface hold no authority (ADR-129)`() {
        val agent = mainSources("agent").map { it to it.toString().replace('\\', '/') }
        val routing = agent.filter { (_, name) -> "/agent/routing/" in name }.map { it.first }
        val mcp = agent.filter { (_, name) -> "/agent/mcp/" in name }.map { it.first }
        if (routing.isEmpty() || mcp.isEmpty()) fail("ADR-129's sources moved: agent/routing and agent/mcp must exist")
        val authority = Regex(
            """^\s*import\s+com\.aurocopilot\.(tooling\.(CommandExecutor|ConfirmationExecutor|ConfirmationCorrelationRegistry|GroupReadExecutor)""" +
                """|domain\.(PolicyEngine|VehicleAdapter|VehicleCommand))""",
        )
        val routingOffenses = offending(routing, authority)
        if (routingOffenses.isNotEmpty()) fail(
            "agent/routing may only stop a call (ADR-129). Offenses:\n" + routingOffenses.joinToString("\n"),
        )
        val mcpAuthority = Regex("""processConfirmation|executeConfirmed|denyConfirmed|correlationId|ServerSocket|java\.io\.|java\.nio\.""")
        val mcpOffenses = offending(mcp, authority) + offending(mcp, mcpAuthority)
        if (mcpOffenses.filterNot { "processConfirmation" in it && "`" in it }.isNotEmpty()) fail(
            "The MCP surface can answer no confirmation and opens no transport (ADR-129). Offenses:\n" +
                mcpOffenses.joinToString("\n"),
        )
    }

    /**
     * ADR-129: a `tools/call` enters the same route a decoded intent takes, and always as a write that
     * confirms. The route's `spoken` argument at `invokeTool` is the safety property, so it is pinned.
     */
    @Test
    fun `an MCP call always takes the confirming branch (ADR-129)`() {
        val source = Files.readString(
            repoRoot.resolve("agent/src/main/kotlin/com/aurocopilot/agent/conversation/CommandTurnProcessor.kt"),
        )
        val arm = source.substringAfter("fun invokeTool(", "").substringBefore("observe(outcome", "")
        if ("spoken = true" !in arm) fail("invokeTool must call route with spoken = true (ADR-129)")
        if ("executor.execute" in arm) fail("invokeTool must reach the executor only through route (ADR-129)")
    }

    /**
     * The analytics core modules are pure Kotlin (no Android/androidx, no LangGraph) and no
     * analytics module's PRODUCTION sources may import `:vehicle-integration`'s adapter
     * package (`com.aurocopilot.vehicleintegration`, excluding
     * `:vehicle-integration-analytics`'s own `.analytics` package).
     *
     * `:ui-analytics` is an Android/Compose module and is excluded from the purity half —
     * Android UI is its job — but it still may not reach the vehicle adapter directly: the
     * dashboard reads `:domain-analytics` ports, and the vehicle edge stays in
     * `:vehicle-integration-analytics`.
     */
    @Test
    fun `analytics modules are Android-free where pure and never import the vehicle adapter`() {
        val pureModules = listOf("domain-analytics", "agent-analytics", "vehicle-integration-analytics")
        val adapterImport = Regex("""^\s*import\s+com\.aurocopilot\.vehicleintegration(?!\.analytics)""")
        val offenses = pureModules.flatMap { module ->
            offending(
                mainSources(module),
                Regex("""^\s*import\s+(android\.|androidx\.|com\.google\.android\.)"""),
            ).map { "$module: $it" }
        } + (pureModules + "ui-analytics").flatMap { module ->
            offending(mainSources(module), adapterImport).map { "$module: $it" }
        }
        if (offenses.isNotEmpty()) fail(
            "Analytics modules must stay below the adapter: the core modules are pure Kotlin, " +
                "and no analytics module reaches :vehicle-integration from production code " +
                "(Phase 0.2 Part 27's direction; ADR-070 ACR-A/ACR-E pathway). Offenses:\n" +
                offenses.joinToString("\n"),
        )
    }
}
