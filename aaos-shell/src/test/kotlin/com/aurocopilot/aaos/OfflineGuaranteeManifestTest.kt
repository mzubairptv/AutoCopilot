package com.aurocopilot.aaos

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ACR-I1 (ADR-101): the offline guarantee (Phase 0 §20) and its ONE opt-in exception, pinned.
 *
 * The app ships without INTERNET. The exception is a debug-only manifest overlay that a build
 * merges only when it selects `-Paaos.slmBinding=LLAMA_SERVER_DEVICE`, so that binding can reach a
 * llama-server at all. These assertions keep that exception exactly as narrow as the decision:
 * INTERNET never in `src/main`, nothing but INTERNET in the overlay, cleartext to loopback / the
 * emulator's host only, and the overlay wired to the debug source set under that binding alone.
 * (The merged manifests of all four combinations were checked on 2026-10-23 and are recorded in
 * ADR-101; this test guards the sources those merges come from.)
 */
class OfflineGuaranteeManifestTest {

    private val root: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }

    private fun read(relative: String): String =
        String(Files.readAllBytes(root.resolve(relative)), Charsets.UTF_8)

    private fun permissions(manifest: String): Set<String> =
        Regex("""<uses-permission\s+android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()

    @Test
    fun `the shipped manifest asks for no network`() {
        val main = permissions(read("aaos-shell/src/main/AndroidManifest.xml"))
        assertFalse("android.permission.INTERNET" in main, "src/main must not declare INTERNET (offline guarantee)")
        assertFalse("android.permission.ACCESS_NETWORK_STATE" in main)
    }

    @Test
    fun `the opt-in overlay adds INTERNET and nothing else`() {
        val overlay = read("aaos-shell/src/llamaServerDevice/AndroidManifest.xml")
        assertEquals(setOf("android.permission.INTERNET"), permissions(overlay))
        assertTrue("@xml/llama_server_device_network" in overlay, "cleartext must go through the loopback-only config")
    }

    @Test
    fun `cleartext is permitted to loopback and the emulator host only`() {
        val config = read("aaos-shell/src/llamaServerDevice/res/xml/llama_server_device_network.xml")
        val domains = Regex("""<domain[^>]*>([^<]+)</domain>""").findAll(config).map { it.groupValues[1].trim() }.toSet()
        assertEquals(setOf("10.0.2.2", "127.0.0.1", "localhost"), domains)
        assertFalse("<base-config" in config, "no base-config: every other host keeps the platform default")
        assertFalse(Regex("""includeSubdomains="true"""").containsMatchIn(config))
    }

    @Test
    fun `the overlay is wired to the debug source set under the LLAMA_SERVER_DEVICE binding only`() {
        val build = read("aaos-shell/build.gradle.kts")
        val guarded = Regex(
            """if \(resolvedSlmBinding == "LLAMA_SERVER_DEVICE"\) \{\s*sourceSets\.getByName\("debug"\) \{\s*""" +
                """manifest\.srcFile\("src/llamaServerDevice/AndroidManifest\.xml"\)""",
        )
        assertTrue(guarded.containsMatchIn(build), "the overlay must be applied inside the binding guard, to debug")
        assertEquals(1, Regex("src/llamaServerDevice/AndroidManifest").findAll(build).count(), "applied in one place")
        assertFalse(Regex("""getByName\("release"\)\s*\{[^}]*llamaServerDevice""").containsMatchIn(build))
    }
}
