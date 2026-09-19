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
 * Rung 25 (ADR-041): the `:app` Android audio binding compiles against hand-owned
 * `android.media` stubs, exactly as `:vehicle-integration` compiles `android.car` against
 * `carStubs`. **The entire safety of that mechanism is one property: the stubs are on a COMPILE
 * classpath and on nothing else.**
 *
 * Two ways to lose it, and each has its own assertion:
 *
 *  1. **A stub moves into a `src/main` source set.** Its classes are then packaged, and on a
 *     device `android.media.AudioRecord` resolves to our stub instead of the platform's class —
 *     the failure arrives at runtime, in a car, as an exception from a method whose body says
 *     "the real platform class is not on this runtime classpath". The scan below forbids
 *     DECLARING a class in the `android.*`/`androidx.*` namespace (a `package` declaration) in
 *     ANY module's production sources — deliberately narrower than an import ban, because the
 *     composition root legitimately IMPORTS platform types against the stubs; what must never
 *     happen is our own class shadowing a platform one. So the mistake cannot be made quietly
 *     in any module and not only in this one.
 *  2. **The stubs are attached to a runtime-bearing configuration.** `implementation(mediaStubs.output)`
 *     in `app/build.gradle.kts` would put them in the artifact while every source scan still
 *     passed — the exact regression shape the `:aaos-shell`/android.car guard (ADR-029 D3
 *     amendment) was written for, which is why that one also reads a build script rather than
 *     relying on imports.
 *
 * The claim was verified by BUILDING, not only by scanning: `:app:jar` contains the binding
 * classes and no `android/` entry at all. These tests are what keeps that true on the next edit.
 */
class AndroidAudioStubBoundaryTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent
        }
        dir ?: fail("Could not locate the repository root (no settings.gradle.kts above the working directory)")
    }

    /** Every production `.kt`/`.java` file under every `<module>/src/main`, relative to the root. */
    private fun mainSources(): List<Path> =
        Files.list(repoRoot).use { it.toList() }
            .filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }
            .filter { Files.isDirectory(it.resolve("src").resolve("main")) }
            .flatMap { module ->
                Files.walk(module.resolve("src").resolve("main")).use { walk ->
                    walk.filter { Files.isRegularFile(it) && it.extension in setOf("kt", "java") }.toList()
                }
            }
            .map { it.relativeTo(repoRoot) }

    @Test
    fun `no production source declares a class in the android namespace (ADR-041)`() {
        val offenses = mainSources().flatMap { file ->
            Files.readAllLines(repoRoot.resolve(file)).mapIndexedNotNull { index, line ->
                val code = line.trim()
                val isComment = code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")
                if (!isComment && Regex("""^\s*package\s+(android|androidx)\.\w+""").containsMatchIn(line)) {
                    "$file:${index + 1}: $code"
                } else null
            }
        }

        assertTrue(
            offenses.isEmpty(),
            "A stub in a production source set gets PACKAGED, and on a device it then shadows the real " +
                "platform class — the failure surfaces at runtime, not at build time. Platform stubs live " +
                "in a build-time-only source set (app/src/mediaStubs, like :vehicle-integration's " +
                "src/carStubs) and are attached to a compile classpath only. Offenses:\n" +
                offenses.joinToString("\n"),
        )
    }

    @Test
    fun `the media stubs are attached to a compile classpath and never to a runtime one (ADR-041)`() {
        val script = repoRoot.resolve("app/build.gradle.kts")
        assertTrue(Files.exists(script), "app/build.gradle.kts is missing — the binding's home must exist")
        val lines = Files.readAllLines(script)

        assertTrue(
            lines.any { it.contains("mediaStubs") },
            "the guard is looking at a build script that no longer declares the media stubs",
        )

        val runtimeAttachments = lines.withIndex().filter { (_, line) ->
            val code = line.substringBefore("//")
            Regex("""\b(implementation|api|runtimeOnly|compileOnly|testImplementation|testRuntimeOnly)\s*\(\s*[^)]*mediaStubs""")
                .containsMatchIn(code)
        }.map { (index, line) -> "app/build.gradle.kts:${index + 1}: ${line.trim()}" }

        assertTrue(
            runtimeAttachments.isEmpty(),
            "The `mediaStubs` source set may only be added to the main COMPILE classpath. Attached to any " +
                "runtime-bearing configuration it is packaged, and the artifact then ships throwing stubs " +
                "that shadow the platform's own android.media classes on a device (ADR-041). Offenses:\n" +
                runtimeAttachments.joinToString("\n"),
        )
    }
}
