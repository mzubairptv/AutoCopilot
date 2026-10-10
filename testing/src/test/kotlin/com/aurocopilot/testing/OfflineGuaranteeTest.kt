package com.aurocopilot.testing

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.fail

/**
 * Plan Phase 7: the offline guarantee (freeze principle 9, ADR-005, Phase 0 Refinement §20) as one
 * whole-tree guard. Per-module guards already exist (`SlmEngineBoundaryTest` for :app and the shell,
 * `NativeEngineBridgeGuardTest` for the native bridge); this one closes the gaps between them:
 *
 *  - no production source in ANY module names a remote http(s) URL — loopback is the only network
 *    address the code may name, and only for the developer transports;
 *  - the installed app requests no network permission at all.
 */
class OfflineGuaranteeTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }

    private val modules = listOf(
        "domain", "domain-analytics", "tooling", "agent", "agent-analytics", "memory", "rag", "voice",
        "safety", "ui", "ui-analytics", "app", "vehicle-integration", "vehicle-integration-analytics", "aaos-shell",
    )

    private val sourceExtensions = setOf("kt", "java", "cpp", "c", "h")

    @Test
    fun `no production source names a remote URL`() {
        val url = Regex("""https?://([A-Za-z0-9.\-]+)""")
        val loopback = setOf("127.0.0.1", "localhost", "0.0.0.0")
        val offenses = modules.flatMap { module ->
            val main = repoRoot.resolve(module).resolve("src").resolve("main")
            if (!main.isDirectory()) return@flatMap emptyList()
            Files.walk(main).use { s -> s.filter { !it.isDirectory() && it.name.substringAfterLast('.') in sourceExtensions }.toList() }
                .flatMap { file ->
                    Files.readAllLines(file).mapIndexedNotNull { i, line ->
                        val hosts = url.findAll(line).map { it.groupValues[1] }.filter { it !in loopback }.toList()
                        // Documentation links in KDoc/comments are not network access; only code is checked.
                        val trimmed = line.trim()
                        val isComment = trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")
                        if (hosts.isNotEmpty() && !isComment) "${repoRoot.relativize(file)}:${i + 1}: ${line.trim()}" else null
                    }
                }
        }
        if (offenses.isNotEmpty()) fail("production code names a remote URL (the core runtime is fully local):\n" + offenses.joinToString("\n"))
    }

    @Test
    fun `the installed app requests no network permission`() {
        val manifest = Files.readString(repoRoot.resolve("aaos-shell/src/main/AndroidManifest.xml"))
        assertFalse("android.permission.INTERNET" in manifest, "the shell must not request INTERNET")
        assertFalse("ACCESS_NETWORK_STATE" in manifest, "the shell must not request network state")
    }
}
