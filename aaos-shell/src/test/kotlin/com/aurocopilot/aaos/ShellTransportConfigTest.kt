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
        setOf("FAKE", "LOCAL_SERVER", "PLATFORM_ON_DEVICE").forEach { AsrBinding.parseWire(it) }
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

    @Test
    fun `the default build reads the vehicle from the platform, never the simulator`() {
        // Plan Phase 5 (J-2): a build that names no aaos.vehicleSource is the CarService build.
        assertEquals("PLATFORM", BuildConfig.VEHICLE_SOURCE)
        assertEquals(VehicleDataOrigin.PLATFORM, VehicleDataOrigin.valueOf(BuildConfig.VEHICLE_SOURCE))
    }

    @Test
    fun `every buildable vehicle source is a member of the closed origin enum`() {
        // Must stay equal to `vehicleSourceNames` in build.gradle.kts.
        setOf("PLATFORM", "SIMULATED").forEach { VehicleDataOrigin.valueOf(it) }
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
