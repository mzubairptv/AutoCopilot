package com.aurocopilot.aaos

import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.drivingSurfaceLockFor
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ADR-136 (ACR-H4): the INFO_ONLY debug bench test mode. What these pin:
 *  - it is on only with the build flag AND a debug build AND an INFO_ONLY origin;
 *  - it relaxes only UNKNOWN, never DRIVING, and without it the gate IS the observed mode;
 *  - it reaches only the shell's UI gates — never the graph, the adapter, the analytics state;
 *  - the build refuses it outside INFO_ONLY and for release tasks, and release BuildConfig pins it false;
 *  - the default build has it off.
 */
class BenchModeTest {

    // ---- activation --------------------------------------------------------------------------------

    @Test
    fun `bench mode needs the flag, a debug build and an INFO_ONLY origin - all three`() {
        assertTrue(benchModeActive(buildFlag = true, debugBuild = true, origin = VehicleDataOrigin.INFO_ONLY))
        for (origin in VehicleDataOrigin.entries) {
            for (flag in listOf(true, false)) {
                for (debug in listOf(true, false)) {
                    val expected = flag && debug && origin == VehicleDataOrigin.INFO_ONLY
                    assertEquals(expected, benchModeActive(flag, debug, origin), "flag=$flag debug=$debug origin=$origin")
                }
            }
        }
    }

    /**
     * The default is off, and BuildConfig carries exactly what was requested. Configuration-aware (the build
     * passes `aaos.test.benchModeRequested`), so it passes on every correct configuration — default,
     * INFO_ONLY, bench, debug or release — and fails on a wrong one, instead of failing by design on a bench run.
     */
    @Test
    fun `bench mode in BuildConfig is exactly what was requested, release never, and the default is off`() {
        assertTrue(
            """((findProperty("aaos.benchMode") as String?) ?: "false")""" in read("aaos-shell/build.gradle.kts"),
            "the build script's default must be bench mode OFF",
        )
        val requested = System.getProperty("aaos.test.benchModeRequested").orEmpty().trim()
        // A release BuildConfig pins false whatever was asked (ADR-136, wall 3).
        assertEquals(requested == "true" && BuildConfig.DEBUG, BuildConfig.BENCH_MODE, "requested='$requested' debug=${BuildConfig.DEBUG}")
        // The invariant every build must hold: bench mode only ever exists on an INFO_ONLY debug build.
        if (BuildConfig.BENCH_MODE) {
            assertEquals("INFO_ONLY", BuildConfig.VEHICLE_SOURCE)
            assertTrue(BuildConfig.DEBUG)
        }
        assertEquals(
            BuildConfig.BENCH_MODE,
            benchModeActive(BuildConfig.BENCH_MODE, BuildConfig.DEBUG, VehicleDataOrigin.valueOf(BuildConfig.VEHICLE_SOURCE)),
        )
    }

    // ---- the gate ----------------------------------------------------------------------------------

    @Test
    fun `without bench mode the gate is exactly the observed mode`() {
        for (mode in UxMode.entries) assertEquals(mode, uiGateMode(mode, benchMode = false), "$mode")
    }

    @Test
    fun `bench mode relaxes only UNKNOWN - DRIVING is never relaxed`() {
        assertEquals(UxMode.PARKED, uiGateMode(UxMode.UNKNOWN, benchMode = true))
        assertEquals(UxMode.DRIVING, uiGateMode(UxMode.DRIVING, benchMode = true))
        assertEquals(UxMode.PARKED, uiGateMode(UxMode.PARKED, benchMode = true))
        assertFalse(drivingSurfaceLockFor(uiGateMode(UxMode.DRIVING, benchMode = true)).textInput)
        assertFalse(drivingSurfaceLockFor(uiGateMode(UxMode.DRIVING, benchMode = true)).navigation)
    }

    @Test
    fun `with bench mode an UNKNOWN unit offers typing and the rail - and without it, neither`() {
        val bench = drivingSurfaceLockFor(uiGateMode(UxMode.UNKNOWN, benchMode = true))
        assertTrue(bench.textInput && bench.navigation)
        val production = drivingSurfaceLockFor(uiGateMode(UxMode.UNKNOWN, benchMode = false))
        assertFalse(production.textInput || production.navigation, "production INFO_ONLY stays fail-closed")
        assertTrue(railOffered(uiGateMode(UxMode.UNKNOWN, true), needsAttention = false))
        assertFalse(railOffered(uiGateMode(UxMode.UNKNOWN, false), needsAttention = false))
        assertEquals(ShellDestination.LIVE, effectiveDestination(ShellDestination.LIVE, uiGateMode(UxMode.UNKNOWN, true), needsAttention = false))
        // Something that needs the driver still wins, bench or not.
        assertEquals(ShellDestination.COPILOT, effectiveDestination(ShellDestination.LIVE, uiGateMode(UxMode.UNKNOWN, true), needsAttention = true))
    }

    @Test
    fun `the System status keeps reporting the observed UNKNOWN - the gate is never shown as the vehicle state`() {
        // systemStatusLines is given the observed mode by CockpitScreen; the gate never reaches it (pinned below).
        val status = UiSystemStatus(VehicleLink.CONNECTED, VehicleDataOrigin.INFO_ONLY, null, null)
        assertTrue(drivingModeLabel(UxMode.UNKNOWN) in systemStatusLines(status, UxMode.UNKNOWN))
        // Bench mode: its own line, which still states "unknown" — never PARKED, never "text input locked".
        val bench = systemStatusLines(status, UxMode.UNKNOWN, benchMode = true)
        assertTrue(LabelSpec(R.string.shell_status_bench_mode) in bench)
        assertFalse(drivingModeLabel(UxMode.PARKED) in bench)
        assertFalse(drivingModeLabel(UxMode.UNKNOWN) in bench)
        // An observed DRIVING is reported as DRIVING even in bench mode.
        assertTrue(drivingModeLabel(UxMode.DRIVING) in systemStatusLines(status, UxMode.DRIVING, benchMode = true))
    }

    @Test
    fun `the bench banner has its own resources and tag`() {
        assertTrue(R.string.shell_bench_mode != R.string.shell_driving_mode_parked)
        assertTrue(R.string.shell_bench_mode != R.string.shell_driving_mode_unknown)
        assertTrue(R.string.shell_a11y_bench_mode != R.string.shell_a11y_driving_mode_unknown)
        assertTrue(BENCH_MODE_BANNER_TEST_TAG != INFO_ONLY_CHIP_TEST_TAG)
    }

    // ---- isolation: where the gate may and may not flow (source guards) ----------------------------

    @Test
    fun `the bench flag reaches the shell's UI gates only - never the graph, the adapter or analytics`() {
        val activity = read("aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AuroCopilotActivity.kt")
        // The analytics state and the observed mode are fed the OBSERVED mode only.
        assertFalse("updateDrivingMode(uiGateMode" in activity, "the analytics state must never receive the gate mode")
        assertFalse(Regex("drivingMode\\s*=\\s*uiGateMode").containsMatchIn(activity), "the observed mode is never overwritten by the gate")
        // The graph's construction knows nothing of bench mode.
        val construct = activity.substringAfter("fun constructGraph(").substringBefore("val WIRED_SCOPES")
        assertFalse("BENCH" in construct || "uiGateMode" in construct, "constructGraph must not see bench mode")
        // No other production module mentions it.
        for (module in listOf("app", "agent", "tooling", "domain", "domain-analytics", "vehicle-integration", "vehicle-integration-analytics", "ui", "ui-analytics", "voice", "safety", "memory", "rag")) {
            val offenders = Files.walk(repoRoot.resolve("$module/src/main")).use { paths ->
                paths.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }
                    .filter { p -> String(Files.readAllBytes(p), Charsets.UTF_8).let { "BENCH_MODE" in it || "uiGateMode" in it || "benchMode" in it } }
                    .map { it.toString() }
                    .collect(java.util.stream.Collectors.toList())
            }
            assertTrue(offenders.isEmpty(), "bench mode leaked into :$module: $offenders")
        }
    }

    @Test
    fun `the screens compute their locks from the gate and report the observed mode`() {
        val copilot = read("aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AuroCopilotScreen.kt")
        assertTrue("drivingSurfaceLockFor(uiGateMode(drivingMode, benchMode))" in copilot)
        // ADR-143: the Copilot status row draws the badge as a pill; it is still the OBSERVED mode.
        assertTrue("if (benchMode) BenchModeBanner() else DrivingModeBadge(drivingMode, pill = true)" in copilot)
        val cockpit = read("aaos-shell/src/main/kotlin/com/aurocopilot/aaos/CockpitScreen.kt")
        assertTrue("val gateMode = uiGateMode(drivingMode, benchMode)" in cockpit)
        assertTrue("railOffered(gateMode, needsAttention)" in cockpit)
        assertTrue("effectiveDestination(destination, gateMode, needsAttention)" in cockpit)
        assertTrue("if (benchMode) BenchModeBanner() else DrivingModeBadge(drivingMode, pill = true)" in cockpit)
        assertTrue("SystemSurface(systemStatus, drivingMode, benchMode)" in cockpit, "the System status must get the observed mode")
        assertFalse("DrivingModeBadge(gateMode" in cockpit || "SystemSurface(systemStatus, gateMode)" in cockpit)
    }

    // ---- the build refuses it where it does not belong ---------------------------------------------

    @Test
    fun `the build validates the flag, refuses it outside INFO_ONLY and for release tasks, and pins release false`() {
        val build = read("aaos-shell/build.gradle.kts")
        assertTrue("""if (benchModeRaw != "true" && benchModeRaw != "false")""" in build, "the flag must be closed")
        val outsideInfoOnly = build.substringAfter("""if (benchMode && resolvedVehicleSource != "INFO_ONLY") {""", missingDelimiterValue = "")
        assertTrue(outsideInfoOnly.substringBefore("}").contains("throw GradleException"), "non-INFO_ONLY must fail the build")
        // Wall 1 (requested names) and wall 2 (the resolved task graph) both refuse a release artifact.
        val walls = build.substringAfter("if (benchMode) {\n    // Wall 1", missingDelimiterValue = "")
        assertTrue(walls.isNotEmpty(), "the bench release walls are missing from build.gradle.kts")
        assertTrue("gradle.startParameter.taskNames" in walls && "throw benchReleaseRefusal" in walls)
        assertTrue("gradle.taskGraph.whenReady" in walls && "allTasks" in walls, "the task-graph wall must be present")
        // Wall 3: release BuildConfig.
        val releaseBlock = build.substringAfter("""getByName("release") {""").substringBefore("proguardFiles(")
        assertTrue("""buildConfigField("boolean", "BENCH_MODE", "false")""" in releaseBlock, "release BuildConfig must pin BENCH_MODE=false")
        // The release variant is NOT removed (normal release builds keep working).
        assertFalse("beforeVariants" in build, "the release variant must not be removed")
    }

    /** The script's own classifier, extracted and run: every release-artifact task is caught, nothing else. */
    @Test
    fun `the release-artifact classifier catches APK, AAB, install and publish tasks - and not tests or lint`() {
        val produces = releaseArtifactRegex()
        for (task in listOf(
            "assembleRelease", "bundleRelease", "packageRelease", "packageReleaseBundle", "packageReleaseUniversalApk",
            "installRelease", "signReleaseBundle", "extractApksForRelease", "makeApkFromBundleForRelease",
            "publishReleasePublicationToMavenLocal",
        )) assertTrue(produces.matches(task), "$task must be refused in a bench build")
        for (task in listOf(
            "assembleDebug", "installDebug", "bundleDebug", "testDebugUnitTest", "testReleaseUnitTest", "lintDebug",
            "lintRelease", "lintVitalRelease", "compileReleaseKotlin", "bundleReleaseClassesToCompileJar",
            "assembleDebugAndroidTest", "connectedDebugAndroidTest", "assembleAndroidTest",
        )) assertFalse(produces.matches(task), "$task produces no release artifact and must not be refused")
    }

    /** Rebuilds the Regex from the string literals inside `producesReleaseArtifact` in build.gradle.kts. */
    private fun releaseArtifactRegex(): Regex {
        val body = read("aaos-shell/build.gradle.kts")
            .substringAfter("fun producesReleaseArtifact(taskName: String): Boolean =", missingDelimiterValue = "")
            .substringBefore(".matches(taskName)")
        assertTrue(body.isNotEmpty(), "producesReleaseArtifact is missing from build.gradle.kts")
        val pattern = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(body).joinToString("") { it.groupValues[1] }
            .replace("\\\\", "\\")
        return Regex(pattern)
    }

    // Line endings normalised: a Windows checkout (core.autocrlf) must not turn a guard into a false failure.
    private fun read(relative: String): String =
        String(Files.readAllBytes(repoRoot.resolve(relative)), Charsets.UTF_8).replace("\r\n", "\n")

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }
}
