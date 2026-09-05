import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Phase 0.2 Part 27: :tooling (L5 — Tool/Action) depends on :domain and (Sprint 8,
// ADR-021 D2/D3) :safety. It holds the deterministic Sprint 2 pieces (roadmap §20): the
// frozen MVP Tool Catalog (spec §3.1), the Tool Registry, the Intent Validator (schema
// validation, Part 8), the Command Lifecycle (spec §13.1), and the mock SLM output
// fixtures. The production classpath must never gain a :vehicle-integration (or any other
// upstream) dependency — the integration tests use the mock vehicle via the TEST classpath
// only, which does not violate the dependency direction.
//
// :safety joins in Sprint 8 (ADR-021 D2): CommandLifecycleTracker is one of the
// deterministic gates that OBSERVES refusal outcomes (replay/expiry denials) and emits the
// §23 security events into :safety's audit port. `:safety` depends on :domain only; every
// arrow still points toward :domain.
dependencies {
    api(project(":domain"))
    api(project(":safety"))
    testImplementation(libs.kotlin.test)
    // TEST-ONLY: the roadmap §20 integration proof "Intent -> ToolCall -> validation ->
    // policy -> capability -> command" runs against the Sprint 1 MockVehicleAdapter.
    testImplementation(project(":vehicle-integration"))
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
