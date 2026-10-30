package com.aurocopilot.testing

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ACR-D3 (ADR-120), structurally: the app reads GPS SPEED and accuracy only, never a position.
 * - no main source anywhere reads a latitude, longitude, altitude or bearing, asks for a last-known
 *   location, uses the fused or network provider, or asks for background location;
 * - the manifest declares ACCESS_FINE_LOCATION (runtime, asked only when the driver turns GPS speed on)
 *   and no other location permission, and no high-sampling-rate sensors;
 * - the motion reading type has no position field.
 */
class NoPositionGuardTest {

    private val repoRoot: Path = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }

    private fun mainKotlin(): List<Path> = Files.list(repoRoot).use { modules -> modules.toList() }
        .map { it.resolve("src").resolve("main") }
        .filter { Files.isDirectory(it) }
        .flatMap { main -> Files.walk(main).use { s -> s.filter { it.toString().endsWith(".kt") }.collect(java.util.stream.Collectors.toList()) } }

    @Test
    fun `no main source reads a position`() {
        val forbidden = Regex(
            """\.latitude\b|\.longitude\b|getLatitude\(|getLongitude\(|\.altitude\b|getAltitude\(|\.bearing\b|getBearing\(|""" +
                """getLastKnownLocation|FusedLocation|NETWORK_PROVIDER|FUSED_PROVIDER|ACCESS_BACKGROUND_LOCATION""",
        )
        val comment = Regex("""^\s*(//|\*|/\*)""")
        val offenses = mainKotlin().flatMap { file ->
            Files.readAllLines(file).mapIndexedNotNull { i, line ->
                if (!comment.containsMatchIn(line) && forbidden.containsMatchIn(line)) "${repoRoot.relativize(file)}:${i + 1}: ${line.trim()}" else null
            }
        }
        if (offenses.isNotEmpty()) fail("ACR-D3: the app reads GPS speed only, never a position:\n" + offenses.joinToString("\n"))
    }

    @Test
    fun `the manifest asks for foreground location only, and no high-rate sensors`() {
        val manifest = String(Files.readAllBytes(repoRoot.resolve("aaos-shell/src/main/AndroidManifest.xml")), Charsets.UTF_8)
        // Android 12+ requires COARSE beside FINE; GPS speed itself turns on only with FINE granted.
        assertTrue("android.permission.ACCESS_FINE_LOCATION" in manifest)
        assertTrue("android.permission.ACCESS_COARSE_LOCATION" in manifest)
        listOf("ACCESS_BACKGROUND_LOCATION", "HIGH_SAMPLING_RATE_SENSORS").forEach {
            assertTrue("android.permission.$it" !in manifest, "$it must not be declared")
        }
    }

    @Test
    fun `the motion reading has no position field`() {
        val motion = String(Files.readAllBytes(repoRoot.resolve("domain-analytics/src/main/kotlin/com/aurocopilot/domain/analytics/Motion.kt")), Charsets.UTF_8)
        val reading = motion.substringAfter("data class RawMotionReading(").substringBefore(") {")
        listOf("lat", "lon", "position", "location", "altitude", "bearing").forEach {
            assertTrue(!reading.contains(it, ignoreCase = true), "RawMotionReading must not carry '$it': $reading")
        }
    }
}
