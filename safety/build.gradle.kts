import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Phase 0.2 Part 27: :safety (L6 — Safety/Security) depends on :domain ONLY. It holds the
// Phase 0.5 deterministic security/privacy machinery that owns no module today: the §23
// security-event audit (closed §23 vocabulary + bounded, privacy-aware audit log), the §22
// privacy-preserving content policy, the §20 Diagnostics control scope (view/reset over the
// bounded audit store), and the §21 at-rest-encryption SEAM (the crypto implementation itself
// is Phase 0.5 §28 OPEN — EXPERIMENT REQUIRED, never claimed here).
//
// Sprint 8 scope (roadmap §26; ADR-021 D1/D2): created frozen-but-unbuilt; consumers per
// ADR-021 D2 are the deterministic gates in :tooling (CommandLifecycleTracker —
// replay/expiry refusals) and :agent (SlmOutputDecoder decode rejection, VoiceTurnProcessor
// model failure, DeterministicGraphRunner terminals). :domain never depends on :safety (the
// edge would cycle) — PolicyEngine/VerificationEngine denials are audited by their callers.
// No Android, no LangGraph, no :vehicle-integration: this module is pure JVM like :domain.
//
// `api` for :domain: the SecurityEvent shape references :domain's ErrorType closed taxonomy,
// so consumers need :domain on the compile classpath (and :safety's own public surface
// exposes :domain types through it).
dependencies {
    api(project(":domain"))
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
