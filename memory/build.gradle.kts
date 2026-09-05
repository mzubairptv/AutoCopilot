import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Phase 0.2 Part 27: :memory (L4 memory half) holds the four structured memory stores
// (conversation, user preference, vehicle, agentic) behind separate ports — Phase 0.4
// §11–§15 and Phase 0 Refinement §17: memory is NOT RAG, the stores are separate systems
// with distinct lifecycles (Phase 0.4 §18), and none of them is a vector database.
// Depends on :domain only (Part 27); no Android, no RAG framework, no SLM.
//
// Sprint 5 scope (roadmap §23): the four stores + retention/deletion seams (Phase 0.4
// §20 baseline), each independently constructible in tests.
//
// `api` for :domain: the store ports' signatures use :domain types (Value), so consumers
// (:agent per Part 27) need them on the compile classpath.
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
