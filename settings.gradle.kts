pluginManagement {
    repositories {
        // Needed by later sprints (vehicle-integration / AAOS); unused until AGP is applied.
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AuroCopilot"

include(":domain")
// Post-Sprint-27 extension rung: analytics PORTS and models — MetricDescriptor/MetricValue,
// VehicleDataProvider, VehicleRepository, AnalyticsEngine, TripSummary, DrivingScore.
// Depends on :domain only; the UI and the agent both consume these interfaces.
include(":domain-analytics")
include(":testing")
// Phase 0.2 Part 27: :tooling (L5 — Tool/Action) holds the deterministic tool protocol
// (Sprint 2, roadmap §20): frozen MVP Tool Catalog (spec §3.1), Tool Registry, Intent
// Validator, Command Lifecycle (spec §13.1), and mock SLM output. Depends on :domain only.
include(":tooling")
// Phase 0.2 Part 27: :vehicle-integration (L8) holds the VehicleAdapter implementations
// (Mock/AAOS/OEM). Created in Sprint 1 with the pure-Kotlin MockVehicleAdapter only;
// the android.car-dependent AAOSVehicleAdapter is Sprint 3 scope (roadmap §21).
include(":vehicle-integration")
// Post-Sprint-27 extension rung: analytics IMPLEMENTATIONS — AdapterVehicleDataProvider
// (capability-driven discovery over the :domain VehicleAdapter port), InMemoryVehicleRepository
// (bounded history + movement-defined trips), DeterministicAnalyticsEngine (formulas, driving
// score), JsonTripHistoryStore, TelemetryCollector. Pure JVM, depends on :domain and
// :domain-analytics only — no :vehicle-integration edge, no android.car anywhere here.
include(":vehicle-integration-analytics")
// Phase 0.2 Part 27: :agent (L3 — Agent/Conversation) holds the conversation manager,
// context assembler, model runtime (LocalModelProvider port per spec §12), and the
// structured-generation path. Sprint 4 scope (roadmap §22). Depends on :tooling and
// :domain, plus (Sprint 5, roadmap §23) :memory and :rag per Part 27's dependency map;
// it must never depend on :vehicle-integration. The Sprint 4 "classpath" note is
// superseded: :memory/:rag are now on the classpath and Part 27 always allowed the edge.
include(":agent")
// Post-Sprint-27 extension rung: the agent-facing analytics surface — AnalyticsQueries (typed
// deterministic answers for the agent) and AnalyticsToolDefinitions (frozen-shape tool
// DEFINITIONS; registration is ACR-gated on the frozen eight-tool catalog, spec §3.1).
// Depends on :agent, :tooling, :domain, :domain-analytics; no :vehicle-integration edge.
include(":agent-analytics")
// Post-Sprint-27 extension rung: the analytics DASHBOARD — Compose components and the UI
// state holder over the analytics ports (overview, current metrics, trips, charts, insights,
// health; EN/UR resources; driving-mode-aware). Depends on :domain-analytics and :ui only —
// the cards never touch a vehicle API. Consumed by :aaos-shell (ADR-046 collapsed-by-default).
include(":ui-analytics")
// Phase 0.2 Part 27: :memory (L4 memory half) holds the FOUR structured stores (Phase 0.4
// §11–§15: conversation, user preference, vehicle, agentic) behind their own ports with
// distinct lifecycles — memory is NOT RAG (Phase 0 Refinement §17). Sprint 5 scope
// (roadmap §23). Depends on :domain only.
include(":memory")
// Phase 0.2 Part 27: :rag (L4 knowledge half) holds the local knowledge pipeline
// (Phase 0.4 §3–§10: document store, chunker, lexical+vector hybrid retrieval, reranker,
// RAG orchestrator). Sprint 5 scope (roadmap §23). Depends on :domain only.
include(":rag")
// Phase 0.2 Part 27: :voice (L2 — Interaction/Voice) holds the voice subsystem (Phase 0.3
// §2.1): audio capture, VAD, push-to-talk, streaming ASR, language ID, TTS, and the L2
// voice-session lifecycle. Sprint 6 scope (roadmap §24; ADR-020). Depends on :agent's turn
// API only (the VoiceTurnProcessor seam); realizes spec §11 voice shapes in-module.
include(":voice")
// Phase 0.2 Part 27: :safety (L6 — Safety/Security) is the frozen-but-unbuilt home of the
// deterministic security/privacy machinery that owns no module today (Phase 0.5 §22/§23
// security-event audit + content policy, §20 Diagnostics control scope, §21 at-rest seam).
// Sprint 8 scope (roadmap §26; ADR-021 D1). Depends on :domain only (Part 27); pure JVM;
// never depends on :vehicle-integration. Consumers per ADR-021 D2: the deterministic gates
// in :tooling (CommandLifecycleTracker) and :agent (decode/model/graph boundaries).
include(":safety")
// Phase 0.2 Part 27: :ui (L1 — Presentation) is the thin presentation state/event layer
// (ADR-025 D1): screen state mapped from the pinned §10 turn shapes + the AAOS shell port
// (UiHost) the future Compose-for-Automotive module implements. Sprint 12 scope
// (ADR-025). Depends on :agent ONLY (Part 27: read-only surfaces; never
// :vehicle-integration directly). Pure JVM — no AGP until the shell rung.
include(":ui")
// Phase 0.2 Part 27: :app is the composition root — "thin entry point, DI wiring, nothing
// else" (freeze §3 / Part 27). Sprint 12 scope (ADR-025): constructor-wires the entire
// frozen graph with every model-backed port bound to its deterministic fake (D2), exposes
// the wiring as a constructible graph factory, and carries the §28 16-scenario runnable
// demo (D3). Pure JVM this sprint — no Android dependency, no AGP (D4).
include(":app")
// Sprint 16 (ADR-029): the AAOS shell rung — a thin Android ENTRY module that constructs
// AuroCopilotGraph (the portable factory in :app) on the REAL CarService rung and renders
// the :ui presentation state in Compose. Two-tier composition: :aaos-shell -> :app ->
// everything; no production module depends on :aaos-shell. AGP is applied ONLY here.
include(":aaos-shell")

// ACR-H6 (ADR-140): whisper.cpp's native library, alone in its module because it bundles a different ggml from llama.cpp under the
// same CMake target names. No Kotlin. Consumed by :aaos-shell only when aaos.asrBinding=IN_PROCESS_WHISPER.
include(":whisper-native")
