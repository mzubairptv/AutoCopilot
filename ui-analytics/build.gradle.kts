plugins {
    // AGP 9 provides built-in Kotlin support on Android modules (ADR-029 D2): the kotlin-android
    // plugin must NOT be applied alongside it. Only the Compose compiler plugin is added.
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose.compiler)
}

// Post-Sprint-27 extension rung: the analytics dashboard — Compose components and the UI
// state holder over the analytics PORTS in :domain-analytics. The module reads no vehicle
// API directly and holds no android.car classpath entry; it depends on :ui for the
// driving-surface lock it must honour (ADR-064) and on Compose via the BOM.
android {
    namespace = "com.aurocopilot.ui.analytics"
    compileSdk = 37

    defaultConfig {
        // 31, not 35 (ADR-100): the head-unit build of :aaos-shell runs on Android 12+; the AAOS build
        // still sets 35 itself. A library minSdk may not exceed its consumer's.
        minSdk = 31
        // No targetSdk: AGP 9 libraries have no targetSdk (the consuming app declares it;
        // :aaos-shell sets 35). Only minSdk applies to a library.
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        // Host-side UI validation: Robolectric needs the merged resources to resolve strings and
        // the test-manifest activity. Renders land in build/outputs/roborazzi (never committed
        // over); `-Paaos.renders=false` skips writing images while still running the assertions.
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("roborazzi.test.record", (findProperty("aaos.renders") ?: "true").toString())
            it.systemProperty("roborazzi.outputDir", layout.buildDirectory.dir("outputs/roborazzi").get().asFile.path)
            // ADR-102: `-Paaos.showcase=true` renders the README's animation frames (ReadmeShowcaseHostTest);
            // skipped otherwise, so the normal gate does not spend time drawing them.
            it.systemProperty("aaos.showcase", (findProperty("aaos.showcase") ?: "false").toString())
            it.maxHeapSize = "1g"
        }
    }
}

dependencies {
    implementation(project(":domain-analytics"))
    // The driving-surface lock the dashboard honours is :ui's (ADR-064): one mapping, not a
    // second copy that can drift from the shell's.
    implementation(project(":ui"))

    // Compose via the BOM; foundation/runtime arrive transitively, exactly as they do for
    // :aaos-shell (the shell compiles foundation APIs with only ui/material3 declared).
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)

    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlin.test)
    // AGP's unit-test source set does not auto-resolve kotlin-test's JVM variant to the
    // JUnit4 binding the way a kotlin-jvm module does (same note as :aaos-shell) —
    // `kotlin.test.Test` lives in kotlin-test-junit, declared explicitly here.
    testImplementation(libs.kotlin.test.junit)

    // Host-side UI validation (no emulator): Compose under Robolectric + Roborazzi captures.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
}
