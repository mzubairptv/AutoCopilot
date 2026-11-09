package com.aurocopilot.aaos

import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P13/P14 (ADR-060, ADR-061): the shell's transport config seam.
 *
 * The shell is where the fact lives (`BuildConfig`, from a Gradle property) and the
 * composition root is where it is interpreted. This pins the two halves that can silently
 * drift apart:
 *
 *  1. **The default build names no transport and no endpoint** — so a build that configures
 *     nothing is byte-for-byte the deterministic artifact, and `SLM_BASE_URL`/`ASR_BASE_URL`
 *     stay blank for the shell to turn into "use the transport's default".
 *  2. **Every name the build can accept is a member of the closed enum** — the Gradle side
 *     validates the same set at configuration time; if the two lists ever disagree, a build
 *     would succeed and the runtime would throw (or, worse, a future coercion would quietly
 *     pick a default). Asserted rather than assumed.
 */
class ShellTransportConfigTest {

    @Test
    fun `the default build binds the scripted model and the platform recognizer`() {
        assertEquals("FAKE", BuildConfig.SLM_BINDING)
        assertEquals(SlmBinding.FAKE, SlmBinding.parseWire(BuildConfig.SLM_BINDING))
        // ADR-105 (ACR-V2): voice is the default mode, so the default build hears the driver through
        // the platform's on-device recognizer (fail closed where the image has none). FAKE stays a flag.
        assertEquals("PLATFORM_ON_DEVICE", BuildConfig.ASR_BINDING)
        assertEquals(AsrBinding.PLATFORM_ON_DEVICE, AsrBinding.parseWire(BuildConfig.ASR_BINDING))
    }

    @Test
    fun `the default build names no endpoint`() {
        assertEquals("", BuildConfig.SLM_BASE_URL)
        assertEquals("", BuildConfig.ASR_BASE_URL)
    }

    @Test
    fun `every buildable transport name is a member of the closed enum`() {
        // Must stay equal to the `slmBindingNames` / `asrBindingNames` sets in
        // build.gradle.kts: those are what the build validates against.
        setOf("FAKE", "LLAMA_SERVER_DEVICE", "LLAMA_SERVER_JVM", "IN_PROCESS_GGUF").forEach { SlmBinding.parseWire(it) }
        setOf("FAKE", "LOCAL_SERVER", "PLATFORM_ON_DEVICE", "IN_PROCESS_WHISPER").forEach { AsrBinding.parseWire(it) }
    }

    @Test
    fun `the APK refuses the JVM-only llama-server transport at configuration time`() {
        // ADR-101: LLAMA_SERVER_JVM needs java.net.http, which no Android runtime ships; an APK built
        // with it crashed while building the graph. The build must refuse it, not package it.
        var dir: java.nio.file.Path? = java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !java.nio.file.Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        val build = String(java.nio.file.Files.readAllBytes(dir!!.resolve("aaos-shell/build.gradle.kts")), Charsets.UTF_8)
        val guard = build.substringAfter("""if (resolvedSlmBinding == "LLAMA_SERVER_JVM") {""", missingDelimiterValue = "")
        assertTrue(guard.isNotEmpty(), "the LLAMA_SERVER_JVM guard is missing from build.gradle.kts")
        assertTrue(guard.substringBefore("}").contains("throw GradleException"), "the guard must fail the build")
    }

    /**
     * Plan Phase 5 (J-2): a build that names no aaos.vehicleSource is the CarService build.
     *
     * ADR-136 (CI): asserted for the configuration THIS run was built with, so it holds — and still catches
     * a wrong wiring — on the default, INFO_ONLY and bench runs alike, instead of failing by design on all
     * but one. The build passes the requested value in (`aaos.test.vehicleSourceRequested`); the script's
     * own default is pinned by text, so "no flag means PLATFORM" cannot drift either.
     */
    @Test
    fun `the default build reads the vehicle from the platform, never the simulator`() {
        assertTrue(
            """transportProperty("aaos.vehicleSource", vehicleSourceNames, "PLATFORM")""" in buildScript(),
            "the build script's default vehicle source must be PLATFORM",
        )
        // Normalised as the build normalises it (a qualified `VehicleDataOrigin.X` is accepted).
        val requested = System.getProperty("aaos.test.vehicleSourceRequested").orEmpty().substringAfterLast('.').trim()
        val expected = when {
            requested.isEmpty() -> "PLATFORM"
            // The release override: a simulated release always reads the real vehicle.
            !BuildConfig.DEBUG && requested == "SIMULATED" -> "PLATFORM"
            else -> requested
        }
        assertEquals(expected, BuildConfig.VEHICLE_SOURCE, "requested='$requested' debug=${BuildConfig.DEBUG}")
        VehicleDataOrigin.valueOf(BuildConfig.VEHICLE_SOURCE)
    }

    @Test
    fun `every buildable vehicle source is a member of the closed origin enum`() {
        // Must stay equal to `vehicleSourceNames` in build.gradle.kts — and (ADR-135) to the enum itself,
        // so an origin the build cannot select, or a selectable name the enum lacks, fails here.
        val names = setOf("PLATFORM", "SIMULATED", "OBD_ADAPTER", "INFO_ONLY")
        names.forEach { VehicleDataOrigin.valueOf(it) }
        assertEquals(names, VehicleDataOrigin.entries.map { it.name }.toSet())
        val declared = buildScript().substringAfter("val vehicleSourceNames = setOf(").substringBefore(")")
        assertEquals(names, Regex("\"([A-Z_]+)\"").findAll(declared).map { it.groupValues[1] }.toSet())
    }

    /**
     * ADR-135 (ACR-H3): INFO_ONLY runs on Android 10 (minSdk 29); PLATFORM and SIMULATED stay at 35 and
     * OBD_ADAPTER at 31. Pinned in the script's text because the mapping is configuration, not code.
     */
    @Test
    fun `the minSdk follows the vehicle source - INFO_ONLY and OBD_ADAPTER 29 (ACR-H5), everything else 35`() {
        val mapping = buildScript().substringAfter("minSdk = when (resolvedVehicleSource) {", missingDelimiterValue = "")
            .substringBefore("}")
        assertTrue(mapping.isNotEmpty(), "the per-source minSdk mapping is missing from build.gradle.kts")
        assertTrue(Regex("\"INFO_ONLY\"\\s*->\\s*29").containsMatchIn(mapping), mapping)
        assertTrue(Regex("\"OBD_ADAPTER\"\\s*->\\s*29").containsMatchIn(mapping), mapping)
        assertTrue(Regex("else\\s*->\\s*35").containsMatchIn(mapping), mapping)
    }

    /** ADR-135: a release keeps INFO_ONLY (there is no vehicle to override it to); SIMULATED still becomes PLATFORM. */
    @Test
    fun `an INFO_ONLY release stays INFO_ONLY and only the simulator is overridden`() {
        val release = buildScript().substringAfter("val releaseSource = when (resolvedVehicleSource) {", missingDelimiterValue = "")
            .substringBefore("}")
        assertTrue(release.isNotEmpty(), "the release source mapping is missing from build.gradle.kts")
        assertTrue(Regex("\"OBD_ADAPTER\",\\s*\"INFO_ONLY\"\\s*->\\s*resolvedVehicleSource").containsMatchIn(release), release)
        assertTrue(Regex("else\\s*->\\s*\"PLATFORM\"").containsMatchIn(release), release)
    }

    private fun buildScript(): String {
        var dir: java.nio.file.Path? = java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !java.nio.file.Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        return String(java.nio.file.Files.readAllBytes(dir!!.resolve("aaos-shell/build.gradle.kts")), Charsets.UTF_8)
    }

    @Test
    fun `every buildable simulator scenario is a member of the closed scenario enum, default STANDARD`() {
        // Must stay equal to `simScenarioNames` in build.gradle.kts.
        val names = setOf("STANDARD", "LOW_FUEL", "LOW_OIL")
        names.forEach { com.aurocopilot.vehicleintegration.DriveScenario.valueOf(it) }
        assertEquals(names, com.aurocopilot.vehicleintegration.DriveScenario.entries.map { it.name }.toSet())
        assertEquals("STANDARD", BuildConfig.SIM_SCENARIO)
    }
}
