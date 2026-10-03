import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

application {
    // ADR-025 D3: `./gradlew :app:run` drives the §28 demo (DemoMain) and exits 0/1.
    mainClass.set("com.aurocopilot.app.demo.DemoMainKt")
}

// Sprint 15 (ADR-028 D5): forward `aaos.*` system properties from the Gradle CLI to the
// forked run JVM (JavaExec does NOT inherit -D flags by default — without this,
// `./gradlew :app:run -Daaos.demo.slm=llama-server` would silently ignore the opt-in).
tasks.withType<JavaExec>().configureEach {
    systemProperties.putAll(
        System.getProperties()
            .filterKeys { it is String && it.startsWith("aaos.") }
            .mapKeys { it.key as String },
    )
}

// Phase 0.2 Part 27: :app is the composition root — "thin entry point, DI wiring, nothing
// else" (freeze §3 / Part 27). Sprint 12 scope (ADR-025):
//  - D1: constructor-wires the ENTIRE frozen graph (adapter rung, executor chain, agent
//    turn pipeline, voice session, safety audit, memory/RAG, multi-source graph) and
//    exposes it as a plain constructible graph factory (AuroCopilotGraph) so the future
//    AAOS shell module can reuse it;
//  - D2: every model-backed port is bound to its deterministic fake (FakeSlmProvider,
//    FakeStreamingAsrProvider, FakeTtsProvider, HashingEmbeddingProvider) — no engine
//    code, no llama.cpp/LiteRT (Sprint 12 state; scoped by Sprint 15 below);
//  - D3: the §28 16-scenario demo (DemoMain) on the mock-VHAL rung, exiting non-zero on
//    any failure, writing a JSON-lines transcript.
//
// Pure JVM this sprint: NO Android dependency, NO AGP (D4). `:app` is the ONE allowed
// fan-in — it may depend on every module; no other module depends on it.
//
// Sprint 15 (ADR-028): D2's "no engine code" is now scoped honestly — :app carries the
// ENGINE ADAPTER (LlamaServerInference, an OnDeviceLlmInference implementation speaking
// localhost HTTP to a locally-run llama-server; no native dependency, no network beyond
// localhost). The composition-root role is exactly where provider selection belongs
// (freeze principle 10). Core modules (:agent/:domain/...) stay engine-free — pinned by
// the ModuleBoundaryTest boundary guard.
// Rung 25 (ADR-041): `:app` is the Android audio binding's home, and `android.media` is not on a
// plain JVM module's classpath any more than `android.car` is. The binding therefore compiles
// against BUILD-TIME-ONLY stubs in this source set, exactly as :vehicle-integration compiles
// `android.car` against its `carStubs` (ADR-010) — same mechanism, same reason, same guarantee:
// the stubs are attached to the COMPILE classpath only and never packaged, so on a device the
// platform's own `android.media` classes satisfy these symbols at runtime and no stub is loaded.
//
// Every stub method THROWS rather than returning a plausible value: a build-time class that
// quietly returned zero samples would let a packaging mistake present as a working binding.
val mediaStubs = sourceSets.create("mediaStubs") {
    java.srcDirs("src/mediaStubs/java")
}

sourceSets {
    named("main") {
        compileClasspath += mediaStubs.output
    }
}

dependencies {
    implementation(project(":ui"))
    implementation(project(":agent"))
    implementation(project(":tooling"))
    implementation(project(":vehicle-integration"))
    implementation(project(":voice"))
    implementation(project(":safety"))
    implementation(project(":memory"))
    implementation(project(":rag"))
    // Post-Sprint-27 extension rung: the analytics layer. :domain-analytics holds the ports
    // the graph names in its public surface; :vehicle-integration-analytics holds the
    // pure-JVM implementations (provider/repository/engine/trip store); :agent-analytics
    // holds the typed query surface. No new edge into :agent or :tooling is created.
    implementation(project(":domain-analytics"))
    implementation(project(":vehicle-integration-analytics"))
    implementation(project(":agent-analytics"))
    // Pure-Kotlin JSON runtime for the Sprint 15 engine adapter's chat-completion response
    // parsing (kotlinx.* is the sanctioned third-party family, Phase 0.2 Part 27). The
    // core-module JSON decode path (SlmOutputDecoder) already uses this same runtime.
    implementation(libs.kotlinx.serialization.json)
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
