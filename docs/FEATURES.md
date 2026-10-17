# Feature inventory — AAOS AI Platform

**Status: living document.** This is the map of *what exists in the tree*: each feature area, the
module that owns it, where to start reading, and where its tests live. The *timeline* — which rung
landed when, and why — lives in `GETTING_STARTED.md` §1 and `docs/adr/ADR_INDEX.md`; this file never
replaces those. When a rung lands, add or update its row here.

Where this file and an accepted ADR disagree, the ADR wins. Module dependency direction is mapped
in `.claude/skills/aaos-architecture/SKILL.md` (mirrored into every host); wire shapes are pinned in
`docs/architecture/INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`.

Conventions used below:

- **Tests** named as the module's suite(s); every pure-JVM module keeps its tests in
  `<module>/src/test/`, while the Android shell additionally has instrumented proofs in
  `aaos-shell/src/androidTest/` (run against the API-35 automotive image).
- **Entry point** names the file a reader should open first, not the whole file list.

## Core platform

| Area | What it does | Module(s) | Entry point | Tests |
|---|---|---|---|---|
| Domain model & wire contracts | Vehicle state/command/result/event/error, Intent/ToolCall/Tool, Context, ConversationTurn, tagged-union `Value`, closed enums, schema versioning | `:domain` | `domain/VehicleState.kt`, `domain/Intent.kt`, `domain/Tool.kt`, `domain/Value.kt`, `domain/Wire.kt` | `:domain:test` |
| Capability discovery | Deterministic capability registry; capability vs. state separation; unit/area metadata | `:domain`, `:vehicle-integration` | `domain/CapabilityRegistry.kt`, `vehicle-integration/aaos/AaosCapabilityCatalog.kt` | `:domain:test`, `:vehicle-integration:test` |
| Policy & verification | Fail-closed policy engine (deny reasons incl. the `DenyReason` taxonomy), verification engine and records — the "no success without verification" chain | `:domain` | `domain/PolicyEngine.kt`, `domain/DenyReason.kt`, `domain/VerificationEngine.kt` | `:domain:test` |
| Tool catalog & command lifecycle | The tool catalog — the frozen 8 MVP tools plus the accepted ninth, read-only `query_vehicle_analytics` (ACR-N1, ADR-087; authorized as a `"*"` group read), registry, raw-utterance intent validation, command lifecycle, `CommandExecutor` (policy → authorize → execute → observe → verify) | `:tooling` | `tooling/MvpToolCatalog.kt`, `tooling/IntentValidator.kt`, `tooling/CommandExecutor.kt`, `tooling/CommandLifecycle.kt` | `:tooling:test` |
| Group reads & confirmations | Capsule/group read execution; §13.2 confirmation correlation (the only approval authority) | `:tooling` | `tooling/GroupReadExecutor.kt`, `tooling/ConfirmationCorrelation.kt` | `:tooling:test` |
| Mock vehicle rung | Pure-Kotlin `VehicleAdapter` used by every deterministic rung and demo | `:vehicle-integration` | `vehicle-integration/MockVehicleAdapter.kt` | `:vehicle-integration:test` |
| Drive simulator (no OBD-II, no VHAL injection) | Deterministic SIMULATED vehicle: a 10-minute scripted loop (park, hard pull-away, cruise, hard stop, idle at a light, second leg, park) with internally consistent speed/RPM/fuel/odometer/gear/ignition/coolant/ambient, 1 Hz continuous samples, DRIVE-not-PARK restricts like AAOS IDLING; climate/audio writes verified against simulated state via the mock. Selected per DEBUG build (`-Paaos.vehicleSource=SIMULATED`, default PLATFORM, unknown values fail the build; RELEASE is always PLATFORM); the graph refuses a simulator bound without the SIMULATED declaration, and a SIMULATED graph keeps its own trip-history file (`*.simulated.json`) so demo trips never load as real history; the binding DECLARES `VehicleDataOrigin.SIMULATED`, which drives the shell's always-on SIMULATED DATA chip and a suffix on every grounded analytics answer. Undeclared graphs label nothing (scored demo unchanged) | `:vehicle-integration`, `:domain-analytics`, `:agent-analytics`, `:app`, `:aaos-shell` | `vehicle-integration/ScriptedDriveVehicleAdapter.kt` | `:vehicle-integration:test` (`ScriptedDriveVehicleAdapterTest`), `:vehicle-integration-analytics:test` (`SimulatedDriveAnalyticsTest` — one trip per loop through the real provider/repository/engine, reproducible), `:app:test` (`SimulatedVehicleWiringTest`) |
| AAOS vehicle rung | The only `android.car` importer: `CarPropertyManager` binding, capability catalog, typed read/subscribe, permission state, Fake VHAL driver, driving-state binding | `:vehicle-integration` | `vehicle-integration/aaos/AaosVehicleAdapter.kt`, `AaosCarConnection.kt`, `AaosUxModeBinding.kt` | `:vehicle-integration:test` (JVM), `aaos-shell` device tests |
| Driving-state awareness | Closed `UxMode { DRIVING, PARKED, UNKNOWN }` read + process-wide transition stream; the shell's driving-mode surface lock derives from it | `:domain`, `:vehicle-integration`, `:ui`, `:aaos-shell` | `domain/UxMode.kt`, `vehicle-integration/aaos/AaosUxModeBinding.kt`, `ui/DrivingSurfaceLock.kt` | `:vehicle-integration:test`, `:ui:test`, `aaos-shell/src/androidTest` |
| Text turn spine | normalize → start turn → context assemble → model → decode/validate → execute → deterministic reply; conversation recording; register resolution | `:agent` | `agent/conversation/CommandTurnProcessor.kt`, `ConversationManager.kt`, `agent/respond/TurnResponder.kt` | `:agent:test` |
| Voice turns & voice pipeline | Push-to-talk capture, VAD, ASR (bindings: scripted FAKE default; loopback `LOCAL_SERVER`; the platform's ON-DEVICE recognizer `PLATFORM_ON_DEVICE`, opt-in, ADR-088), language ID, platform TTS playback, barge-in; voice turns route through the same executor chain; a recognizer failure is stated, never "no speech" | `:agent`, `:voice`, `:app` | `agent/conversation/VoiceTurnProcessor.kt`, `voice/VoiceSession.kt`, `app/voice/PushToTalkControllerFactory.kt`, `app/engine/PlatformOnDeviceAsrInference.kt`, `aaos-shell/AndroidSpeechRecognitionEngine.kt` | `:voice:test`, `:agent:test`, `:app:test` (`PlatformOnDeviceAsrInferenceTest`, `PlatformAsrWiringTest`) |
| Structured SLM generation | `LocalModelProvider`/streaming ports, prompt renderer, grammar-versioned decode, structured parser; transport is a build fact (`SlmBinding`); llama-server/JVM + device-capable bindings | `:agent`, `:app` | `agent/slm/LocalModelProvider.kt`, `agent/slm/StructuredGenerationParser.kt`, `app/engine/LlamaServerInference.kt` | `:agent:test`, `:app:test`, `:app:eval` harnesses |
| In-process model engine (llama.cpp over JNI) | `SlmBinding.IN_PROCESS_GGUF`: llama.cpp (submodule `third_party/llama.cpp`, pinned `b11539`) built into the APK as `libaurocopilot_llm.so` (arm64-v8a + x86_64) only when a build selects that binding; the JNI bridge applies the GGUF's own chat template and llama.cpp's own `json_schema_to_grammar` to the same preamble, response schema and budget as the measured llama-server transport, greedy sampling, output crossing as UTF-8 bytes — same INPUTS; decode parity with the measured transport is unproven until a set-3 run through this path (so it is not a shipped default). The model file is side-loaded (`adb push` to `files/models/`), never in the APK; missing file / missing library / failed load are stated MODEL_FAILURE turns (`InProcessGgufInference.availability()`). Default build stays FAKE. **Not yet run on a device** | `:app/engine`, `:aaos-shell` (CMake + `src/main/cpp`) | `app/engine/InProcessGgufInference.kt`, `aaos-shell/src/main/cpp/aurocopilot_llm.cpp` | `:app:test` (`InProcessGgufInferenceTest`, fake native seam) |
| Model-experiment MCP server (dev tooling) | A stdlib-only local MCP server so an agent can list GGUF models, start/stop a 127.0.0.1 llama-server, run the scored SLM eval (optionally with an EXPERIMENTAL preamble, named `iterx<sha8>`; limited runs tagged `_limitN`), compare every scorecard, and run the knowledge eval. Provenance comes from the real file (size + SHA-256). Registered in `.mcp.json`; never part of the app | `tools/mcp` | `tools/mcp/aaos_eval_mcp.py`, `tools/mcp/README.md` | `python tools/mcp/smoke_test.py [--engine <gguf>]` |
| Context assembly & graph | Spec §9 context pack, context authority, single- and multi-source agent graphs | `:agent` | `agent/context/ContextAssembler.kt`, `agent/graph/MultiSourceAgentGraph.kt` | `:agent:test` |
| Memory (4 stores) | Conversation / preference / vehicle / agentic stores; durable file storage with CRC-checked codec; at-rest encryption; consent-gated persistence (§20); production writers | `:memory`, `:safety`, `:app` | `memory/DurableMemoryStores.kt`, `memory/MemoryPersistence.kt`, `app/memory/MemoryWriters.kt` | `:memory:test`, `:safety:test`, `:app:test` |
| RAG pipeline | Document store, chunker, lexical + vector hybrid retrieval, reranker, corrective retrieval, orchestrator; Open Knowledge Format bundle ingestion (all-or-nothing, idempotent upsert) | `:rag` | `rag/RagOrchestrator.kt`, `rag/HybridRetriever.kt`, `rag/OpenKnowledgeFormat.kt` | `:rag:test` |
| Knowledge bundle (OKF v0.1 Markdown) | The shipped knowledge, authored as an OKF v0.1 directory (Markdown + YAML frontmatter, project profile: closed `type`/`language`/`trust_level`, provenance and "no vehicle-specific claims" rules, resolvable links) and compiled at build time — one section per runtime document, heading path indexed — into the JSON asset the ingestor reads. The asset is golden-checked against the Markdown on every gate | `knowledge/okf/`, `:rag`, `:aaos-shell` asset | `knowledge/okf/index.md`, `rag/OkfMarkdownBundle.kt` | `:rag:test` (`OkfMarkdownBundleTest`), `:app:test` (`ShippedKnowledgeBundleTest`) |
| Knowledge answers | Extractive, cited answers to knowledge questions: a FALLBACK leg after the tool chain (only on model failure / unsupported / not-understood, only for question-shaped text), coverage-gated, abstains explicitly, never quotes suspected injection, appends an escalation line for safety-critical sources; diagnostic codes routed to the code-structure concept. Bound only when an OKF bundle seeds the corpus. Declines live-state and personal-data questions (those stay with the analytics leg). Deterministic chunk ids make answers reproducible (tested). Measured on eval v2 (37 rows): citation accuracy 0.667, abstain rate on unanswerable rows 1.0, live-state probes 2/2 declined | `:agent`, `:app` | `agent/conversation/KnowledgeTurnLeg.kt`, `RagKnowledgeTurnLeg.kt` | `:agent:test` (`RagKnowledgeTurnLegTest`), `:app:test` (`KnowledgeTurnWiringTest`, `KnowledgeAnswerEvalTest`) |
| Safety, audit & privacy | §23 security audit log/events (model failure, policy denial, pipeline faults), content policy, encryption provider | `:safety` | `safety/SecurityAuditLog.kt`, `safety/SecurityEvent.kt`, `safety/AesGcmAtRestEncryption.kt` | `:safety:test` |
| Presentation state | Screen states mapped from the pinned turn shapes, turn-phase machine, push-to-talk controller, denial outcome mapping | `:ui` | `ui/UiState.kt`, `ui/PushToTalkController.kt` | `:ui:test` |
| AAOS shell | Compose-for-Automotive entry: real CarService binding, bilingual chrome (EN/UR + RTL), theme, a11y metadata, mic runtime-permission gate, driving-mode lock, conversation surface, diagnostics, mic/dash/health cards | `:aaos-shell` | `aaos-shell/AuroCopilotActivity.kt`, `AuroCopilotScreen.kt`, `MicPermission.kt` | `:aaos-shell:testDebugUnitTest` + `src/androidTest` device proofs |
| Cockpit frame & System status (plan Phase 6) | A left rail (Copilot / Vehicle / System) around the unchanged conversation surface; offered only while PARKED and nothing actionable is standing (`DrivingSurfaceLock.navigation`, `effectiveDestination`). Vehicle = full-height dashboard; System = status card (declared data origin, driving mode, closed `ModelStatus`, knowledge section count) + §20 memory card + language toggle; both carry the driving badge and the SIMULATED chip. Knowledge answers show their cited sections (`UiReply.sources`); spoken turns are not cited. **Layout floors not re-measured on a device** | `:aaos-shell`, `:ui`, `:app` | `aaos-shell/CockpitScreen.kt` | `:aaos-shell:testDebugUnitTest` (`SystemStatusLabelTest`, `SourcesLabelTest`, `CarPermissionProtectionTest`), `:ui:test` (`UiReplySourcesTest`, `DrivingSurfaceLockTest`); `CockpitDeviceTest` written, not run |
| Composition root & demo | Constructor-wires the whole graph (every provider replaceable), exposes it as a factory; the §28 runnable demo over the deterministic rung | `:app` | `app/AuroCopilotGraph.kt`, `app/demo/DemoRunner.kt` | `:app:test`, demo 16/16 transcript |
| Evaluation & benchmarks | SLM eval harness + scorecard, RAG/embedding eval, ASR benchmark scaffold, SFT notebooks, committed reports | `:app`, `tools`, `docs/evaluation` | `app/eval/RealSlmEvalMain.kt`, `app/eval/AsrBenchmarkScaffold.kt`, `docs/evaluation/EVALUATION_INDEX.md` | eval harness runs; see `EVALUATION_INDEX.md` |

## Analytics (post-Sprint-27 rung)

Analytics is a feature area of its own, deliberately split across four modules so no layer reaches
outside its boundary. It is delivered as a deterministic **turn leg**, a dashboard, and — since
ACR-N1 (ADR-086/087) — ONE read-only catalog tool, `query_vehicle_analytics`, whose `kind` argument
is the twelve closed query kinds. Every answer, whichever path reaches it, is rendered by the same
narrator. Telemetry itself stays additive context, never tools (ADR-070 ACR-E).

| Piece | What it does | Module | Entry point |
|---|---|---|---|
| Ports & models | `MetricDescriptor`/`MetricValue`, `VehicleDataProvider`, `VehicleRepository`, `AnalyticsEngine`, `TripSummary`, `DrivingScore`, `MetricIds`, `UnavailableReasons` | `:domain-analytics` | `domain-analytics/AnalyticsEngine.kt`, `AnalyticsModels.kt` |
| Data plane | Deterministic engine over recorded samples (trips, scores, aggregates), bounded history repository with clock-driven trip ends, JSON trip store, telemetry collector, capability-driven provider over `:domain`'s `VehicleAdapter` port | `:vehicle-integration-analytics` | `DeterministicAnalyticsEngine.kt`, `InMemoryVehicleRepository.kt`, `TelemetryCollector.kt`, `AdapterVehicleDataProvider.kt` |
| Agent surface | Typed queries, closed-set intent matcher (EN / Roman-Urdu / Urdu-script), unit conversions, trip comparison, register texts, the narrator — match → retrieve → narrate with a fact ledger | `:agent-analytics` | `AnalyticsQueries.kt`, `AnalyticsIntentMatcher.kt`, `AnalyticsNarrator.kt`, `Units.kt` |
| Turn leg seam | The port the turn spine consumes: `AnalyticsTurnLeg` + `AnalyticsTurnAnswer`/`AnalyticsFact` (defined in `:agent` so the dependency points inward); a leg fault is audited and falls through to the normal chain | `:agent` | `agent/conversation/AnalyticsTurnLeg.kt`, `CommandTurnProcessor.kt` |
| Dashboard | Compose cards + UI state over the analytics ports (overview, telemetry, trips, charts, score insights, data health), EN/UR resources, driving-mode aware | `:ui-analytics` | `ui-analytics/AnalyticsDashboard.kt`, `AnalyticsUiState.kt` |
| Wiring | `AuroCopilotGraph` constructs the queries + narrator, resolves the unit preference, passes the leg into the turn processor, and the shell renders the dashboard | `:app`, `:aaos-shell` | `app/AuroCopilotGraph.kt`, `aaos-shell/AuroCopilotScreen.kt` |

**Wiring status (stated, not implied):** the narrator is bound through the turn spine and behind
the ninth tool (`AnalyticsQueryToolSource`, bound in `:app`). Routing, as measured on the bound
model (ADR-087): the model decodes analytics questions to `get_vehicle_state`, so the closed matcher
answers a decoded group READ whose words it owns, and answers again at the refusal / model-failure
exits; a model-selected `query_vehicle_analytics` runs the executor path. Writes are never
redirected. Every number in an analytics reply comes from recorded
telemetry or the deterministic engine — the SLM never computes one. Device-measured behaviours of
the analytics pass (powertrain property types, change-driven subscriptions, clock ticks that end
stationary trips, scrollable dashboard) are recorded in the code comments at their binding sites.

## Where do I go for X? (agent quick map)

| Task | Start at |
|---|---|
| Decide where new code belongs / whether an import is allowed | `.claude/skills/aaos-architecture/SKILL.md`, then the freeze doc |
| Add or change a wire type | `docs/architecture/INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` + `.claude/skills/aaos-contract-spec/SKILL.md` |
| Add a vehicle property / capability | `vehicle-integration/aaos/AaosCapabilityCatalog.kt` + `MetricBindings` in `:vehicle-integration-analytics` (analytics-facing) + the boundary checklist in the port skills |
| Add an analytics question | `AnalyticsQueryKind` + `AnalyticsIntentMatcher` (closed tables) + the narrator branch + `MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS` (pinned equal by `AnalyticsQueryToolSourceTest`) — a new KIND, never a new tool |
| Change reply wording | `agent/respond/TurnResponder.kt` or `agent-analytics/AnalyticsRegisterTexts.kt` (per register); keep chrome in resources |
| Touch memory persistence | `:memory` durability path + `MemoryPersistence` consent controls |
| Add a UI surface | `:ui-analytics` / `:aaos-shell`; check the layout floors and string-resource guards first |
| Run the loop for the next rung | `.claude/skills/aaos-sprint/SKILL.md` + the rung's ADR (`docs/adr/`) |
