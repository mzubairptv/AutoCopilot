import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Phase 0.2 Part 27: :rag (L4 knowledge half) holds the local knowledge/retrieval
// pipeline (Phase 0.4 §3–§10): document store, chunker, embedding-provider port,
// lexical (BM25) + local vector index, hybrid retrieval with candidate fusion,
// reranker port, and the RAG orchestrator. Fully local: retrieval runs on-device over a
// local corpus (Phase 0.4 §19; ADR-005/freeze rule 8: no network, no cloud dependency);
// the embedding model sits behind a port that fails closed when unbound (same pattern as
// :agent's OnDeviceSlmProvider; model selection stays OPEN per Phase 0.4 §27).
//
// Depends on :domain only (Part 27); no Android, no vector/RAG framework dependency —
// lexical and vector search are implemented locally in this module.
//
// Sprint 5 scope (roadmap §23).
//
// `api` for :domain: the orchestrator surface uses :domain wire conventions
// (schemaVersion), so consumers (:agent per Part 27) need them on the compile classpath.
dependencies {
    api(project(":domain"))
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
