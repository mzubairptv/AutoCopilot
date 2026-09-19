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
 * Sprint 15 (ADR-028 D3): the SLM ENGINE adapter is confined to `:app` (the composition
 * root — provider selection's home, freeze principle 10). The core modules stay engine-free
 * and offline exactly as the Sprint 8 network guard already pins; this test adds the
 * engine-specific guard: no core module may import the engine adapter package or grow a
 * native-runtime import, and the adapter itself must not appear outside `:app`.
 *
 * This complements (never replaces) ModuleBoundaryTest: the offline guard there already
 * covers network-client imports in core modules — the llama-server adapter is `:app`-only
 * and `:app` is deliberately not a core module.
 */
class SlmEngineBoundaryTest {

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

    /** The engine adapter package lives ONLY in :app (ADR-028 D3). */
    @Test
    fun `engine adapter package is confined to app (ADR-028 D3)`() {
        val modules = listOf("domain", "tooling", "testing", "agent", "memory", "rag", "voice", "safety", "ui", "vehicle-integration")
        val offenses = modules.flatMap { module ->
            offending(
                mainSources(module),
                Regex("""(?i)^\s*import\s+.*\b(engine|llama)\b"""),
            ).map { "$module: $it" }
        }
        if (offenses.isNotEmpty()) fail(
            "The SLM engine adapter (com.aurocopilot.app.engine) is an :app composition-root " +
                "concern (ADR-028 D3) — no other module may import engine/llama types. Offenses:\\n" +
                offenses.joinToString("\\n"),
        )
    }

    /** Core modules stay free of native SLM runtimes (ADR-028 D3 / freeze principle 9). */
    @Test
    fun `core modules import no native SLM runtime (ADR-028 D3)`() {
        val modules = listOf("domain", "tooling", "testing", "agent", "memory", "rag", "voice", "safety", "ui")
        val offenses = modules.flatMap { module ->
            offending(
                mainSources(module),
                Regex("""(?i)^\s*import\s+.*(llama|llava|gguf|mediapipe|litert|onnx|tensorflow)\b"""),
            ).map { "$module: $it" }
        }
        if (offenses.isNotEmpty()) fail(
            "Core modules must stay free of native SLM-runtime imports (ADR-028 D3: the engine " +
                "adapter is :app-only; freeze principle 9: fully local, provider replaceable). Offenses:\\n" +
                offenses.joinToString("\\n"),
        )
    }

    /**
     * The :app engine adapter speaks ONLY to localhost (ADR-005: fully local — the engine
     * is a local process, never a remote endpoint; there is no remote fallback).
     */
    @Test
    fun `app engine adapter targets localhost only (ADR-005, ADR-028 D3)`() {
        val offenses = offending(
            mainSources("app"),
            Regex("""https?://(?!127\.0\.0\.1|localhost|0\.0\.0\.0)"""),
        )
        if (offenses.isNotEmpty()) fail(
            "The :app engine adapter must target a LOCAL llama-server only (ADR-005: fully " +
                "local runtime; ADR-028 D3). Offending URLs:\\n" +
                offenses.joinToString("\\n"),
        )
    }

    /**
     * Rung 27 (ADR-046 D8): the RELEASE SHELL half of the local-only rule. `:aaos-shell`
     * is the INSTALLED artifact — the thing a driver runs — so its production sources must
     * never name a dev/eval model endpoint: not `localhost`/`127.0.0.1` (the JVM demo's
     * llama-server, ADR-028) and not `10.0.2.2` (the emulator's host loopback, which the
     * OPT-IN device eval main and the opt-in `RealSlmAttemptDeviceTest` use). Those are
     * dev/eval concerns living in `:app`'s eval sources and `androidTest`; the shell binds
     * the deterministic fake, and a device-local model ENGINE is a later, scorecard-gated
     * rung (ADR-029 D4) — when it lands it arrives through a scored ADR and this guard is
     * re-argued, never by quietly adding a loopback endpoint. Scans `src/main` only, per
     * ModuleBoundaryTest's convention: the `androidTest` opt-in attempt legitimately names
     * the host loopback and is not release code.
     *
     * What is deliberately NOT banned here: the `com.aurocopilot.app.engine` package as a
     * whole (the shell's Keystore-custody binding, `AndroidKeystoreKeySource`, lives there
     * — ADR-040 — and is a platform binding, not a model engine), and `DemoSlmScripts`
     * (the fake rung's script). The banned names are exactly the model runtime's: the
     * llama-server adapter and any loopback endpoint.
     */
    @Test
    fun `shell main sources name no model endpoint or engine (local-only release guard, ADR-046 D8)`() {
        val offenses = offending(
            mainSources("aaos-shell"),
            Regex("""(?i)(llama|localhost|127\.0\.0\.1|10\.0\.2\.2)"""),
        )
        if (offenses.isNotEmpty()) fail(
            ":aaos-shell production sources must name NO dev/eval model endpoint or engine " +
                "(ADR-005: fully local; ADR-029 D4: the shell's SLM seam is the deterministic " +
                "fake until a scored device-local rung lands; ADR-046 D8: release shell code " +
                "must not depend on localhost or emulator host loopback as the model runtime). " +
                "Offenses:\\n" + offenses.joinToString("\\n"),
        )
    }
}
