import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Post-Sprint-27 extension rung: analytics implementations over the analytics PORTS in
// :domain-analytics. Deliberately does NOT depend on :vehicle-integration — the provider
// talks to the :domain VehicleAdapter port, so this module stays a pure-JVM implementation
// that any adapter rung (mock, AAOS, or a test fixture) can back.
dependencies {
    implementation(project(":domain-analytics"))
    implementation(project(":domain"))
    implementation(libs.kotlinx.coroutines.core)
    // Trip-history persistence uses the JsonObject builder API only (no @Serializable
    // annotations on domain types — the wire shapes stay annotation-free, ADR-016).
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.kotlin.test)
    // TEST-ONLY (mirrors :tooling's own testImplementation(project(":vehicle-integration"))):
    // the analytics tests drive the platform's canonical MockVehicleAdapter fixture —
    // scriptable capabilities/values — rather than a private double. The production
    // dependency set keeps the no-:vehicle-integration posture stated above.
    testImplementation(project(":vehicle-integration"))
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
