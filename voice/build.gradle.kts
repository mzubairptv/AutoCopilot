import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Phase 0.2 Part 27: :voice (L2 — Interaction/Voice) holds the voice subsystem
// (Phase 0.3 §2.1): audio capture, VAD, push-to-talk, streaming ASR, language ID, TTS, and
// the L2 voice-session lifecycle. Sprint 6 scope (roadmap §24 — "ASR, TTS, VAD,
// push-to-talk. Then integrate language handling."; ADR-020).
//
// Dependency rule (Part 27, structurally enforced): :voice depends on :agent's turn API
// ONLY — i.e. :agent (which api-exposes :domain/:tooling/:memory/:rag and the coroutines
// Flow type). It must NEVER depend on :vehicle-integration and stays Android-free, exactly
// like :agent: engine bindings (sherpa-onnx-class ASR/TTS/VAD, Phase 0.3 §8 / feasibility
// report) sit behind the provider ports and are selected by benchmark later (roadmap §30.7),
// never in this module's production classpath. Audio capture likewise stays a port with
// deterministic fixtures — hardware capture needs an AAOS app context that does not exist
// yet (MVP is hardware-free per roadmap §29).
//
// `api` for :agent and kotlinx-coroutines: the pinned provider ports (spec §12
// StreamingAsrProvider / TtsProvider) and the voice wire shapes (spec §11) expose Flow and
// :agent/:domain types to consumers of this module.
dependencies {
    api(project(":agent"))
    api(libs.kotlinx.coroutines.core)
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
