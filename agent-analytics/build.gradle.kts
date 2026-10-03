import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Post-Sprint-27 extension rung: the agent-facing analytics surface — the deterministic
// query API ([AnalyticsQueries]) and the ACR-gated tool definitions. Depends on :agent for
// the turn-layer types it will eventually serve, :tooling for the frozen Tool shapes, and
// :domain-analytics for the telemetry ports. No :vehicle-integration edge (Part 27).
dependencies {
    implementation(project(":agent"))
    implementation(project(":tooling"))
    implementation(project(":domain"))
    implementation(project(":domain-analytics"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlin.test)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// Keep the Kotlin target aligned with the Java compile tasks (17), same check the
// other JVM modules carry (see :domain note).
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
