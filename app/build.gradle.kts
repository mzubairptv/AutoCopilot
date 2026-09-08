import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application {
    // ADR-025 D3: `./gradlew :app:run` drives the §28 demo (DemoMain) and exits 0/1.
    mainClass.set("com.aurocopilot.app.demo.DemoMainKt")
}

// Phase 0.2 Part 27: :app is the composition root — "thin entry point, DI wiring, nothing
// else" (freeze §3 / Part 27). Sprint 12 scope (ADR-025):
//  - D1: constructor-wires the ENTIRE frozen graph (adapter rung, executor chain, agent
//    turn pipeline, voice session, safety audit, memory/RAG, multi-source graph) and
//    exposes it as a plain constructible graph factory (AuroCopilotGraph) so the future
//    AAOS shell module can reuse it;
//  - D2: every model-backed port is bound to its deterministic fake (FakeSlmProvider,
//    FakeStreamingAsrProvider, FakeTtsProvider, HashingEmbeddingProvider) — no engine
//    code, no llama.cpp/LiteRT; OnDeviceSlmProvider stays untouched;
//  - D3: the §28 16-scenario runnable demo (DemoMain) on the mock-VHAL rung, exiting
//    non-zero on any failure, writing a JSON-lines transcript.
//
// Pure JVM this sprint: NO Android dependency, NO AGP (D4). `:app` is the ONE allowed
// fan-in — it may depend on every module; no other module depends on it.
dependencies {
    implementation(project(":ui"))
    implementation(project(":agent"))
    implementation(project(":tooling"))
    implementation(project(":vehicle-integration"))
    implementation(project(":voice"))
    implementation(project(":safety"))
    implementation(project(":memory"))
    implementation(project(":rag"))
    testImplementation(libs.kotlin.test)
}

// Keep the Java compile tasks aligned with the Kotlin jvmTarget (17); see :domain note.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}