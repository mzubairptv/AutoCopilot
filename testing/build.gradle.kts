import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Keep the Java compile tasks aligned with the Kotlin jvmTarget (17); see :domain note.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Testing sits above :domain in the dependency direction (roadmap §16).
    implementation(project(":domain"))
    implementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test)
}

// The guards in this module (ModuleBoundaryTest, OfflineGuaranteeTest, ShellStringResourceGuardTest,
// ...) READ other modules' sources and build scripts at run time. Declared here as task inputs, or
// Gradle reports the task up to date from a run that predates the change it should judge — which hid
// a dead string resource (shell_conversation_mode_title, ADR-105) until 2026-10-30.
tasks.test {
    inputs.files(
        fileTree(rootDir) {
            include("*/src/**", "*/build.gradle.kts", "settings.gradle.kts", "gradle/libs.versions.toml", ".github/**")
            exclude("**/build/**")
        },
    ).withPropertyName("guardedSources").withPathSensitivity(PathSensitivity.RELATIVE)
}
