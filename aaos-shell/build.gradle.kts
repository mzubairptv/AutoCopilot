import java.io.File
import java.security.MessageDigest

import java.net.URI

plugins {
    // AGP 9 provides BUILT-IN Kotlin support on Android modules (it registers the `kotlin`
    // extension itself) — org.jetbrains.kotlin.android/jvm must NOT be applied alongside it
    // (ADR-029 D2). Only the Compose compiler plugin is added on top.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose.compiler)
}

// Script-scope handle for the release-signing fallback below: the `SigningConfig` DSL block has no
// logger in its receiver chain, and that fallback must be LOUD (ADR-038 D5).
val buildLogger = logger

/**
 * P13/P14 (ADR-060, ADR-061): the SLM/ASR transport config seam, resolved from Gradle
 * properties and validated HERE, at configuration time.
 *
 * Why a Gradle property rather than a source literal: `SlmEngineBoundaryTest` (ADR-046 D8)
 * forbids the shell's `src/main` from naming a model endpoint or engine, and two of the
 * transport names contain exactly the banned token. A property keeps the shell's production
 * sources free of both, and the generated `BuildConfig` is not part of `src/main`, so the
 * release guard's scope is unchanged.
 *
 * Validation is fail-closed in the same shape the runtime enum uses: an unknown value fails
 * the BUILD. A property that silently fell back to the deterministic fake would let a
 * misconfigured release artifact look like a working one — the fail-open shape this platform
 * bans (spec §0; the closed-enum rule).
 */
val slmBindingNames = setOf("FAKE", "LLAMA_SERVER_DEVICE", "LLAMA_SERVER_JVM", "IN_PROCESS_GGUF")
val asrBindingNames = setOf("FAKE", "LOCAL_SERVER", "PLATFORM_ON_DEVICE", "IN_PROCESS_WHISPER")
fun transportProperty(name: String, allowed: Set<String>, default: String): String {
    val raw = (findProperty(name) as String?) ?: default
    // A value may be supplied as either the bare member name or the fully-qualified form a
    // caller copies from the docs (`SlmBinding.FAKE`) — normalised here so both spellings
    // reach BuildConfig as the member name the runtime parser expects.
    val value = raw.substringAfterLast('.').trim()
    if (value !in allowed) {
        throw GradleException(
            "$name='$raw' is not a valid value — expected one of ${allowed.joinToString(", ")}. " +
                "An unknown transport is rejected at build time rather than coerced to a default.",
        )
    }
    return value
}

val resolvedSlmBinding = transportProperty("aaos.slmBinding", slmBindingNames, "FAKE")
// ADR-101 (guardian follow-up): LLAMA_SERVER_JVM is the JVM-host transport (java.net.http), which no
// Android runtime ships. In an APK it threw NoClassDefFoundError while the graph was being built - a
// crash at launch, not the AI_ERROR turn the graph promises - and R8 no longer hides that (the
// -dontwarn in proguard-rules.pro). The APK refuses it at configuration time instead; the device
// transport is LLAMA_SERVER_DEVICE.
if (resolvedSlmBinding == "LLAMA_SERVER_JVM") {
    throw GradleException(
        "aaos.slmBinding=LLAMA_SERVER_JVM is the JVM-host transport (java.net.http), which no Android APK " +
            "can load - build with LLAMA_SERVER_DEVICE for a llama-server on the device or the emulator's host.",
    )
}
// ADR-088: PLATFORM_ON_DEVICE binds the platform's on-device recognizer. ADR-105 (ACR-V2, the
// user's 2026-10-27 call: "default should be voice mode") makes it the DEFAULT, so the default build
// hears the driver; an image with no on-device recognizer fails closed with a stated "speech
// recognition failed" line. -Paaos.asrBinding=FAKE keeps the fixture transport. The recognizer is
// still unmeasured against the WER / latency gates (stated in ADR-105).
val resolvedAsrBinding = transportProperty("aaos.asrBinding", asrBindingNames, "PLATFORM_ON_DEVICE")

// ADR-150: the offline wake word ("Hey Copilot"). OFF (the default) builds exactly the app as before: no engine, no card,
// nothing listens. SHERPA_KWS adds sherpa-onnx's keyword spotter (Apache-2.0), from its pinned v2.0.1 release AAR,
// fetched at BUILD time and checked against its SHA-256; the app itself never downloads anything.
val resolvedWakeWord = transportProperty("aaos.wakeWord", setOf("OFF", "SHERPA_KWS"), "OFF")
val sherpaOnnxVersion = "2.0.1"
val sherpaOnnxSha256 = "a8d09d1d32f3eb8520482c6d3d43fae674681c5b050385967c70a3c2c9bf0ee7"
val sherpaOnnxAar = layout.buildDirectory.file("sherpa-onnx/sherpa-onnx-$sherpaOnnxVersion.aar")
val fetchSherpaOnnx = tasks.register("fetchSherpaOnnxAar") {
    val target = sherpaOnnxAar
    outputs.file(target)
    doLast {
        val file = target.get().asFile
        fun digest(f: File): String = MessageDigest.getInstance("SHA-256")
            .digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        if (file.isFile && digest(file) == sherpaOnnxSha256) return@doLast
        file.parentFile.mkdirs()
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar"
        val connection = URI(url).toURL().openConnection().apply { connectTimeout = 30_000; readTimeout = 60_000 }
        connection.getInputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        val got = digest(file)
        if (got != sherpaOnnxSha256) {
            file.delete()
            throw GradleException("sherpa-onnx $sherpaOnnxVersion AAR checksum mismatch: expected $sherpaOnnxSha256, got $got")
        }
    }
}

// Plan Phase 5 (decision J-2): the vehicle DATA SOURCE, same closed, build-validated seam. PLATFORM
// (the default) binds CarService exactly as before; SIMULATED binds the deterministic drive
// simulator and declares the data origin SIMULATED, which the shell states on every surface.
// A build is one or the other — there is no runtime switch that could quietly turn a simulated
// value into a claimed measurement.
// ADR-100 (ACR-H1): OBD_ADAPTER is the Android HEAD-UNIT build — the vehicle is a paired ELM327 OBD-II
// adapter, no android.car is touched, and the minimum is Android 10 since ACR-H5 (ADR-137): BLUETOOTH_CONNECT on 12+, legacy BLUETOOTH below.
// ADR-135 (ACR-H3): INFO_ONLY is the aftermarket Android-infotainment build — NO vehicle at all (no
// android.car, no CarService, no VHAL, no CAN bus, no OBD-II adapter). It is not a simulation: it
// binds InfoOnlyVehicleAdapter, which discovers, reads and controls nothing, and it runs on Android 10
// (minSdk 29).
val vehicleSourceNames = setOf("PLATFORM", "SIMULATED", "OBD_ADAPTER", "INFO_ONLY")
val resolvedVehicleSource = transportProperty("aaos.vehicleSource", vehicleSourceNames, "PLATFORM")

// OBD-UI warnings: the simulator's demo scenario (same closed, build-validated seam). Meaningful only
// with aaos.vehicleSource=SIMULATED; the simulator is a debug instrument, so release ignores it.
val simScenarioNames = setOf("STANDARD", "LOW_FUEL", "LOW_OIL")
val resolvedSimScenario = transportProperty("aaos.simScenario", simScenarioNames, "STANDARD")

// ADR-136 (ACR-H4, accepted by the owner 2026-11-06): the INFO_ONLY BENCH TEST MODE. A DEBUG-only,
// build-time opt-in for controlled stationary testing on a unit that has no driving-state source. It
// opens the shell's UI gates (text input, the rail, the memory control) while the OBSERVED driving state
// stays UNKNOWN everywhere it is shown or used, under a persistent "BENCH TEST MODE — NOT FOR DRIVING"
// banner. It adds no capability, grants nothing and executes nothing.
//
// Closed and fail-closed like every other seam: only "true"/"false"; true is refused for any vehicle
// source but INFO_ONLY. A bench build refuses to PRODUCE a release artifact by three independent walls:
//  1. the requested task names (early, clear message);
//  2. the resolved task graph — catches what names alone miss: aggregates (`assemble`, `build`, `bundle`,
//     `assembleRelease` reached through another task) and abbreviations (`aR`);
//  3. a release BuildConfig always pins BENCH_MODE=false, and the runtime also requires a DEBUG build.
// The release VARIANT itself is kept (removing it would change every other build's configuration); release
// unit tests and lint, which produce no artifact, are not refused.
val benchModeRaw = ((findProperty("aaos.benchMode") as String?) ?: "false").trim()
if (benchModeRaw != "true" && benchModeRaw != "false") {
    throw GradleException("aaos.benchMode='$benchModeRaw' is not a valid value — expected true or false.")
}
val benchMode = benchModeRaw == "true"
if (benchMode && resolvedVehicleSource != "INFO_ONLY") {
    throw GradleException(
        "aaos.benchMode=true is allowed only with aaos.vehicleSource=INFO_ONLY (was $resolvedVehicleSource) — " +
            "a build with a vehicle keeps its real driving-state gate (ADR-136).",
    )
}

/**
 * ADR-136: whether a task (by its own name, without the project path) produces or ships a RELEASE artifact —
 * the APK (`assembleRelease`, `packageRelease`), the AAB (`bundleRelease`, `signReleaseBundle`,
 * `packageReleaseBundle`), APKs from the bundle, an install, or a publication. Listed exactly rather than as
 * a prefix: `bundleReleaseClassesToCompileJar` (pulled in by an ordinary `test` run) is not an artifact.
 */
fun producesReleaseArtifact(taskName: String): Boolean =
    Regex(
        "^(assemble\\w*Release|bundleRelease|packageRelease(Bundle|UniversalApk)?|installRelease|" +
            "signRelease\\w*|extractApksForRelease|makeApkFromBundleForRelease|publish\\w*Release\\w*)$",
    ).matches(taskName)

fun benchReleaseRefusal(what: String) = GradleException(
    "aaos.benchMode=true cannot produce a release artifact ($what) — bench test mode is debug-only and " +
        "NOT FOR DRIVING (ADR-136). Build without -Paaos.benchMode for a release.",
)

if (benchMode) {
    // Wall 1: what was typed on the command line (or sent by the IDE), path stripped.
    val requested = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
    requested.firstOrNull { producesReleaseArtifact(it) }?.let { throw benchReleaseRefusal(it) }
    // Wall 2: what will actually run, after aggregates and abbreviations are resolved.
    gradle.taskGraph.whenReady {
        val releaseTasks = allTasks.filter { it.project.path == project.path && producesReleaseArtifact(it.name) }
        if (releaseTasks.isNotEmpty()) throw benchReleaseRefusal(releaseTasks.joinToString { it.name })
    }
}

android {
    namespace = "com.aurocopilot.aaos"
    // compileSdk 37: Compose BOM 2026.09 artifacts (runtime 1.12.x) require APIs 37+ at
    // compile time. Independent of minSdk/targetSdk 35 (the Automotive API-35 image).
    compileSdk = 37

    // The chrome switches language at runtime (EN ⇄ UR, ADR-049) from resources inside the app.
    // A bundle split by language would install only the device's language and the in-app toggle
    // would then find no Urdu strings — so every language ships in every install (fully offline).
    bundle {
        language {
            enableSplit = false
        }
    }

    defaultConfig {
        applicationId = "com.aurocopilot.aaos"
        // The Automotive API-35 image is the dev rung (ADR-029); a head-unit build (ADR-100, the user's
        // "Android 12+") runs on Android 12 and later; an INFO_ONLY infotainment build (ADR-135) runs on
        // Android 10 and later. PLATFORM and SIMULATED are unchanged at 35.
        minSdk = when (resolvedVehicleSource) {
            // ACR-H5 (ADR-137): the OBD head-unit build follows INFO_ONLY down to Android 10, with the legacy
            // Bluetooth permission below Android 12 (src/obdLegacyBluetooth, merged below).
            "OBD_ADAPTER" -> 29
            "INFO_ONLY" -> 29
            else -> 35
        }
        targetSdk = 35
        // ADR-140: the head-unit builds opt out of Android 15's enforced edge-to-edge (see values-v35/themes.xml).
        manifestPlaceholders["shellTheme"] = when (resolvedVehicleSource) {
            "OBD_ADAPTER", "INFO_ONLY" -> "@style/Theme.AuroCopilot.HeadUnit"
            else -> "@style/Theme.AuroCopilot"
        }
        // Rung 22 (ADR-038): the version stops being the Sprint-16 placeholder and becomes
        // sprint-derived. versionCode tracks the sprint number so an upgrade is monotonic and
        // a bug report names the rung it came from; the app is still pre-1.0 by design (no
        // rung in the ladder claims production readiness, and rung 27 is what would).
        //
        // Rung 27 (ADR-046 D1): bumped to 27 because THIS rung's evidence is the installed
        // artifact's own behaviour — the device proofs and the committed §28 transcript name
        // the rung they were measured on, and `versionCode` is how the transcript does that.
        // (Rungs 23–26 changed no shell code, which is why the number sat at 22.)
        versionCode = 27
        versionName = "0.1.0-sprint27"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // P13/P14 (ADR-060, ADR-061): the transport facts the shell passes to the composition
        // root. Defaults keep the deterministic fake — a build that names nothing is
        // byte-identical to the artifact rungs 12–28 shipped.
        buildConfigField("String", "SLM_BINDING", "\"$resolvedSlmBinding\"")
        buildConfigField("String", "ASR_BINDING", "\"$resolvedAsrBinding\"")
        // ADR-150: the wake-word engine this build carries (OFF or SHERPA_KWS).
        buildConfigField("String", "WAKE_WORD", "\"$resolvedWakeWord\"")
        buildConfigField("String", "VEHICLE_SOURCE", "\"$resolvedVehicleSource\"")
        buildConfigField("String", "SIM_SCENARIO", "\"$resolvedSimScenario\"")
        // ADR-136: the bench test mode opt-in (debug only — the release block pins it false).
        buildConfigField("boolean", "BENCH_MODE", "$benchMode")
        // Plan Phase 2: the side-loaded model FILE NAME for IN_PROCESS_GGUF (blank = the engine's
        // measured default). A bare file name only — it always resolves under files/models/.
        buildConfigField("String", "SLM_MODEL_FILE", "\"${(findProperty("aaos.slmModelFile") as String? ?: "").substringAfterLast('/').substringAfterLast('\\')}\"")
        // ACR-H6 (ADR-140): the same for -Paaos.asrBinding=IN_PROCESS_WHISPER (blank = ggml-small-urdu-cs-round4-q5_1.bin, ADR-160).
        buildConfigField("String", "ASR_MODEL_FILE", "\"${(findProperty("aaos.asrModelFile") as String? ?: "").substringAfterLast('/').substringAfterLast('\\')}\"")
        // Empty means "use the transport's own default"; a non-empty value is the loopback
        // endpoint the caller started. Never a source literal (ADR-046 D8).
        buildConfigField("String", "SLM_BASE_URL", "\"${findProperty("aaos.slmBaseUrl") ?: ""}\"")
        buildConfigField("String", "ASR_BASE_URL", "\"${findProperty("aaos.asrBaseUrl") ?: ""}\"")
    }

    /**
     * Rung 22 (ADR-038): a REAL release signing configuration, with no key committed.
     *
     * Resolution order: an explicit `aaos.release.*` Gradle property (or `AAOS_RELEASE_*`
     * environment variable) when one is supplied, otherwise the local debug keystore that AGP
     * already maintains. The fallback is the point: it makes `assembleRelease` runnable on a
     * dev host and in CI without secrets, which is what the rung's evidence requires, and it
     * keeps a distribution key out of the repository entirely (Phase 0.5 §22's never-log /
     * never-commit discipline). A debug-signed release artifact is NOT distributable, and
     * nothing here should be read as a deployment path.
     *
     * Taking the fallback is **announced, never silent** (the same principle as the fail-closed
     * invariants: an unknown authorization state must not resolve quietly to a usable one). A
     * release build that produced a debug-signed artifact without a word is exactly the fail-open
     * shape this platform bans elsewhere, so the fallback warns on every build that takes it.
     */
    signingConfigs {
        create("release") {
            val configuredStore = (findProperty("aaos.release.storeFile") as String?)
                ?: System.getenv("AAOS_RELEASE_STORE_FILE")
            if (configuredStore != null) {
                storeFile = file(configuredStore)
                storePassword = (findProperty("aaos.release.storePassword") as String?)
                    ?: System.getenv("AAOS_RELEASE_STORE_PASSWORD")
                keyAlias = (findProperty("aaos.release.keyAlias") as String?)
                    ?: System.getenv("AAOS_RELEASE_KEY_ALIAS")
                keyPassword = (findProperty("aaos.release.keyPassword") as String?)
                    ?: System.getenv("AAOS_RELEASE_KEY_PASSWORD")
            } else {
                buildLogger.warn(
                    "aaos-shell: no aaos.release.storeFile / AAOS_RELEASE_STORE_FILE supplied — " +
                        "signing the release variant with the LOCAL DEBUG KEY. The artifact is " +
                        "installable for on-device proof and is NOT distributable; supply the " +
                        "aaos.release.* properties (or AAOS_RELEASE_* env vars) for a real release. " +
                        "No distribution key is ever committed (ADR-038 D5).",
                )
                storeFile = file("${System.getProperty("user.home")}/.android/debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    /**
     * Rung 22 (ADR-038): two real build types.
     *
     * Release runs R8 with resource shrinking. R8 lands at rung 22 rather than at the end
     * because minification failures are cheapest to diagnose while the reflective/codec surface
     * is still small — the same reason ADR-036 D5 gives for putting packaging here at all. The
     * device proof in this rung uses the DEBUG install; the release artifact's requirement is
     * that it assembles and runs under R8, not that it is the artifact under test.
     */
    buildTypes {
        getByName("debug") {
            // Deliberately no applicationIdSuffix: the instrumented tests and the manual
            // emulator loop install one package id, so a debug/release mix-up cannot present as
            // a passing test against the wrong variant.
            applicationIdSuffix = null
        }
        getByName("release") {
            // Plan Phase 5 (guardian review, finding 2): a RELEASE artifact always reads the real
            // vehicle. The simulator owns its own driving state (PARKED ~2 min of every loop), so
            // on a real head unit a simulated release would relax the in-app driving lock while
            // the car moves. The simulator is a debug/demo instrument; asking for it here is
            // overridden, and said so on every build that asks.
            // ADR-100: a head-unit (OBD_ADAPTER) release reads the real car too, so it stays OBD_ADAPTER;
            // only the simulator is overridden.
            if (resolvedVehicleSource == "SIMULATED") {
                buildLogger.warn(
                    "aaos-shell: aaos.vehicleSource=SIMULATED applies to DEBUG only — " +
                        "the release variant reads the real vehicle (PLATFORM).",
                )
            }
            // ADR-135: an INFO_ONLY release stays INFO_ONLY — it reads no vehicle and simulates nothing, so
            // there is no real vehicle for it to be overridden to (a PLATFORM release cannot run on its
            // Android 10 target anyway: minSdk 35 and no CarService).
            val releaseSource = when (resolvedVehicleSource) {
                "OBD_ADAPTER", "INFO_ONLY" -> resolvedVehicleSource
                else -> "PLATFORM"
            }
            buildConfigField("String", "VEHICLE_SOURCE", "\"$releaseSource\"")
            // Guardian (2026-10-11): the scenario is inert without the simulator; pinned anyway so
            // the release BuildConfig states nothing a release cannot do.
            buildConfigField("String", "SIM_SCENARIO", "\"STANDARD\"")
            // ADR-136: a release never carries bench test mode, whatever was asked.
            buildConfigField("boolean", "BENCH_MODE", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    // ACR-I1 (ADR-101, the user's decision 2026-10-23): the LLAMA_SERVER_DEVICE binding talks HTTP
    // to a llama-server, and Android refuses every socket without INTERNET — so that binding could
    // never reach its server (cloud run 39946200055: AI_ERROR in 188 ms). The permission and a
    // loopback-only cleartext config are merged into the DEBUG variant of a build that selects this
    // binding, and nowhere else: src/main, every release and every other binding stay offline.
    if (resolvedSlmBinding == "LLAMA_SERVER_DEVICE") {
        // INTERNET itself is not host-limited (only cleartext is), so the build refuses any
        // configured model/ASR URL whose host is not loopback or the emulator's host: the opt-in
        // can reach a LOCAL server and nothing else (guardian review of ADR-101).
        val loopbackHosts = setOf("10.0.2.2", "127.0.0.1", "localhost")
        listOf("aaos.slmBaseUrl", "aaos.asrBaseUrl").forEach { name ->
            val url = (findProperty(name) as String?)?.trim().orEmpty()
            if (url.isNotEmpty()) {
                val host = runCatching { URI(url).host }.getOrNull()
                if (host !in loopbackHosts) {
                    throw GradleException(
                        "$name='$url' is not a loopback/emulator-host URL — under ACR-I1 the network " +
                            "binding may reach only ${loopbackHosts.joinToString(", ")}.",
                    )
                }
            }
        }
        sourceSets.getByName("debug") {
            manifest.srcFile("src/llamaServerDevice/AndroidManifest.xml")
            res.srcDir("src/llamaServerDevice/res")
        }
        buildLogger.lifecycle(
            "aaos-shell: aaos.slmBinding=LLAMA_SERVER_DEVICE — the DEBUG variant gains INTERNET " +
                "(loopback cleartext only, ACR-I1); the release variant stays offline and cannot reach the server.",
        )
    }

    // ADR-107: the spoken corpus (eval/audio) rides in the TEST apk only, for PlatformAsrAudioDeviceTest.
    // ADR-150: one of two factories; only the SHERPA_KWS one names the engine's classes.
    sourceSets.getByName("main") {
        kotlin.srcDir(if (resolvedWakeWord == "SHERPA_KWS") "src/wakeWordSherpa/kotlin" else "src/wakeWordOff/kotlin")
    }
    sourceSets.getByName("androidTest") {
        // ADR-135: an INFO_ONLY build has minSdk 29, where DEX cannot hold the spaces in the shared device tests'
        // names. So its device-test APK is built from its own folder only, whose names are DEX-035-safe
        // (DeviceTestNameDexGuardTest checks both rules). Every other build keeps the shared folder.
        // Helpers both use (no spaced names) live in src/androidTestShared.
        val deviceTestDirs = if (resolvedVehicleSource == "INFO_ONLY") {
            listOf("src/androidTestInfoOnly/kotlin", "src/androidTestShared/kotlin")
        } else {
            listOf("src/androidTest/kotlin", "src/androidTestShared/kotlin")
        }
        java.setSrcDirs(deviceTestDirs)
        kotlin.setSrcDirs(deviceTestDirs)
        assets.srcDir("../eval/audio")
        // ADR-129: the rows RoutingEvalDeviceTest measures on the emulator.
        assets.srcDir("../eval/routing")
    }

    testOptions {
        // The instrumented rung's results are reported separately and never folded into the
        // JVM gate's count (ADR-036 D3): an on-device test is evidence, not a unit test.
        //
        // Rung 27 (ADR-046 D3): per-test wall-clock bounds are declared on the @Test methods
        // themselves (`timeout = ...`), NOT here. The `execution = ORCHESTRATOR` form would
        // isolate each test in its own process — attractive, since the first device run of
        // this suite stalled for ~16 minutes with the app alive and the log idle, and the
        // only way out was killing the invocation, which left no result artifact at all —
        // but it requires the androidx.test orchestrator dependency, which rung 27 does not
        // otherwise need. A bound that costs no new dependency and is visible at the test
        // that needs it is the smaller change. NOTE: a timeout converts "no result" into "a
        // result"; it never proves a test was hung rather than merely slow, and it is never
        // a pass.
        animationsDisabled = true
        // ADR-136 (CI verification): the JVM tests learn which vehicle source and bench flag THIS build was
        // asked for, so they assert "BuildConfig is exactly what was requested" in every configuration —
        // instead of a default-build assertion that fails by design on an INFO_ONLY or bench run and so
        // trains everyone to ignore a red test. Test JVM only: nothing here reaches the app.
        // ADR-143: host renders of the Copilot screen (Robolectric + Roborazzi, TEST scope only, as :ui-analytics
        // has since ADR-076). Renders land in build/outputs/roborazzi; `-Paaos.renders=false` skips the images.
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("roborazzi.test.record", (findProperty("aaos.renders") ?: "true").toString())
            it.systemProperty("roborazzi.outputDir", layout.buildDirectory.dir("outputs/roborazzi").get().asFile.path)
            it.maxHeapSize = "1g"
            it.systemProperty("aaos.test.vehicleSourceRequested", (findProperty("aaos.vehicleSource") as String?) ?: "")
            it.systemProperty("aaos.test.benchModeRequested", (findProperty("aaos.benchMode") as String?) ?: "")
        }
    }

    // Plan Phase 2 (J-1): the in-process engine's native library — llama.cpp (third_party/
    // llama.cpp, a submodule pinned to a release tag) plus a small JNI bridge. Built ONLY when the
    // build selects IN_PROCESS_GGUF: every other build (the default FAKE one, the JVM gate, the
    // device proofs) stays free of a 15-minute C++ compile and of the native dependency. The
    // binding and its library travel together, so a build can never select the engine without
    // packaging it (and a build that packaged nothing states NATIVE_ENGINE_ABSENT at the turn).
    if (resolvedSlmBinding == "IN_PROCESS_GGUF") {
        ndkVersion = "28.2.13676358"
        defaultConfig {
            // ADR-130: CI builds only the emulator's ABI, because llama.cpp is minutes per ABI.
            ndk { abiFilters += (findProperty("aaos.slmAbi") as String?)?.let(::listOf) ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release")
                }
            }
        }
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.31.6"
            }
        }
        // The engine looks for its per-chip CPU libraries as files beside its own, so they must be unpacked at install.
        packaging { jniLibs { useLegacyPackaging = true } }
    }

    if (resolvedAsrBinding == "IN_PROCESS_WHISPER") {
        // 2026-12-29: the speech engine's per-chip CPU libraries are chosen from files too.
        packaging { jniLibs { useLegacyPackaging = true } }
    }

    // ACR-H6 (ADR-140): both native engines ship libc++_shared from the same NDK; one copy is packaged.
    packaging {
        jniLibs {
            pickFirsts += "**/libc++_shared.so"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // P13 (ADR-060): buildConfig supplies the transport seam above; it is new to this module
    // and changes no dependency, no source set and no module edge.
    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // The portable composition root (ADR-029 D1): the shell CONSTRUCTS AuroCopilotGraph
    // with the real AAOS rung; every frozen layer comes through :app's transitive deps.
    implementation(project(":app"))
    // ACR-H6 (ADR-140): the native speech engine, only for the build that selects it.
    if (resolvedAsrBinding == "IN_PROCESS_WHISPER") {
        implementation(project(":whisper-native"))
    }
    // ADR-150: the keyword spotter's AAR, only for the build that selects it.
    if (resolvedWakeWord == "SHERPA_KWS") {
        implementation(files(sherpaOnnxAar).builtBy(fetchSherpaOnnx))
    }
    implementation(project(":vehicle-integration"))
    implementation(project(":ui"))
    // Sprint 30: UI analytics module — Compose-for-Automotive vehicle telemetry cards
    implementation(project(":ui-analytics"))
    // The shell CONSTRUCTS the analytics state holder from the graph's ports
    // (DefaultAnalyticsUiState's constructor takes VehicleRepository/VehicleDataProvider),
    // so the analytics PORT types must be on this module's compile classpath — same
    // downward, android.car-free edge as :ui above (freeze principle 8 is unaffected:
    // :domain-analytics is pure Kotlin with no vehicle API).
    implementation(project(":domain-analytics"))

    // Compose via the BOM; the shell is a deliberately thin L1 surface (ADR-029 D4).
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)

    // NO android.car on this module's classpath — deliberately. The shell binds the real
    // CarService rung through `:vehicle-integration`'s `aaosVehicleAdapterFromContext`,
    // which returns `:domain`'s VehicleAdapter port and consumes android.car entirely
    // inside that module (Phase 0.2 Part 27 / ADR-010: :vehicle-integration is the ONLY
    // module allowed to depend on android.car; freeze principle 8). The android.car jar
    // pulled from the runtime image (ADR-029 D3) therefore has no consumer here — see the
    // ADR-029 amendment note on why the compileOnly dependency was dropped.
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test.junit)
    // ADR-143: host renders of the Copilot screen. TEST scope only: the APK's dependency set is unchanged.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)

    // Rung 22 (ADR-038): the instrumented harness. `androidx.test:core` supplies
    // `ActivityScenario` (the shell's launch proof); the Compose test artifact supplies
    // `createAndroidComposeRule`, which is the ONLY way to assert on rendered text — a Compose
    // surface is one AndroidComposeView to Espresso, so view matchers cannot see it.
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    // Rung 27 (ADR-046 D5): GrantPermissionRule. The audio proofs drive the REAL bindings,
    // and the production app does not yet request RECORD_AUDIO at runtime (a named remaining
    // gap), so the harness grants it explicitly rather than letting a missing runtime grant
    // masquerade as a broken audio binding. TEST-ONLY: no production dependency set changes.
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    // Rung 27: the instrumented audio proofs drive :app's real bindings (AndroidAudioCapture,
    // AndroidAudioTrackSpeaker, AndroidPlatformTts), whose signatures and returned values are
    // :voice port types. :voice reaches this module only as a hidden transitive of :app
    // (`implementation` inside `implementation`), which is runtime-only — so the ANDROIDTEST
    // source set names it directly. TEST-ONLY scope: every production dependency set is
    // unchanged (:aaos-shell's production surface still names no :voice type — ADR-045 D1's
    // boundary stands; this is the rung-22 harness adding its own fixtures, not an edge move).
    androidTestImplementation(project(":voice"))
}

// ADR-101: on a fresh machine the release fallback's key does not exist yet — AGP creates
// ~/.android/debug.keystore in validateSigningDebug, so a clean `assembleRelease` failed with
// "Keystore file ... not found" (cloud run 39954702502). When release signs with that key, it now
// validates the debug signing first, which creates the keystore if it is missing. A configured
// release keystore is untouched by this.
val releaseSignsWithDebugKey =
    (findProperty("aaos.release.storeFile") as String? ?: System.getenv("AAOS_RELEASE_STORE_FILE")) == null
if (releaseSignsWithDebugKey) {
    tasks.matching { it.name == "validateSigningRelease" }.configureEach {
        dependsOn("validateSigningDebug")
    }
}

// ACR-H5 (ADR-137): only the OBD_ADAPTER build declares the legacy BLUETOOTH permission (maxSdkVersion 30), so no other
// build, INFO_ONLY included, gains a permission it never uses.
if (resolvedVehicleSource == "OBD_ADAPTER") {
    androidComponents {
        onVariants { variant ->
            variant.sources.manifests.addStaticManifestFile("src/obdLegacyBluetooth/AndroidManifest.xml")
        }
    }
}
