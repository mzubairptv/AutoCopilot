import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Roadmap §16: :domain must stay at the bottom of the dependency graph and must never
// depend on Android, LangGraph, an SLM, or a RAG framework. kotlinx.* (coroutines,
// serialization) is pure Kotlin and is the only third-party dependency allowed here
// (Phase 0.2 Part 27) — it is exposed as `api` because contract spec §0 pins Flow<T>
// as the stream model and the VehicleAdapter interface (spec §12) publishes Flow<Value>.
dependencies {
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlin.test)
}

// Keep the Java compile tasks aligned with the Kotlin jvmTarget (17) even though Gradle
// itself runs on the Android Studio JBR (21); without this the Kotlin plugin's
// JVM-target consistency check fails (compileJava 21 vs compileKotlin 17).
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
