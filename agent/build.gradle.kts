import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Phase 0.2 Part 27: :agent (L3) holds the conversation manager, the context assembler,
// the model runtime, (later) the planner, tool selector, and response generator. It
// depends on :tooling (L5 Intent Validator — the deterministic gate for SLM output) and
// :domain; it must NEVER depend on :vehicle-integration (Part 27: the SLM side reaches
// the vehicle only through :domain ports) and stays Android-free (freeze principle 9:
// fully local; Part 26: L3 runs on the JVM test rungs).
//
// Sprint 4 scope (roadmap §22): local SLM provider (LocalModelProvider port per contract
// spec §12 + deterministic fake + fail-closed on-device shell), structured generation
// (SLM text -> validated Intent/ToolCall via the Sprint 2 IntentValidator), context
// assembly (ContextPack per spec §9 — vehicle state, conversation history, capabilities;
// NO RAG yet — Sprint 5), and the conversation manager (ConversationTurn lifecycle per
// spec §10).
//
// `api` for :domain and :tooling: :agent's public surface (the LocalModelProvider port,
// the structured-generation results, the turn API) exposes types from both modules, so
// downstream consumers (:ui/:voice per Part 27, later sprints) need them on their
// compile classpath.
//
// Sprint 5 (roadmap §23): :memory and :rag join per Part 27's dependency map (:agent is
// the only module allowed to depend on BOTH halves of L4). The ContextAssembler's
// named seams are filled through adapter classes defined in :agent, so :memory/:rag
// never need to know :agent exists (all three stay independently constructible).
//
// Sprint 8 (roadmap §26, ADR-021 D2): :safety joins. The L3 decode/model/graph
// boundaries (SlmOutputDecoder decode rejection, VoiceTurnProcessor model failure,
// MultiSourceAgentGraph fail-closed terminals) are §23 emitters into :safety's audit
// port. :safety depends on :domain only; :agent still never depends on :vehicle-integration.
dependencies {
    api(project(":domain"))
    api(project(":tooling"))
    api(project(":safety"))
    api(project(":memory"))
    api(project(":rag"))
    // Flow<PartialToken> is part of the pinned LocalModelProvider port (spec §12); the
    // coroutines type must be visible to consumers of the port.
    api(libs.kotlinx.coroutines.core)
    // Pure-Kotlin JSON decoding of the SLM's structured output envelope (kotlinx.* is
    // the sanctioned third-party family, Phase 0.2 Part 27). Implementation detail of
    // the structured-generation path — not part of :agent's public API.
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
