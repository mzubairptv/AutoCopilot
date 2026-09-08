import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Phase 0.2 Part 27: :ui (L1 — Presentation) is the thin presentation state/event layer
// (ADR-025 D1): screen state derived from the pinned §10 turn shapes (ConversationTurn /
// VerificationRecord / TurnResponse), plus the UiHost shell port the future AAOS
// Compose-for-Automotive module implements (ADR-025 D4). Sprint 12 renders nothing — the
// demo runner in :app is the "screen" for this sprint.
//
// Dependency rule (Part 27, structurally enforced): :ui depends on :agent ONLY — read-only
// surfaces; it must NEVER depend on :vehicle-integration directly. `api` for :agent: the
// mapper's input types (turn shapes, VerificationRecord, TurnResponse) come from :agent's
// api-exposed surface (:domain/:tooling), so any future shell module implementing :ui's
// port gets them transitively.
dependencies {
    api(project(":agent"))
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