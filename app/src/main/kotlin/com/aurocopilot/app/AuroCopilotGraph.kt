package com.aurocopilot.app

import com.aurocopilot.agent.analytics.AnalyticsNarrator
import com.aurocopilot.agent.analytics.AnalyticsQueries
import com.aurocopilot.agent.analytics.AnalyticsQueryToolSource
import com.aurocopilot.agent.analytics.Units
import com.aurocopilot.agent.conversation.CommandTurnProcessor
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.ConversationRecorder
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.graph.MultiSourceAgentGraph
import com.aurocopilot.agent.graph.PreferenceUserSourceAdapter
import com.aurocopilot.agent.graph.RagKnowledgeSourceAdapter
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.LocalModelProvider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceStreamingInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.app.engine.AndroidAudioCapture
import com.aurocopilot.app.engine.AndroidAudioTrackSpeaker
import com.aurocopilot.app.engine.AndroidKeystoreKeySource
import com.aurocopilot.app.engine.InProcessGgufInference
import com.aurocopilot.app.engine.AndroidPlatformTts
import com.aurocopilot.app.engine.AudioRecordPcmFactory
import com.aurocopilot.app.engine.AudioTrackPcmFactory
import com.aurocopilot.app.engine.FanOutSpeaker
import com.aurocopilot.app.engine.PlatformTtsBinding
import com.aurocopilot.app.engine.SafetyBackedMemoryPayloadCodec
import com.aurocopilot.agent.context.DrivingContextSource
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.app.memory.PreferenceMemoryWriter
import com.aurocopilot.app.memory.VehicleMemoryWriter
import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.app.engine.LlamaServerInferenceDeviceCapable
import com.aurocopilot.app.engine.LocalAsrServerInference
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.memory.ConsentGatedMemoryStorage
import com.aurocopilot.memory.ConversationMemoryStore
import com.aurocopilot.memory.DurableConversationMemoryStore
import com.aurocopilot.memory.DurablePreferenceMemoryStore
import com.aurocopilot.memory.DurableVehicleMemoryStore
import com.aurocopilot.memory.EncryptingMemoryStorage
import com.aurocopilot.memory.FileMemoryStorage
import com.aurocopilot.memory.InMemoryConversationMemoryStore
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.memory.InMemoryVehicleMemoryStore
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.PreferenceMemoryStore
import com.aurocopilot.memory.VehicleMemoryStore
import com.aurocopilot.rag.Chunker
import com.aurocopilot.rag.KnowledgeCorpus
import com.aurocopilot.rag.OpenKnowledgeFormat
import com.aurocopilot.rag.OpenKnowledgeIngestor
import com.aurocopilot.rag.QueryCoverageReranker
import com.aurocopilot.rag.RAGOrchestratorPort
import com.aurocopilot.rag.RagOrchestrator
import com.aurocopilot.rag.OkfMarkdownBundle
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsSource
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import com.aurocopilot.vehicleintegration.obd.ObdLink
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
import com.aurocopilot.agent.conversation.KnowledgeTurnLeg
import com.aurocopilot.agent.conversation.RagKnowledgeTurnLeg
import com.aurocopilot.rag.RawDocument
import com.aurocopilot.rag.TermVectorEmbeddingProvider
import com.aurocopilot.safety.AesGcmEncryptionProvider
import com.aurocopilot.safety.AtRestKeySource
import com.aurocopilot.safety.FileKeySource
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.tooling.CommandExecutor
import com.aurocopilot.tooling.CommandLifecycleTracker
import com.aurocopilot.tooling.ConfirmationCorrelationRegistry
import com.aurocopilot.tooling.ConfirmationExecutor
import com.aurocopilot.tooling.GroupReadExecutor
import com.aurocopilot.tooling.ToolRegistry
import com.aurocopilot.domain.analytics.AnalyticsEngineConfig
import com.aurocopilot.domain.analytics.VehicleRepositoryConfig
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import com.aurocopilot.vehicleintegration.analytics.AdapterVehicleDataProvider
import com.aurocopilot.vehicleintegration.analytics.DeterministicAnalyticsEngine
import com.aurocopilot.vehicleintegration.analytics.InMemoryVehicleRepository
import com.aurocopilot.vehicleintegration.analytics.JsonTripHistoryStore
import com.aurocopilot.vehicleintegration.analytics.PlatformDiagnosticsSource
import com.aurocopilot.vehicleintegration.analytics.ScriptedDiagnosticsSource
import com.aurocopilot.vehicleintegration.analytics.TelemetryCollector
import com.aurocopilot.voice.AudioCaptureProvider
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.EnergyVoiceActivityDetector
import com.aurocopilot.voice.LanguageIdentifier
import com.aurocopilot.voice.OnDeviceAsrProvider
import com.aurocopilot.voice.Speaker
import com.aurocopilot.voice.VoiceSession
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Sprint 24 (ADR-040): name of the at-rest key file inside a durable-memory directory.
 *
 * It lives in the SAME directory as the payloads it protects so the driver's one destructive
 * action — erasing stored memory — removes the ciphertext and its key together (see
 * [AuroCopilotGraph.clearMemoryDirectory]). Two directories would let "erase" leave a usable
 * key behind while claiming the data is gone; and the threat model this custody choice
 * accepts does not distinguish the two locations anyway (ADR-040 states the limit).
 */
private const val AT_REST_KEY_FILE_NAME = "at_rest_key"

/**
 * Sprint 12 composition root (ADR-025 D1/D2): the constructible factory that wires the
 * ENTIRE frozen graph — adapter rung, capability registry, policy/execution chain,
 * agent turn pipeline, voice session, safety audit, memory/RAG stores, multi-source agent
 * graph — with every model-backed port bound to its DETERMINISTIC FAKE (ADR-025 D2):
 *
 * | Port                       | Bound implementation                       |
 * |----------------------------|--------------------------------------------|
 * | `LocalModelProvider`       | `FakeSlmProvider` (scripted; raises on     |
 * |                            | unseen utterances — never guesses)         |
 * | `StreamingAsrProvider`     | `FakeStreamingAsrProvider` — or        |
 * |                            | `OnDeviceAsrProvider` over `LocalAsrServerInference` |
 * |                            | when `asrBinding = LOCAL_SERVER` (P14, ADR-061) |
 * | `TtsProvider`              | `FakeTtsProvider`                          |
 * | `EmbeddingProvider` (RAG)  | `TermVectorEmbeddingProvider` (fitted,     |
 * |                            | model-free — rung 23, ADR-039)              |
 * | `Reranker` (RAG)           | `QueryCoverageReranker` (deterministic,    |
 * |                            | model-free — rung 23, ADR-039)              |
 * | L4 `*MemoryStore` (3 of 4)| `InMemory*` — or, when `memoryDirectory` is |
 * |                            | set, the durable `Durable*` variants (ADR-035). |
 * |                            | The 4th (`agent_checkpoint_store`) is not wired: |
 * |                            | no pipeline consumes a checkpoint yet (D7)   |
 *
 * `OnDeviceSlmProvider` (:agent) is NOT selected here and stays a fail-closed shell — the
 * real engine replaces `FakeSlmProvider` at the same port in a later, scorecard-gated
 * sprint (ADR-025 D2). Nothing in the frozen chain branches on which provider implements a
 * port (freeze principle 10).
 *
 * The adapter rung binds [MockVehicleAdapter] (pure JVM). The Sprint-3
 * `AaosVehicleAdapter` over `FakeVehicleHardware` needs the `android.car` stub classpath —
 * exactly the "fights the pure-JVM app" case ADR-025 D1's fallback clause names; it lands
 * with the AAOS shell rung (D4).
 *
 * @param adapter the vehicle rung (default: the mock on default capabilities/values)
 * @param permissions the permission gate (default: everything granted)
 * @param modelScript the FakeSlmProvider script (utterance -> raw model envelope text)
 * @param knowledgeDocuments corpus seeded into :rag for the knowledge scenarios
 * @param playbackScope scope that runs voice speech-playback jobs
 * @param speaker the L2 playback sink (a gated speaker lets the demo hold SPEAKING for
 *   the barge-in scenario deterministically)
 * @param clock injectable time source (deterministic tests/demo)
 * @param ids injectable UUID source (deterministic tests/demo)
 */
class AuroCopilotGraph(
    val adapter: VehicleAdapter = MockVehicleAdapter(),
    val permissions: PermissionState = GrantAllPermissions,
    val modelScript: Map<String, String>,
    knowledgeDocuments: List<RawDocument> = DEFAULT_KNOWLEDGE_DOCUMENTS,
    playbackScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    speaker: RecordingSpeaker = RecordingSpeaker(),
    private val clock: () -> Instant = { Instant.now() },
    private val ids: () -> UUID = { UUID.randomUUID() },
    /** Sprint 14 (ADR-027): policy configuration seam (e.g. confirmation-required overrides). */
    val policyConfiguration: com.aurocopilot.domain.PolicyConfiguration = com.aurocopilot.domain.PolicyConfiguration(),
    /**
     * Sprint 15 (ADR-028 D5): additive opt-in real-SLM rung. Non-null binds
     * OnDeviceSlmProvider over this engine seam (e.g. [com.aurocopilot.app.engine.LlamaServerInference])
     * instead of the default [FakeSlmProvider]. Null (the default) keeps every
     * deterministic rung exactly as Sprints 12–14 left them.
     */
    slmOverride: OnDeviceLlmInference? = null,
    /**
     * Rung 26 (ADR-042 D2): the streaming engine seam, opted in ONLY together with
     * [slmOverride] — a streaming transport without the non-streamed engine it mirrors has
     * no model behind it, so the composition root refuses the half-bound state (fail-closed
     * at DI time rather than at first turn). Null (the default) keeps every deterministic
     * rung on the fake and streamGenerate unbound exactly as rungs 12–25 left it.
     */
    streamingOverride: OnDeviceStreamingInference? = null,
    /**
     * Sprint 20 (ADR-035): additive opt-in DURABLE memory. Non-null binds the three
     * graph-consumed L4 stores (plus the agentic checkpoint store) to their durable
     * implementations over a [FileMemoryStorage] rooted at this directory, so state survives
     * process death. Null (the default) keeps every deterministic rung exactly as Sprints
     * 12–19 left them — in-memory, no filesystem, no test-order coupling.
     *
     * Sprint 24 (ADR-040): a durable directory is sealed at rest, always. Enabling the durable
     * rung therefore makes payloads written BEFORE it undecodable, and the recovery is the erase
     * path below ([clearMemoryDirectory], ADR-037 D10) rather than a silent read-through —
     * ADR-040 records why a migration was rejected. There is no plaintext durable mode to fall
     * back to: an opt-out flag would make a Phase 0.5 §21 requirement a configuration choice.
     *
     * The parameter is a directory rather than a `MemoryStorage` deliberately. `:app` owns
     * provider selection (freeze principle 10), and the only caller that must opt in is
     * `:aaos-shell`, which reaches `:app` through `implementation(project(":app"))` and so
     * does not have `:memory` on its compile classpath — it could not name the port type
     * without widening the dependency graph. A `java.nio.file.Path` is a JDK type the shell
     * can always produce (`filesDir.toPath()`), so the shell stays thin and `:memory`'s
     * surface stays inside `:app`.
     */
    memoryDirectory: java.nio.file.Path? = null,
    /**
     * Sprint 21 (ADR-037): the Phase 0.5 §20 PERSISTENCE control — which logical stores may
     * be WRITTEN to durable storage. Defaults to every scope REVOKED (fail-closed: an
     * unwired composition root cannot persist by accident).
     *
     * Passed as the live mutable settings object rather than a boolean snapshot because it is
     * a control surface: the L1 shell toggles it and the storage gate reads it on the next
     * write. It gates WRITES only — reads and deletion stay available, so revoking a scope
     * stops recording without hiding or destroying what is already stored
     * ([com.aurocopilot.memory.MemoryPersistenceControl]).
     */
    val memoryPersistence: MemoryPersistenceSettings = MemoryPersistenceSettings(),
    /**
     * Rung 25 (ADR-041): additive opt-in REAL Android audio I/O — the push-to-talk control's
     * state. Non-null binds [AndroidAudioCapture] over a real `android.media.AudioRecord` and
     * [AndroidAudioTrackSpeaker] over a real `android.media.AudioTrack`, and gives the `:voice`
     * [AudioCaptureProvider] port the consumer it never had. Null (the default) keeps every
     * deterministic rung exactly as Sprints 6–24 left them: no microphone, no speaker, and not
     * one Android class loaded.
     *
     * A lambda rather than a provider because it is the only thing the caller must supply, and
     * because the caller that must opt in — `:aaos-shell` — has `:app` on its classpath but NOT
     * `:voice`, so it can express a `() -> Boolean` and cannot express an [AudioCaptureProvider].
     * This is the same constraint that gave [memoryDirectory] a JDK type: the shell states a fact
     * about the world, and the composition root chooses the provider (freeze principle 10).
     */
    pushToTalkHeld: (() -> Boolean)? = null,
    /**
     * ADR-105: told when a microphone capture stops listening (end of speech, no speech, the bound,
     * or a release), so the shell can move a hands-free conversation from "listening" to
     * "thinking". Only read with [pushToTalkHeld] bound.
     */
    captureEnded: (() -> Unit)? = null,
    /**
     * ADR-107: the session's audio is real speech (a microphone, or recorded clips in an eval), so the
     * speech detector bridges mid-sentence pauses as it does for a bound microphone. False keeps the
     * fixture detector. A bound [pushToTalkHeld] implies it.
     */
    microphoneAudio: Boolean = false,
    /**
     * Rung 25 (ADR-041 D5): additive opt-in REAL platform TTS. Non-null binds
     * [AndroidPlatformTts] over `android.speech.tts.TextToSpeech` in `synthesizeToFile` mode, so
     * the synthesized PCM flows through the SAME `Speaker` seam as the fixture's — which is what
     * keeps rung 26's barge-in able to cancel a reply mid-flight. Null (the default) keeps
     * [FakeTtsProvider] and every deterministic rung unchanged.
     *
     * A holder of `:app` types rather than a nullable factory plus a nullable directory: the two
     * cannot be useful apart, and two parameters that must both be set is a coupling a caller can
     * get half right. The Android `Context` stays inside the factory so this surface remains
     * nameable by the shell, which owns the platform SDK but not `:app`'s test doubles.
     */
    platformTts: PlatformTtsBinding? = null,
    /**
     * P7 (ADR-052): the platform TTS ENGINE factory, when the caller owns an Android Context
     * but the binding must be constructed here (`PlatformTtsBinding` needs both a factory and
     * a work directory). The shell passes [com.aurocopilot.app.engine.PlatformTtsBinding] built
     * from its own Context and cacheDir; JVM rungs pass nothing and keep the fixture.
     */
    platformTtsFactory: com.aurocopilot.app.engine.TtsEngineFactory? = null,
    /**
     * P7 (ADR-052): which SLM binding the graph runs — the config seam rung 27's failure
     * demanded. `FAKE` (the default) keeps every deterministic rung exactly as they were;
     * `LLAMA_SERVER_DEVICE` binds the device-capable transport (no `java.net.http`), which is
     * the rung-27 finding's fix landing; `LLAMA_SERVER_JVM` is the JVM-host rung's original
     * transport, kept for the host-run eval harness. A selection WITHOUT the model running is
     * not an error here — the provider fails closed at the first turn with the structured
     * AI_ERROR, which is the same posture an opted-in engine that was never started has
     * always had.
     */
    slmBinding: SlmBinding = SlmBinding.FAKE,
    /**
     * P10 (ADR-054): an explicit driving-context source override (tests inject their own);
     * null binds the adapter-speed production source when the vehicle reports the speed
     * capability, and no source at all otherwise.
     */
    drivingContextSource: com.aurocopilot.agent.context.DrivingContextSource? = null,
    /**
     * P7 (ADR-052): the work directory for a factory-only platform-TTS binding (synthesized
     * WAV files are transient and must not land in an arbitrary cwd). Ignored when a full
     * [platformTts] binding is supplied. Required-with-factory by the init require below —
     * a half-specified binding fails at construction, not at the first voiced reply.
     */
    platformTtsWorkDirectory: java.nio.file.Path = java.nio.file.Paths.get("."),
    /**
     * Rung 27 (ADR-040 D2/D3 closure): the custody override for the at-rest key — the one half
     * of the at-rest design that was built to be replaceable. Non-null seals the durable
     * directory's payloads under THIS key source instead of [FileKeySource]; the cipher, the
     * framing and every byte of payload protection are untouched (ADR-040 D2's split existing
     * precisely so this binding "changes nothing about how bytes are protected").
     *
     * The Android entry binds [AndroidKeystoreKeySource] (key material wrapped under a
     * non-exportable Keystore key, blob beside the data); every deterministic JVM rung — the
     * demo, the eval entries, this module's tests — passes nothing and keeps the pure-JVM
     * [FileKeySource], which is why the JVM gate needs no device.
     *
     * Inert without [memoryDirectory]: no durable directory means no cipher and nothing to
     * attach custody to (there is deliberately no flag to disable sealing — ADR-040 D4).
     */
    atRestKeySourceOverride: AtRestKeySource? = null,
    /**
     * P4 (ADR-051): the L1 decode-progress mirror — the production caller rung 26 left
     * unbound. Non-null routes the text-turn spine through [LocalModelProvider.streamGenerate]
     * with every partial forwarded here (turnId-keyed); the FINAL token's decoded envelope
     * feeds the identical chain, so the mirror can never alter an outcome (ADR-042 D4).
     *
     * It is a DECODE listener only, deliberately not a streaming-engine binding: streaming
     * transport (streamingOverride) stays unbound and the mirror works on whichever model
     * is behind the seam (the fake streams its script; the real engine streams its decode).
     * Null (the default) keeps every deterministic rung exactly as rungs 12–28 left them.
     */
    decodeProgress: ((turnId: java.util.UUID, com.aurocopilot.agent.slm.PartialToken) -> Unit)? = null,
    /**
     * P13 (ADR-060): the loopback endpoint for an `LLAMA_SERVER_*` [slmBinding]. Null keeps
     * each transport's own default, which is what every JVM rung and every existing test
     * does — so this is additive and behaviour-preserving. The shell supplies it from its
     * build configuration instead of naming a literal in `:aaos-shell` `src/main`, which the
     * release-shell boundary guard forbids (ADR-046 D8); the fact travels as a string and the
     * composition root decides what to do with it (freeze principle 10).
     *
     * A URL with nothing to connect to is not an error here: the provider fails closed at the
     * first turn with the structured AI_ERROR, exactly as an opted-in engine that was never
     * started always has.
     */
    slmBaseUrl: String? = null,
    /**
     * P14 (ADR-061): the ASR transport the graph binds at the `StreamingAsrProvider` port.
     * `FAKE` (the default) keeps every CI, demo and device rung byte-identical to Sprints
     * 12–28; `LOCAL_SERVER` binds [OnDeviceAsrProvider] over [LocalAsrServerInference], which
     * is the first time a real ASR engine has been REACHABLE from production code — the port
     * existed since Sprint 6 with only the fixture behind it.
     *
     * An enum rather than an `OnDeviceAsrInference` object for the same reason [slmBinding] is
     * one: the caller that must opt in cannot name a `:voice` type, so the shell states a
     * transport and the composition root chooses the provider.
     */
    asrBinding: AsrBinding = AsrBinding.FAKE,
    /**
     * P14 (ADR-061): the loopback endpoint for an `LOCAL_SERVER` [asrBinding]. Null keeps
     * [LocalAsrServerInference.DEFAULT_BASE_URL]. Same string-not-literal reasoning as
     * [slmBaseUrl]; an unreachable engine fails CLOSED (stated failure, no fixture fallback).
     */
    asrServerBaseUrl: String? = null,
    /**
     * ACR-V1 (ADR-086): the platform on-device recognizer for a `PLATFORM_ON_DEVICE`
     * [asrBinding]. The shell supplies it (it owns the Android Context); a JVM rung passes
     * nothing. Required with that binding — a half-specified binding fails at construction,
     * not at the driver's first press (the [platformTtsFactory] precedent).
     */
    platformAsrFactory: com.aurocopilot.app.engine.SpeechRecognitionEngineFactory? = null,
    /**
     * ACR-V1 (ADR-086): the language the driver chose to SPEAK in, asked once per utterance, so
     * a language change applies to the next press. Used only by `PLATFORM_ON_DEVICE`.
     */
    asrLanguage: () -> com.aurocopilot.domain.Language = { com.aurocopilot.domain.Language.EN },
    /**
     * Rung 29 (ADR-065, D7 as amended): the Open Knowledge Format bundle that seeds the L4
     * knowledge corpus, as its JSON **content**. Null (the default) keeps every existing rung,
     * test and the demo byte-identical — the fixture corpus below is the corpus.
     *
     * CONTENT, not a path, and that is the delivery decision rather than a convenience. The
     * shipped corpus travels inside the APK as a read-only asset (ADR-005 leaves no network
     * route), `:app` is pure JVM and can NEVER read an asset, and `:aaos-shell` cannot name a
     * `:rag` type (it reaches `:app` through `implementation`). So the shell must hand something
     * over, and the two candidates are a path and the content. A path forces the shell to write
     * a copy into its own storage first — a write the corpus does not need to exist — and
     * creates a staleness question the content form cannot have (a copy surviving an APK upgrade
     * would serve the previous corpus). The shell reads the asset and passes the string; the
     * composition root owns parsing it.
     *
     * A supplied bundle is the corpus, replacing the fixture wholesale, and it must be usable in
     * full: malformed JSON, an unsupported format version, or a bundle the ingestor refuses all
     * FAIL CONSTRUCTION with the reason stated, rather than starting with a knowledge base that
     * is silently empty or a subset of what was supplied (the same fail-closed posture as the
     * durable memory stores' undecodable-payload constructors, ADR-035 D5). A bundle that cannot
     * load is prevented upstream too: `ShippedKnowledgeBundleTest` ingests the asset `:aaos-shell`
     * actually ships, so a broken corpus fails the JVM gate rather than a driver's launch.
     */
    okfBundleJson: String? = null,
    /**
     * Analytics layer opt-in (post-Sprint-27 extension rung). When true the graph builds
     * the vehicle-telemetry pipeline — AdapterVehicleDataProvider (capability discovery +
     * fail-closed reads), InMemoryVehicleRepository (bounded history, movement-defined
     * trips, trip persistence when a file is supplied), DeterministicAnalyticsEngine
     * (derived metrics, driving score), and AnalyticsQueries (the typed query surface a
     * future ACR-accepted tool wiring will call).
     *
     * Deliberately NOT wired into the tool catalog: the MVP catalog is FROZEN at eight
     * entries (spec §3.1) and the decode grammar is built from it, so new callable tools
     * are a frozen-boundary change gated on an accepted ACR — see the rung's report.
     *
     * Default false = analytics disabled; every deterministic rung is unchanged.
     */
    enableAnalytics: Boolean = false,
    /**
     * Vehicle type, for consumption-formula selection (ICE: L/100km vs BEV: Wh/km). The
     * formulas run only when the vehicle actually exposes the needed signals.
     */
    vehicleType: com.aurocopilot.domain.analytics.VehicleType = com.aurocopilot.domain.analytics.VehicleType.UNKNOWN,
    /**
     * Trip-history file, when completed trips should survive process death. Null (the
     * default) keeps trips in memory only. A Path rather than a store type for the same
     * reason [memoryDirectory] is one: `:aaos-shell` reaches `:app` through
     * `implementation` and cannot name a `:vehicle-integration-analytics` type.
     */
    analyticsTripHistoryFile: java.nio.file.Path? = null,
    /**
     * Plan Phase 5: where [adapter]'s data comes from, DECLARED by the caller that chose the
     * adapter — the frozen `VehicleState` carries no provenance, so the binding is the only place
     * the fact exists. SIMULATED makes every grounded analytics answer say so and is what the
     * shell's simulated-data strip reads.
     *
     * Null (the default) = undeclared: nothing is labelled, so every pre-existing construction
     * site — the §28 demo's scored transcript included — is byte-for-byte unchanged. The shipped
     * shell always declares one.
     */
    val dataOrigin: com.aurocopilot.domain.analytics.VehicleDataOrigin? = null,
    /**
     * Plan Phase 2: the directory holding the side-loaded model for the IN_PROCESS_GGUF binding.
     * Required by that binding (a build that selects it without saying where models live is a
     * configuration error, refused at construction); the FILE may still be absent at runtime,
     * which is stated. The default file is resolved HERE, so callers never name the engine type.
     */
    slmModelDirectory: java.nio.file.Path? = null,
    /** Plan Phase 2: a bare model file name overriding the measured default; null/blank = default. ADR-164: also names the answer shape. */
    slmModelFile: String? = null,
    /** ACR-H6 (ADR-140): the side-loaded whisper model's file name; null or blank = the measured default. */
    asrModelFile: String? = null,
    /** ADR-134: what the device has free, asked before a side-loaded model loads. Null loads without asking. */
    modelMemoryProbe: (() -> com.aurocopilot.app.engine.DeviceMemory)? = null,
    /**
     * Dashboard-features rung: where the driver's maintenance schedule persists (null = none). A
     * SIMULATED graph keeps its own `.simulated` file, exactly like the trip history, so demo service
     * entries never mix with a real car's log.
     */
    maintenanceFile: java.nio.file.Path? = null,
    /** Dashboard-favourites rung: where the driver's pinned signals persist (null = none). */
    dashboardPreferencesFile: java.nio.file.Path? = null,
    /** ADR-089: the driver roster (null = no profiles; activity is then unattributed). */
    driverRosterFile: java.nio.file.Path? = null,
    /** ACR-D4 (ADR-128): the driver's own car, sealed at rest under the activity log's custody. */
    vehicleProfileFile: java.nio.file.Path? = null,
    /** ADR-089: the activity log (null = none). A SIMULATED graph keeps its own `.simulated` file. */
    activityLogFile: java.nio.file.Path? = null,
    /**
     * ADR-092: custody of the activity log's at-rest key. The log is ALWAYS sealed (AES-256-GCM,
     * ADR-040's provider) — there is no flag to write it in plaintext. Null keeps the pure-JVM
     * [FileKeySource] beside the log (`<log>.key`); the Android entry binds the Keystore-wrapped
     * custody. Independent of [memoryDirectory] and of the conversation-saving consent: the activity
     * log holds no words, follows its own retention period, and is kept whether or not
     * conversations are saved.
     */
    activityKeySource: AtRestKeySource? = null,
    /** ADR-089: the driver's retention choices (null = no retention sweep). */
    retentionPolicyFile: java.nio.file.Path? = null,
    /**
     * ACR-D1 (ADR-118): where the opt-in driving-data archive lives (null = no archive). Written only
     * while the driver keeps driving data on (`RetentionPolicy.drivingData`); a SIMULATED graph keeps
     * its own `.simulated` directory. The key's custody is `<dir>/custody`, so erasing the directory
     * erases the key.
     */
    drivingDataDirectory: java.nio.file.Path? = null,
    /**
     * ACR-D3 (ADR-120): the device's motion sensors and GPS speed (the shell's Android source; null = none,
     * e.g. on the JVM). Context only.
     */
    motionSource: com.aurocopilot.domain.analytics.MotionSensorSource? = null,
    /** ACR-D3: the driver's motion choices (GPS for speed, their own speed limit). Null = none kept. */
    motionSettingsFile: java.nio.file.Path? = null,
    /** ACR-D1: custody for the archive's key, given its custody directory. Null = [FileKeySource] there. */
    drivingDataKeySource: ((java.nio.file.Path) -> AtRestKeySource)? = null,
    /**
     * ACR-D1: custody of the trip history's at-rest key. The trip file is ALWAYS sealed when one is
     * configured; null keeps the pure-JVM [FileKeySource] beside it (`<trips>.key`).
     */
    tripKeySource: AtRestKeySource? = null,
    /**
     * ACR-O1 (ADR-091): opens the OBD-II adapter the driver chose (null from the factory = none
     * chosen). Supplied by the shell, which owns Bluetooth; a JVM rung passes nothing. Only a
     * PLATFORM graph uses it: a SIMULATED build keeps its labelled demo codes.
     */
    obdAdapters: com.aurocopilot.domain.analytics.ObdTransportFactory? = null,
    /**
     * ADR-104: an explicit free-text engine for the grounded chat leg (tests, the chat eval). Null
     * derives it from [slmBinding] — see [chatGenerator].
     */
    chatGeneratorOverride: com.aurocopilot.agent.chat.TextGenerationPort? = null,
    /** ADR-104: sees every chat-leg decision (outcome kind, rejection reason; never text) — the eval's tap. */
    chatObserver: ((com.aurocopilot.agent.chat.ChatLegReport) -> Unit)? = null,
    /**
     * ACR-F1 step 2 (ADR-127): closed single-value commands are decided by the deterministic parser, before
     * the model. On by default. Off only where the MODEL is what is being proved: a real-model demo or device
     * attempt with the parser on would pass without the model ever being asked.
     */
    deterministicCommands: Boolean = true,
    /** ADR-127: sees who decided each completed turn (a closed value, never text) — the audio eval's tap. */
    turnDecisionObserver: ((com.aurocopilot.agent.conversation.TurnDecider) -> Unit)? = null,
    /**
     * ADR-129: tool retrieval before the model and verification after it. Null (the default) keeps the model
     * path as it was, so every deterministic rung and eval stays comparable. The shell binds it.
     */
    toolRouting: com.aurocopilot.agent.routing.ToolRoutingConfig? = null,
) {

    init {
        // Plan Phase 5 (guardian review, finding 3): the drive simulator is only ever bound with
        // its origin DECLARED. An undeclared simulator would put synthetic figures on every
        // surface with nothing saying so — the one thing the origin declaration exists to prevent.
        // ACR-H1 (ADR-099, amending ADR-091 D4): OBD_ADAPTER is a graph's origin exactly when its
        // vehicle binding IS the OBD-II adapter (a head unit) — both ways, so neither can be mislabelled.
        require(dataOrigin != VehicleDataOrigin.OBD_ADAPTER || adapter is ObdLiveVehicleAdapter) {
            "dataOrigin=OBD_ADAPTER needs the OBD-II live adapter as the vehicle binding — declare PLATFORM or SIMULATED"
        }
        // One ELM327 serves one connection: a head unit's codes use the live link, never a second RFCOMM factory.
        require(dataOrigin != VehicleDataOrigin.OBD_ADAPTER || obdAdapters == null) {
            "an OBD_ADAPTER graph reads stored codes over its live link — obdAdapters must be null"
        }
        require(adapter !is ObdLiveVehicleAdapter || dataOrigin == VehicleDataOrigin.OBD_ADAPTER) {
            "ObdLiveVehicleAdapter bound with dataOrigin=$dataOrigin — an OBD-II vehicle must be declared " +
                "VehicleDataOrigin.OBD_ADAPTER"
        }
        require(adapter !is ScriptedDriveVehicleAdapter || dataOrigin == VehicleDataOrigin.SIMULATED) {
            "ScriptedDriveVehicleAdapter bound with dataOrigin=$dataOrigin — a simulated vehicle " +
                "must be declared VehicleDataOrigin.SIMULATED"
        }
        // ADR-131: the mock's write always "works", so a PLATFORM label on it would turn every verdict
        // into a claim about a real car. Undeclared and SIMULATED mock graphs claim nothing of the kind.
        require(adapter !is MockVehicleAdapter || dataOrigin != VehicleDataOrigin.PLATFORM) {
            "MockVehicleAdapter bound with dataOrigin=PLATFORM — a mock must never be declared as a real vehicle"
        }
        // ADR-132 (ACR-G1): a real binding answers from the platform. Grant-all there would assert grants
        // the install may not hold, which is the defect ADR-052 finding 3 removed.
        require(permissions !== GrantAllPermissions || dataOrigin != VehicleDataOrigin.PLATFORM) {
            "GrantAllPermissions bound with dataOrigin=PLATFORM — a real vehicle's grants come from the platform"
        }
        // ACR-H3 (ADR-135): INFO_ONLY is a graph's origin exactly when its vehicle binding IS the
        // vehicle-less adapter — both ways, so a real or simulated vehicle can never hide under the
        // "no vehicle data" label, and the no-vehicle adapter can never be presented as a car.
        require(dataOrigin != VehicleDataOrigin.INFO_ONLY || adapter is com.aurocopilot.vehicleintegration.InfoOnlyVehicleAdapter) {
            "dataOrigin=INFO_ONLY needs InfoOnlyVehicleAdapter as the vehicle binding"
        }
        require(adapter !is com.aurocopilot.vehicleintegration.InfoOnlyVehicleAdapter || dataOrigin == VehicleDataOrigin.INFO_ONLY) {
            "InfoOnlyVehicleAdapter bound with dataOrigin=$dataOrigin — a device with no vehicle must be declared " +
                "VehicleDataOrigin.INFO_ONLY"
        }
        // No vehicle, no grants: the deny-all gate is the second wall behind the empty capability set.
        require(dataOrigin != VehicleDataOrigin.INFO_ONLY || permissions !== GrantAllPermissions) {
            "GrantAllPermissions bound with dataOrigin=INFO_ONLY — a device with no vehicle grants nothing"
        }
        // No OBD-II adapter path either: an INFO_ONLY build has no Bluetooth vehicle link of any kind.
        require(dataOrigin != VehicleDataOrigin.INFO_ONLY || obdAdapters == null) {
            "an INFO_ONLY graph has no OBD-II adapter path — obdAdapters must be null"
        }
    }

    /**
     * Where completed trips persist. Plan Phase 5 (guardian review, BLOCKER 1): a SIMULATED
     * graph never shares its history with a PLATFORM one — the trip format carries no origin, so
     * synthetic trips written by a demo build and read back by a vehicle build (same package, same
     * files directory, `adb install -r` keeps app data) would present as real driving history.
     * The separation is enforced HERE, at the one place every caller passes through, rather than
     * trusted to each caller's choice of path: a SIMULATED graph appends `.simulated` to the name.
     */
    private val tripHistoryFile: java.nio.file.Path? = analyticsTripHistoryFile?.let { path ->
        if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(path) else path
    }

    /** Dashboard-features rung: the driver's own maintenance schedule (user-entered, never vehicle data). */
    val maintenanceStore: com.aurocopilot.domain.analytics.MaintenanceStore? = maintenanceFile?.let { path ->
        com.aurocopilot.vehicleintegration.analytics.JsonMaintenanceStore(
            if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(path) else path,
        )
    }

    /**
     * Dashboard-favourites rung: the driver's pinned signals — a presentation preference, not vehicle
     * data, so one file serves every origin (a pin of a signal this car lacks simply shows nothing).
     */
    val dashboardPreferencesStore: com.aurocopilot.domain.analytics.DashboardPreferencesStore? =
        dashboardPreferencesFile?.let { com.aurocopilot.vehicleintegration.analytics.JsonDashboardPreferencesStore(it) }

    /**
     * ADR-089: who drives this car (on-device only). Selecting a driver changes language and
     * attribution — never what the car is allowed to do: the policy engine has no input from it.
     */
    val driverRoster: com.aurocopilot.domain.analytics.DriverRosterBook? = driverRosterFile?.let {
        com.aurocopilot.domain.analytics.DriverRosterBook(
            com.aurocopilot.vehicleintegration.analytics.JsonDriverRosterStore(it),
            clock,
            ids,
        )
    }

    /**
     * ADR-089: the activity log — closed values only, never the words. A SIMULATED graph keeps its
     * own file, like the trip history, so simulated trips never appear in a real car's activity.
     */
    val activityLog: com.aurocopilot.domain.analytics.ActivityBook? = activityLogFile?.let { requested ->
        val path = if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(requested) else requested
        // ADR-092: sealed at rest, always. The key is read once, here, so a custody failure stops
        // construction before any entry is written — it never degrades into a plaintext log.
        val cipher = com.aurocopilot.app.engine.SafetyBackedStoreCipher(
            AesGcmEncryptionProvider(activityKeySource ?: FileKeySource(activityKeyFile(path))),
        )
        com.aurocopilot.domain.analytics.ActivityBook(
            com.aurocopilot.vehicleintegration.analytics.JsonActivityLogStore(path, cipher),
            clock,
            ids,
        )
    }

    /**
     * ACR-D4 (ADR-128): the car as the driver described it. Sealed always: a custody failure stops
     * construction, as for the activity log, and never degrades into a plaintext file. A SIMULATED graph
     * keeps its own file. Driver data only: it has no input to policy or the tool catalog.
     */
    val vehicleProfile: com.aurocopilot.domain.analytics.VehicleProfileBook? = vehicleProfileFile?.let { requested ->
        val path = if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(requested) else requested
        val cipher = com.aurocopilot.app.engine.SafetyBackedStoreCipher(
            AesGcmEncryptionProvider(activityKeySource ?: FileKeySource(activityKeyFile(path))),
        )
        com.aurocopilot.domain.analytics.VehicleProfileBook(
            com.aurocopilot.vehicleintegration.analytics.JsonVehicleProfileStore(path, cipher),
            ids,
        )
    }

    /** ADR-089: the driver's retention periods. */
    val retentionPolicy: com.aurocopilot.domain.analytics.RetentionBook? = retentionPolicyFile?.let {
        com.aurocopilot.domain.analytics.RetentionBook(com.aurocopilot.vehicleintegration.analytics.JsonRetentionPolicyStore(it))
    }

    /** ADR-089: the selected driver's id, for attribution; null with no roster or no profile. */
    private fun activeDriverId(): java.util.UUID? = driverRoster?.active?.id

    /** ADR-089: one completed turn → one activity entry (closed values only). */
    private fun recordTurnActivity(
        outcome: com.aurocopilot.agent.conversation.CommandTurnOutcome,
        channel: com.aurocopilot.agent.conversation.TurnChannel,
    ) {
        val log = activityLog ?: return
        log.record(
            kind = com.aurocopilot.app.activity.TurnActivity.kindOf(channel),
            outcome = com.aurocopilot.app.activity.TurnActivity.outcomeOf(outcome),
            subject = com.aurocopilot.app.activity.TurnActivity.subjectOf(outcome, outcome.toolName),
            profileId = activeDriverId(),
        )
    }

    /** §23 security audit — the composition root's single audit instance (ADR-021 D2). */
    val auditLog = InMemoryBoundedAuditLog(capacity = AUDIT_LOG_CAPACITY)

    /** Deterministic capability truth (freeze principle 2), from the adapter's discovery. */
    val capabilityRegistry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }

    /** Single source of truth for tool shapes (L5) — shared by parser and processor. */
    val toolRegistry = ToolRegistry()

    // ---- analytics layer (opt-in; post-Sprint-27 extension rung) ----
    //
    // Dependency order matters: engine -> provider -> repository -> collector/queries.
    // An engine is pure, the provider reads the adapter, the repository ties them together.

    /** Deterministic formulas: derived metrics, trip finalization, driving score. */
    val analyticsEngine: com.aurocopilot.domain.analytics.AnalyticsEngine? =
        if (enableAnalytics) {
            DeterministicAnalyticsEngine(
                config = AnalyticsEngineConfig(
                    vehicleType = vehicleType,
                    // ACR-D3: the driver's own limit, read when a trip is finalized (null = not measured).
                    speedLimitMps = { motionSettings?.settings?.value?.speedLimitKph?.let { it / com.aurocopilot.domain.analytics.KPH_PER_MPS } },
                ),
            )
        } else null

    /**
     * The metric source: capability-driven discovery over whichever adapter rung is bound.
     * On the JVM rung the mock exposes HVAC + audio metrics; the AAOS rung adds whatever
     * the image actually publishes (a capability the image lacks has no descriptor, and a
     * refused read is recorded as a typed error — never a fabricated value).
     */
    val vehicleDataProvider: com.aurocopilot.domain.analytics.VehicleDataProvider? =
        if (enableAnalytics) AdapterVehicleDataProvider(adapter = adapter, clock = clock) else null

    /**
     * ACR-D1 (ADR-118): the opt-in driving-data archive (null when no directory is configured). Its key
     * is opened on the first write, never at construction — a graph with the archive off touches no key.
     */
    val drivingDataArchive: com.aurocopilot.domain.analytics.SampleArchive? =
        drivingDataDirectory?.let { requested ->
            val dir = if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(requested) else requested
            com.aurocopilot.vehicleintegration.analytics.SealedChunkSampleArchive(
                root = dir,
                vehicleScope = VEHICLE_MEMORY_SCOPE,
                cipherFactory = {
                    val custody = dir.resolve("custody")
                    com.aurocopilot.app.engine.SafetyBackedStoreCipher(
                        AesGcmEncryptionProvider(drivingDataKeySource?.invoke(custody) ?: FileKeySource(custody.resolve("key"))),
                    )
                },
            )
        }

    /**
     * ACR-D1: each metric's own unit (ADR-109) from the discovered descriptors. Guardian G7: cached
     * only once discovery has answered, and re-read for a metric it did not list — a failed or partial
     * discovery is never frozen into "no unit" for the whole session.
     */
    @Volatile private var archiveUnitCache: Map<String, String?> = emptyMap()

    private fun archiveUnitOf(metricId: String): String? {
        if (metricId !in archiveUnitCache) {
            runCatching { vehicleDataProvider?.getAvailableMetrics().orEmpty().associate { it.id to it.unit } }
                .getOrNull()?.takeIf { it.isNotEmpty() }?.let { archiveUnitCache = it }
        }
        return archiveUnitCache[metricId]
    }

    /**
     * ACR-D1: one observation into the archive — ONLY while the driver keeps driving data on. No
     * readable policy (no retention file, or one that could not be read) means OFF: opt-in, fail closed.
     */
    private fun archiveSample(
        archive: com.aurocopilot.domain.analytics.SampleArchive,
        metricId: String,
        value: com.aurocopilot.domain.Value,
        at: java.time.Instant,
    ) {
        val book = retentionPolicy ?: return
        if (!book.prunable || book.policy.value.drivingData == null) return
        val number = when (value) {
            is com.aurocopilot.domain.Value.NumberValue -> value.v
            // A warning flag is kept as 1 / 0 in the data (the export's unit column is empty).
            is com.aurocopilot.domain.Value.BooleanValue -> if (value.v) 1.0 else 0.0
            else -> return
        }
        if (number.isNaN() || number.isInfinite()) return
        archive.append(
            listOf(
                com.aurocopilot.domain.analytics.ArchivedSample(
                    metricId = metricId,
                    value = number,
                    unit = archiveUnitOf(metricId),
                    timestamp = at,
                    source = dataOrigin?.name ?: "UNDECLARED",
                ),
            ),
        )
    }

    /** ACR-D3 (ADR-120): the driver's motion choices; a SIMULATED graph keeps its own file. */
    val motionSettings: com.aurocopilot.domain.analytics.MotionSettingsBook? = motionSettingsFile?.let { requested ->
        val path = if (dataOrigin == VehicleDataOrigin.SIMULATED) simulatedSibling(requested) else requested
        com.aurocopilot.domain.analytics.MotionSettingsBook(com.aurocopilot.vehicleintegration.analytics.JsonMotionSettingsStore(path))
    }

    /** Bounded time-series, movement-defined trips, derived-metric materialization. */
    val vehicleRepository: com.aurocopilot.domain.analytics.VehicleRepository? =
        if (analyticsEngine != null && vehicleDataProvider != null) {
            InMemoryVehicleRepository(
                config = VehicleRepositoryConfig(),
                clock = clock,
                analyticsEngine = analyticsEngine,
                // ACR-D1 (ADR-118): the trip file is sealed at rest; a plaintext file is migrated once.
                tripHistoryStore = tripHistoryFile?.let { path ->
                    JsonTripHistoryStore(
                        path,
                        cipher = com.aurocopilot.app.engine.SafetyBackedStoreCipher(
                            AesGcmEncryptionProvider(tripKeySource ?: FileKeySource(activityKeyFile(path))),
                        ),
                    )
                },
                sampleSink = drivingDataArchive?.let { archive -> { id, value, at -> archiveSample(archive, id, value, at) } },
            )
        } else null

    /**
     * ACR-D3 (ADR-120): the device's motion report (harsh braking and cornering after calibration, road
     * roughness, time above the driver's limit). Null when the shell supplies no motion source.
     */
    val motion: com.aurocopilot.domain.analytics.MotionReporter? = motionSource?.let { source ->
        GraphMotionReporter(
            source = source,
            settings = { motionSettings?.settings?.value ?: com.aurocopilot.domain.analytics.MotionSettings() },
            repository = vehicleRepository,
            clock = clock,
        )
    }

    /**
     * OBD-UI plan P4: diagnostics follow the DECLARED origin. The platform binding states that
     * app-level AAOS exposes no stored codes; the simulator reports its fixed demo scenario (always
     * origin SIMULATED); an undeclared binding has no diagnostics surface at all. Read-only — no
     * tool reaches it.
     */
    val diagnosticsSource: DiagnosticsSource? = when (dataOrigin) {
        VehicleDataOrigin.SIMULATED -> ScriptedDiagnosticsSource(clock = clock)
        // ACR-O1 (ADR-091): with an adapter factory, a chosen OBD-II adapter answers; with none
        // chosen the platform's answer stands, unchanged (NO_APP_LEVEL_API).
        VehicleDataOrigin.PLATFORM -> obdAdapters?.let {
            com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource(it, PlatformDiagnosticsSource, clock)
        } ?: PlatformDiagnosticsSource
        // ADR-099: a head unit's stored codes travel the live adapter's own link (one ELM327, one
        // connection), still through Obd2DiagnosticsSource and so ACR-O1's PolicedObdTransport.
        VehicleDataOrigin.OBD_ADAPTER -> com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource(
            adapters = { (adapter as ObdLiveVehicleAdapter).borrowedLink()?.let(::LiveLinkTransport) },
            fallback = { DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE) },
            clock = clock,
        )
        // ACR-H3 (ADR-135): no vehicle, so no stored codes — no diagnostics surface, exactly as undeclared.
        VehicleDataOrigin.INFO_ONLY -> null
        null -> null
    }

    /**
     * ACR-O1 (ADR-091): reads the stored codes from the chosen adapter NOW — blocking Bluetooth I/O,
     * so callers run it off the main thread. Null when this graph has no OBD source.
     */
    fun refreshObdDiagnostics(): com.aurocopilot.domain.analytics.DiagnosticsReading? =
        (diagnosticsSource as? com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource)?.refresh()

    /** ACR-O1: drop the last adapter reading (the driver stopped using the adapter). */
    fun forgetObdDiagnostics() {
        (diagnosticsSource as? com.aurocopilot.vehicleintegration.analytics.Obd2DiagnosticsSource)?.forget()
    }

    /** The typed deterministic query surface (agent-ready; ACR gating applies to tools). */
    val analyticsQueries: AnalyticsQueries? = run {
        val provider = vehicleDataProvider
        val repository = vehicleRepository
        if (provider != null && repository != null) {
            AnalyticsQueries(
                repository = repository,
                provider = provider,
                config = AnalyticsEngineConfig(vehicleType = vehicleType),
                clock = clock,
            )
        } else null
    }

    private val analyticsScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The provider -> repository pump; the shell starts/stops it around the bind lifecycle. */
    val telemetryCollector: TelemetryCollector? = run {
        val provider = vehicleDataProvider
        val repository = vehicleRepository
        if (provider != null && repository != null) {
            TelemetryCollector(
                provider = provider,
                repository = repository,
                scope = analyticsScope,
            )
        } else null
    }

    /** ADR-089: completed trips → activity entries, while collection runs. */
    private var tripActivityJob: kotlinx.coroutines.Job? = null

    /** Start telemetry collection; no-op when analytics is disabled. */
    fun startAnalytics() {
        telemetryCollector?.start()
        val repository = vehicleRepository
        val log = activityLog
        if (repository != null && log != null && tripActivityJob?.isActive != true) {
            // The stream REPLAYS its last trip to a new collector, so a rebind would re-record a trip
            // already logged (or one since erased): only trips that end after collection starts count.
            val collectingSince = clock()
            tripActivityJob = analyticsScope.launch {
                // Only trips that ENDED: the stream also carries the trip that just started.
                repository.observeTrips().collect { trip ->
                    val end = trip.endTime
                    if (end != null && !end.isBefore(collectingSince)) {
                        log.record(com.aurocopilot.domain.analytics.ActivityKind.TRIP_RECORDED, null, null, activeDriverId())
                    }
                }
            }
        }
    }

    /** Stop telemetry collection; recorded history and completed trips stay available. */
    fun stopAnalytics() {
        telemetryCollector?.stop()
        tripActivityJob?.cancel()
        tripActivityJob = null
    }

    /**
     * Plan I-07: releases what this graph holds open — telemetry collection, and the bound
     * adapter when it is closeable (the AAOS adapter unregisters its CarProperty callbacks and
     * disconnects CarService). The `VehicleAdapter` port itself is frozen and has no close, so
     * this is a capability check, not a port change. Idempotent; the graph is not usable after.
     */
    fun close() {
        stopAnalytics()
        // ACR-D3: the device's sensor and GPS listeners stop with the graph.
        motion?.let { runCatching { it.stop() } }
        (adapter as? AutoCloseable)?.let { runCatching { it.close() } }
        inProcessEngine?.let { runCatching { it.close() } }
        inProcessAsr?.let { runCatching { it.close() } }
    }

    /** L3 conversation lifecycle (spec §10). */
    val conversationManager = ConversationManager(ids, clock)

    // ---- L4 stores (Phase 0.4 §19: four logical stores) ----
    // ADR-035: durable binding is opt-in via memoryDirectory. Nothing downstream branches on
    // which implementation is bound (freeze principle 10) — the ports are identical and one
    // shared conformance suite (MemoryStoreConformanceTest) pins the two implementations to
    // the same semantics.
    // Sprint 21 (ADR-037): the durable engine sits BEHIND the consent gate, so no store can
    // reach disk unless the §20 control grants that store. The gate is applied once, here,
    // where the engine is chosen — the four stores and every caller stay unchanged.
    // Sprint 24 (ADR-040): the medium is sealed. Innermost first — medium, then cipher, then
    // policy — because the decorators answer different questions ("what lands on disk" vs "may
    // this be written at all") and neither needs to know the other exists.
    private val memoryStorage = memoryDirectory?.let { directory ->
        val medium = FileMemoryStorage(directory)
        val cipher = SafetyBackedMemoryPayloadCodec(
            AesGcmEncryptionProvider(
                // Rung 27 (ADR-040 D2/D3): custody is the replaceable half. The Android entry
                // binds the Keystore-wrapped key source; every deterministic JVM rung keeps the
                // beside-the-data FileKeySource. Either way the cipher reads 32 raw bytes once,
                // here, so a custody failure stops construction before any payload is touched.
                atRestKeySourceOverride ?: FileKeySource(directory.resolve(AT_REST_KEY_FILE_NAME)),
            ),
        )
        ConsentGatedMemoryStorage(EncryptingMemoryStorage(medium, cipher), memoryPersistence)
    }

    val preferenceStore: PreferenceMemoryStore =
        memoryStorage?.let { DurablePreferenceMemoryStore(it) } ?: InMemoryPreferenceMemoryStore()
    val vehicleMemoryStore: VehicleMemoryStore =
        memoryStorage?.let { DurableVehicleMemoryStore(it) } ?: InMemoryVehicleMemoryStore()
    // ADR-089 (guardian): one monitor around the store — the turn recorder and the retention purge
    // write from different threads, and neither implementation is synchronized.
    val conversationStore: ConversationMemoryStore = com.aurocopilot.app.memory.SynchronizedConversationStore(
        memoryStorage?.let { DurableConversationMemoryStore(it) } ?: InMemoryConversationMemoryStore(),
    )

    // The fourth §19 logical store (`agent_checkpoint_store`) is deliberately NOT constructed
    // here. Its durable implementation exists and is tested in :memory, but nothing in this
    // graph consumes a checkpoint — the LangGraph interrupt/resume rung that would (Phase 0.4
    // §15) has not been built and no §28 scenario exercises it. Wiring a store no pipeline
    // reads would be speculative public surface on the composition root, so it is left out
    // until a consumer exists (ADR-035 D7).

    /**
     * Sprint 21 (ADR-037): the L4 conversation WRITE path. One recorder for the graph, so
     * both channels share the same bookkeeping — voice turns inherit it through their
     * delegate (ADR-026), which is what makes a spoken turn recorded exactly once, and a turn
     * below the ASR-confidence gate recorded not at all (a misheard utterance must never
     * enter memory as if the user had said it).
     */
    val conversationRecorder = ConversationRecorder(
        store = conversationStore,
        clock = clock,
        ids = ids,
    )

    /**
     * P6 (ADR-056): the production memory writers — the callers ADR-035 D7 recorded as
     * absent. They are graph METHODS, not exposed ports: the shell may RECORD an observation
     * or a driver statement through them, but it can never hand the raw stores to a surface
     * (a §20 scope's mutator stays inside the composition root). Both are consent-gated at
     * the byte seam by the same [ConsentGatedMemoryStorage] the recorder flows through, so a
     * revoked scope simply refuses the write (counted, never silent).
     */
    val vehicleMemoryWriter = VehicleMemoryWriter(
        store = vehicleMemoryStore,
        vehicleScope = VEHICLE_MEMORY_SCOPE,
        clock = clock,
    )

    val preferenceMemoryWriter = PreferenceMemoryWriter(
        store = preferenceStore,
        clock = clock,
    )

    // ---- the analytics turn leg (ADR-070 ACR-A/ACR-E pathway) ----
    //
    // Analytics reaches the agent as a deterministic REPLY LEG on the existing turn spine and,
    // since ACR-N1 (ADR-086/087), through ONE read-only catalog tool whose answers this same
    // narrator renders (AnalyticsQueryToolSource). ACR-E keeps telemetry itself additive,
    // schema-versioned CONTEXT — never tools.
    //
    // The unit system is a USER PREFERENCE (Phase 16), resolved once here from the
    // preference store. An absent or unrecognised stored value falls back to METRIC rather
    // than throwing: this is a stored preference, not a wire enum, and refusing to speak
    // because of an old preference value would be a worse failure than speaking in the
    // documented default unit.
    val analyticsUnits: Units =
        Units.byName((preferenceStore.get(UNITS_PREFERENCE_KEY)?.value as? Value.StringValue)?.v)

    /**
     * The analytics narrator, or null when analytics is disabled.
     *
     * Null is the safe default and keeps every pre-analytics construction site on exactly
     * the chain it had: with no leg bound, an analytics question reaches the model as any
     * other utterance does.
     */
    val analyticsNarrator: AnalyticsNarrator? = analyticsQueries?.let { queries ->
        AnalyticsNarrator(
            queries = queries,
            units = analyticsUnits,
            clock = clock,
            simulatedData = dataOrigin == com.aurocopilot.domain.analytics.VehicleDataOrigin.SIMULATED,
            // ADR-092: every analytics answer — rule leg AND ninth tool — asks the executor's policy
            // engine about each sensor it reads (denials audited). [executor] is declared below; the
            // gate only runs during a turn, after construction has finished.
            // ADR-094: under the turn's / tool call's id; a fresh id only with no turn in flight.
            sensorGate = com.aurocopilot.tooling.AnalyticsSensorGate { sensor, correlation ->
                executor.analyticsSensorAccess(sensor, correlation ?: ids())
            },
        )
    }

    // P7 (ADR-052): the resolved platform-TTS binding — the explicit binding wins; when only
    // a factory is supplied, the work directory comes with it (a caller that owns the Context
    // owns the directory choice — the graph never invents a path). Null keeps the fixture.
    private val resolvedPlatformTts: PlatformTtsBinding? = platformTts
        ?: platformTtsFactory?.let { factory -> PlatformTtsBinding(factory, platformTtsWorkDirectory) }

    // ---- L4 knowledge half: corpus + hybrid retrieval (rung 23, ADR-039) ----
    //
    // The embedding provider is FITTED from the corpus text rather than hashed. The previous
    // binding was `HashingEmbeddingProvider`, whose own KDoc calls it a development stub and
    // whose measured effect was that the dense half of the pipeline was noise — the scorecard
    // recorded "hash embedder ⇒ lexical≈vector≈hybrid", i.e. it could not be distinguished
    // from lexical retrieval at all.
    //
    // This is NOT an embedding-model selection: the embedding cell stays OPEN — MODEL BENCHMARK
    // (Phase 0.4 §27; roadmap §30.7). `TermVectorEmbeddingProvider` is model-free and lexical
    // by construction, so nothing here claims semantic capability — it is a measured baseline
    // that a benchmarked model must beat (ADR-039 records both numbers).
    //
    // `fitOrNull` rather than `fit`: a corpus with no tokenizable text yields an empty
    // vocabulary, and a provider that cannot produce a vector must be bound as UNBOUND (`null`)
    // so retrieval degrades to lexical — not bound and then crashing inside VectorIndex
    // (ADR-039 D5).
    // Rung 29 (ADR-065, D7 as amended): the parsed OKF bundle, when one was supplied. Parsing
    // happens here so malformed JSON or an unsupported version fails at construction — not at
    // the first query, and never as a quiet fall back to the fixture corpus.
    private val okfBundle: OpenKnowledgeFormat? = okfBundleJson?.let { json ->
        OpenKnowledgeFormat.parse(json).also { OpenKnowledgeFormat.validateFormatVersion(it) }
    }

    // The text the embedding provider is FITTED from is the text the corpus will actually hold:
    // the bundle's usable documents when one was supplied, the fixtures otherwise. Fitting over
    // the wrong set would leave the dense half weighted to a corpus that is not there.
    private val ragSourceTexts: List<String> = okfBundle
        ?.documents?.filter { it.validate().isEmpty() }?.map { it.text.orEmpty() }
        ?: knowledgeDocuments.map { it.text }

    private val ragEmbeddingProvider = TermVectorEmbeddingProvider.fitOrNull(ragSourceTexts)

    // The reranker port gains its first production consumer (ADR-039). Deterministic and
    // model-free; the reranking MODEL cell likewise stays OPEN.
    private val ragReranker = QueryCoverageReranker()

    /** ADR-161: one relevance check for retrieval and for both answering legs. */
    private val ragRelevance = com.aurocopilot.rag.CorpusRelevance(ragSourceTexts)

    /**
     * The L4 corpus itself, held so the knowledge leg can turn a retrieved chunk into a citation
     * (retrieval results deliberately carry evidence, not titles). Read-only outside this graph.
     */
    private val ragCorpus: KnowledgeCorpus = when (val bundle = okfBundle) {
        null -> KnowledgeCorpus.ingest(
            rawDocuments = knowledgeDocuments,
            chunker = Chunker(),
            embeddingProvider = ragEmbeddingProvider,
            ids = ids,
        ).corpus

        else -> {
            // ADR-065: the OKF ingestor is the corpus's ingestion path, so the format is not a
            // correct implementation with no production caller — the smell ADR-039 had to close
            // for the `Reranker` port. Ingestion is all-or-nothing here: a refused bundle stops
            // construction instead of yielding a corpus that is quietly not what was asked for.
            val corpus = KnowledgeCorpus.empty()
            // Deterministic chunk ids, sequenced in bundle order: retrieval breaks score TIES by
            // chunk id (HybridRetriever.fuse, QueryCoverageReranker), so random ids made the same
            // question cite different sections on different launches — measured: the knowledge
            // eval flipped between 0.700 and 0.667 across identical runs. Same bundle, same ids.
            var chunkSequence = 0L
            val corpusIds: () -> UUID = { UUID(OKF_CHUNK_ID_MSB, chunkSequence++) }
            val report = OpenKnowledgeIngestor(corpus, Chunker(), ragEmbeddingProvider, corpusIds)
                .ingestAndReplace(bundle, corpusVersion = 1)
            require(report.problem == null) {
                "the supplied OKF bundle cannot seed the knowledge corpus: ${report.problem}"
            }
            corpus
        }
    }

    private val modelOverridden: Boolean = slmOverride != null
    private val boundSlm: SlmBinding = slmBinding

    /**
     * Plan Phase 6: what the language model can do right now, for the System surface — a closed
     * vocabulary so the shell renders it without naming any engine type. Never blocks on an
     * inference in flight.
     */
    fun modelStatus(): ModelStatus {
        if (modelOverridden) return ModelStatus.OVERRIDDEN
        inProcessEngine?.let { engine -> return modelStatusFor(engine.availability()) }
        return when (boundSlm) {
            SlmBinding.FAKE -> ModelStatus.DEMO_SCRIPT
            SlmBinding.LLAMA_SERVER_DEVICE, SlmBinding.LLAMA_SERVER_JVM -> ModelStatus.LOCAL_SERVER
            SlmBinding.IN_PROCESS_GGUF -> ModelStatus.ON_DEVICE_UNAVAILABLE
        }
    }

    /** Plan Phase 6: how many knowledge sections the corpus holds — the System surface's line. */
    val knowledgeSectionCount: Int get() = ragCorpus.currentDocuments.size

    val ragOrchestrator: RAGOrchestratorPort =
        RagOrchestrator(
            ragCorpus,
            ragEmbeddingProvider,
            reranker = ragReranker,
            queryRewriter = com.aurocopilot.rag.WordFormQueryRewriter(ragSourceTexts),
            relevance = ragRelevance,
        )


    /**
     * A retrieved chunk → its citation, from the corpus the graph owns. Null if it vanished, or if it is the bundle's
     * own index page (ADR-149): that page says how the knowledge base is organised, nothing about the car or the app,
     * and with function words no longer counted it was quoted for "can you open the sunroof" on the word "Open"
     * (Open Knowledge Format).
     */
    private fun describeSection(chunkId: UUID, documentId: UUID): RagKnowledgeTurnLeg.SectionDescription? {
        val document = ragCorpus.currentDocuments.firstOrNull { it.documentId == documentId } ?: return null
        val chunk = document.chunks.firstOrNull { it.chunkId == chunkId } ?: return null
        if (chunk.metadata.category == INDEX_CONCEPT_TYPE) return null
        return RagKnowledgeTurnLeg.SectionDescription(
            title = document.title,
            conceptId = document.source,
            trustLevel = document.trustLevel.wire,
            safetyCritical = chunk.metadata.sourceType == OkfMarkdownBundle.SAFETY_CRITICAL_SOURCE_TYPE,
        )
    }

    // ---- model seam (D2): the deterministic fake is the default LocalModelProvider ----
    // ADR-028 D5: the default binding stays the scripted fake — the deterministic CI gate
    // and the demo are model-independent. The REAL engine is an explicit opt-in override
    // (slmOverride), which binds OnDeviceSlmProvider over the given OnDeviceLlmInference
    // seam (e.g. LlamaServerInference for the Sprint 15 llama-server rung) at the SAME
    // port, with the SAME fail-closed decode path (SlmOutputDecoder) and audit.
    init {
        // Rung 26 (ADR-042 D2): a streaming transport without the engine it mirrors is a
        // half-bound provider — fail at construction, not at the first barge-in-adjacent turn.
        // The inverse state (slmOverride alone, streaming unbound) is the legal ADR-028
        // rung: streamGenerate then fails closed at the turn, exactly as rungs 15–25 did.
        require(streamingOverride == null || slmOverride != null) {
            "streamingOverride without slmOverride: a streaming transport has no model behind it — " +
                "bind the engine it mirrors (ADR-042 D2)"
        }
        // P7 (ADR-052): a factory without a stated work directory is a half-specified binding.
        require(platformTtsFactory == null || platformTtsWorkDirectory != DEFAULT_TTS_WORK_DIR) {
            "platformTtsFactory without platformTtsWorkDirectory: synthesized WAV files need a " +
                "caller-owned transient directory — pass one explicitly (ADR-052)"
        }
    }

    /**
     * Plan Phase 2: the in-process engine when that binding is selected (and no explicit override
     * names another), exposed so the System surface can state its availability and [close] can
     * free the native model.
     */
    val inProcessEngine: InProcessGgufInference? =
        if (slmOverride == null && slmBinding == SlmBinding.IN_PROCESS_GGUF) {
            InProcessGgufInference(
                modelPath = requireNotNull(slmModelDirectory) {
                    "SlmBinding.IN_PROCESS_GGUF needs slmModelDirectory — where side-loaded models live"
                }.resolve(
                    // A bare file name only — a path in it can never leave the models directory.
                    slmModelFile?.takeIf { it.isNotBlank() }?.substringAfterLast('/')?.substringAfterLast('\\')
                        ?: InProcessGgufInference.MODEL_FILE_NAME,
                ),
                memoryProbe = modelMemoryProbe,
            )
        } else null

    /**
     * Loads the in-process model and prepares its prompt before the first request. Off the main thread, please. False
     * when there is nothing to do or it cannot be done now; the first request then loads it, or states why not.
     */
    fun warmUpModel(): Boolean = inProcessEngine?.warmUp() ?: false

    /** ADR-164: what the model behind a server binding writes, by the model file's name. */
    private val servedEnvelope = com.aurocopilot.agent.slm.EnvelopeShape.forModel(slmModelFile)

    val model: LocalModelProvider = slmOverride
        ?.let { engine: OnDeviceLlmInference ->
            OnDeviceSlmProvider(
                modelHandle = engine,
                streamingHandle = streamingOverride,
                idGenerator = ids,
                clock = clock,
                audit = auditLog,
                envelope = servedEnvelope,
            )
        }
        // P7 (ADR-052): the config seam — an explicit transport selection, then the fake.
        // The explicit slmOverride still wins over the enum: a caller that named a transport
        // object named its engine precisely.
        ?: when (slmBinding) {
            SlmBinding.FAKE ->
                FakeSlmProvider(script = modelScript, idGenerator = ids, clock = clock, audit = auditLog)
            SlmBinding.LLAMA_SERVER_DEVICE ->
                OnDeviceSlmProvider(
                    // P13 (ADR-060): the endpoint is a caller-supplied fact, not a literal.
                    modelHandle = LlamaServerInferenceDeviceCapable(
                        baseUrl = slmBaseUrl ?: LlamaServerInference.DEFAULT_BASE_URL,
                        envelope = servedEnvelope,
                    ),
                    streamingHandle = streamingOverride,
                    idGenerator = ids,
                    clock = clock,
                    audit = auditLog,
                    envelope = servedEnvelope,
                )
            SlmBinding.IN_PROCESS_GGUF ->
                OnDeviceSlmProvider(
                    modelHandle = requireNotNull(inProcessEngine),
                    streamingHandle = streamingOverride,
                    idGenerator = ids,
                    clock = clock,
                    audit = auditLog,
                    envelope = requireNotNull(inProcessEngine).envelope,
                )
            SlmBinding.LLAMA_SERVER_JVM ->
                OnDeviceSlmProvider(
                    modelHandle = LlamaServerInference(
                        baseUrl = slmBaseUrl ?: LlamaServerInference.DEFAULT_BASE_URL,
                        envelope = servedEnvelope,
                    ),
                    streamingHandle = streamingOverride,
                    idGenerator = ids,
                    clock = clock,
                    audit = auditLog,
                    envelope = servedEnvelope,
                )
        }

    /**
     * The multi-source context graph (scenario 16): vehicle + memory + knowledge. ADR-104: also the
     * grounded chat leg's orchestrator in the LIVE turn path (questions only; commands never).
     */
    val agentGraph = MultiSourceAgentGraph(
        adapter = adapter,
        capabilityRegistry = capabilityRegistry,
        rag = ragOrchestrator,
        preferenceStore = preferenceStore,
        vehicleMemoryStore = vehicleMemoryStore,
        conversationStore = conversationStore,
        audit = auditLog,
    )

    /**
     * ADR-104 (ACR-C1): the free-text engine the grounded chat leg writes answers with — the SAME
     * engine the SLM binding names (a loopback llama-server, or the in-process GGUF model). The
     * scripted FAKE binding, and an explicit intent-engine override, bind none: the leg then answers
     * with the extractive quote, byte-identical to the leg it replaces. An explicit
     * [chatGeneratorOverride] wins (tests, the chat eval).
     */
    val chatGenerator: com.aurocopilot.agent.chat.TextGenerationPort? = chatGeneratorOverride
        ?: if (slmOverride != null) null else when (slmBinding) {
            SlmBinding.FAKE -> null
            SlmBinding.LLAMA_SERVER_DEVICE, SlmBinding.LLAMA_SERVER_JVM ->
                com.aurocopilot.app.engine.LlamaServerTextGeneration(baseUrl = slmBaseUrl ?: LlamaServerInference.DEFAULT_BASE_URL)
            SlmBinding.IN_PROCESS_GGUF -> requireNotNull(inProcessEngine).textGeneration()
        }

    /**
     * Plan Phase 4 / ADR-104: the knowledge leg — bound only when an OKF bundle seeds the corpus (the
     * shipped app always supplies one); the fixture corpus the JVM demo runs on stays leg-free, so
     * every scored §28 outcome is unchanged by construction. ADR-104: the GROUNDED CHAT leg over the
     * context graph and [chatGenerator], with the extractive leg as its floor.
     */
    val knowledgeLeg: KnowledgeTurnLeg? = okfBundle?.let {
        com.aurocopilot.agent.chat.GroundedChatLeg(
            contextGraph = agentGraph,
            describe = ::describeSection,
            generator = chatGenerator,
            fallback = RagKnowledgeTurnLeg(rag = ragOrchestrator, describe = ::describeSection, relevance = ragRelevance),
            observer = chatObserver,
            relevance = ragRelevance,
        )
    }

    // ---- L3 components ----
    // ADR-111: the head unit's OBD-II link reads the engine and controls nothing.
    // ADR-131: a verified reply from a simulated vehicle says so in its own words.
    // ADR-135 (ACR-H3): an INFO_ONLY device has no vehicle connection at all, and says so.
    val responder = TurnResponder(
        readOnlyConnection = dataOrigin == VehicleDataOrigin.OBD_ADAPTER,
        simulatedVehicle = dataOrigin == VehicleDataOrigin.SIMULATED,
        noVehicleConnection = dataOrigin == VehicleDataOrigin.INFO_ONLY,
    )
    val parser = StructuredGenerationParser(toolRegistry, ids, clock)
    val executor = CommandExecutor(
        adapter = adapter,
        capabilityRegistry = capabilityRegistry,
        permissionState = permissions,
        lifecycle = CommandLifecycleTracker(clock = clock, audit = auditLog),
        idGenerator = ids,
        clock = clock,
        audit = auditLog,
        policyConfiguration = policyConfiguration,
        // ACR-N1: the ninth tool's analytics arm — the same narrator the rule leg uses,
        // one wording authority. Unbound (no analytics runnable) leaves the tool registered
        // but its reads refuse fail-closed rather than improvising an adapter read.
        analytics = analyticsNarrator?.let(::AnalyticsQueryToolSource),
    )
    val assembler = ContextAssembler(
        adapter = adapter,
        capabilityRegistry = capabilityRegistry,
        conversationManager = conversationManager,
        knowledgeSource = RagKnowledgeSourceAdapter(ragOrchestrator),
        preferenceSource = PreferenceUserSourceAdapter(preferenceStore),
        // P10 (ADR-054): the driving-context seam gains its production source — the speed
        // read through the adapter's OWN port (no new vehicle surface), fail-closed: any
        // read failure means NO driving context, never a guessed value.
        drivingContextSource = drivingContextSource ?: adapterDrivingContext(),
        clock = clock,
    )

    /**
     * P10 (ADR-054) + ADR-062: the production [DrivingContextSource] — two independent reads
     * per assemble.
     *
     *  - The SPEED read keeps P10's rule: it binds only when discovery reports VEHICLE_SPEED
     *    present and readable (§14) — a vehicle that does not report speed gets no speed read,
     *    and a refused/failed read yields no speed, never a guessed value.
     *  - The DRIVING-STATE read asks the adapter's own [VehicleAdapter.drivingState] port
     *    unconditionally: UX restrictions come from CarService's driving-state service and
     *    exist whether or not the speed property is exposed, so a known mode must flow even
     *    when speed is absent (ADR-062).
     *  - Fail-closed mapping into spec §9: each read's failure erases only that read. A context
     *    is produced when it has something to say — a real speed, a real gear, or a driving state
     *    other than [UxMode.UNKNOWN]. UNKNOWN with no speed yields ABSENT context (the P10 "no source work"
     * answer), never a guessed value; when a context does exist its `uxMode` carries the
     * adapter's answer verbatim, UNKNOWN included — a consumer gating on it treats UNKNOWN as
     * the restrictive member.
     *
     * Rung 2 (ADR-083, ACR-070 ACR-E): the GEAR read keeps the same per-read rule and binds
     * only when discovery reports GEAR_SELECTION present and readable — the raw VHAL enum
     * code flows verbatim into `DrivingContext.gear` (translating to a label is the
     * presentation layer's job, via the unknown-rejecting decode table — an unrecognised
     * code never coerces into a neighbouring gear). ADR-054 D2's recorded null is discharged:
     * a vehicle that does not publish gear still yields gear = null — the honest absence,
     * never a guessed value.
     */
    private fun adapterDrivingContext(): DrivingContextSource {
        val speedCapability = capabilityRegistry.find("VEHICLE_SPEED")
        val speedReadable =
            speedCapability != null && speedCapability.supported && speedCapability.readable
        val gearCapability = capabilityRegistry.find("GEAR_SELECTION")
        val gearReadable =
            gearCapability != null && gearCapability.supported && gearCapability.readable
        return DrivingContextSource {
            val speed = if (speedReadable) {
                try {
                    adapter.getProperty("VEHICLE_SPEED") as? Value.NumberValue
                } catch (e: VehicleAdapterException) {
                    null
                }
            } else {
                null
            }
            val gear = if (gearReadable) {
                try {
                    adapter.getProperty("GEAR_SELECTION") as? Value.NumberValue
                } catch (e: VehicleAdapterException) {
                    null
                }
            } else {
                null
            }
            val uxMode = adapter.drivingState()
            if (speed == null && gear == null && uxMode == UxMode.UNKNOWN) {
                null
            } else {
                com.aurocopilot.agent.context.DrivingContext(
                    speed = speed,
                    gear = gear,
                    uxMode = uxMode,
                )
            }
        }
    }

    /**
     * Sprint 14 (ADR-027): the §13.2 confirmation closure — the single pending registry
     * + re-drive/deny executor. One instance, shared by both channel processors.
     */
    val confirmationRegistry = ConfirmationCorrelationRegistry(clock = clock)
    val confirmationExecutor = ConfirmationExecutor(
        commandExecutor = executor,
        registry = confirmationRegistry,
        audit = auditLog,
        clock = clock,
    )

    /** Sprint 11 group-read binding (ADR-023 D1): read tools expand against the registry. */
    val groupRead = GroupReadExecutor(
        commandExecutor = executor,
        capabilityRegistry = capabilityRegistry,
        idGenerator = ids,
        clock = clock,
    )

    /** The production text-turn pipeline (Sprint 12): the full freeze-§8 chain per turn. */
    val textTurns = CommandTurnProcessor(
        conversationManager = conversationManager,
        assembler = assembler,
        model = model,
        parser = parser,
        executor = executor,
        responder = responder,
        toolRegistry = toolRegistry,
        groupRead = groupRead,
        confirmations = confirmationExecutor,
        audit = auditLog,
        recorder = conversationRecorder,
        decodeProgress = decodeProgress,
        analytics = analyticsNarrator,
        knowledge = knowledgeLeg,
        // ADR-089: the activity log's producer — a contained mirror, never a decision point.
        turnObserver = if (activityLogFile != null || turnDecisionObserver != null) {
            { outcome, channel ->
                if (activityLogFile != null) recordTurnActivity(outcome, channel)
                turnDecisionObserver?.invoke(outcome.decidedBy)
            }
        } else {
            null
        },
        commandParser = if (deterministicCommands) com.aurocopilot.agent.command.CommandPatternParser(ids, clock) else null,
        // ADR-134: the same switch: a run proving the model must not have its reads answered by rules.
        stateQuestions = if (deterministicCommands) com.aurocopilot.agent.command.StateQuestionParser(ids, clock) else null,
        // ACR-R1: the same switch. The step's base is the vehicle read context assembly takes (ADR-019 D2: it throws on
        // failure, which the leg turns into a question for the number), on the capabilities discovery reported.
        relativeCommands = if (deterministicCommands) {
            com.aurocopilot.agent.command.RelativeCommandLeg(adapter::getVehicleState, capabilityRegistry, toolRegistry = toolRegistry)
        } else {
            null
        },
        toolRouter = toolRouting?.let { com.aurocopilot.agent.routing.ToolRouter(toolRegistry, it, ids, clock) },
    )

    /**
     * ADR-129: the catalog as an in-process MCP server, one per client, over [textTurns]. Creating one opens
     * nothing: a transport is the caller's. [onPendingConfirmation] gets each write waiting on the driver, so
     * the host can put the question to them and answer through `textTurns.processConfirmation`.
     */
    fun localMcpServer(
        onPendingConfirmation: (com.aurocopilot.agent.conversation.PendingConfirmation) -> Unit = {},
    ): com.aurocopilot.agent.mcp.LocalMcpServer {
        val session = textTurns.openSession()
        return com.aurocopilot.agent.mcp.LocalMcpServer(
            registry = toolRegistry,
            invoke = { call ->
                textTurns.invokeTool(session, call.toolName, call.arguments, call.utterance, call.language)
            },
            onPendingConfirmation = onPendingConfirmation,
        )
    }

    /**
     * ADR-089: the retention sweep over everything this device records — completed trips, the
     * activity log, and saved conversation turns (the §20 conversation store; its own consent gate
     * still decides what is saved at all). Null without a retention policy file. The shell runs it
     * at start-up and periodically; it prunes nothing while the policy cannot be read.
     */
    val retentionSweeper: com.aurocopilot.domain.analytics.RetentionSweeper? = retentionPolicy?.let { policy ->
        com.aurocopilot.domain.analytics.RetentionSweeper(
            policy = policy,
            trips = vehicleRepository?.let { repo -> com.aurocopilot.domain.analytics.RetentionTarget(repo::removeTripsEndedBefore) },
            activity = activityLog,
            // ADR-089 (guardian): an age-based purge REWRITES the durable store, and a rewrite is a
            // gated write — refused while the driver has revoked conversation saving. Pruning then
            // would empty memory but not the disk, and report counts the file does not reflect. So
            // with a durable store and the scope revoked, the purge waits (0 removed) until saving is
            // allowed again; the driver's own "clear" is a deletion and works in every state.
            conversation = com.aurocopilot.domain.analytics.RetentionTarget { cutoff ->
                val durableAndRevoked = memoryDirectory != null &&
                    !memoryPersistence.allowsPersistence(com.aurocopilot.memory.MemoryStoreId.CONVERSATION)
                if (durableAndRevoked) 0 else conversationStore.purgeOlderThan(cutoff)
            },
            clock = clock,
            drivingData = drivingDataArchive,
            drivingSignals = drivingDataArchive,
            clockStore = retentionPolicyFile?.let {
                com.aurocopilot.vehicleintegration.analytics.JsonSweepClockStore(it.resolveSibling(RETENTION_CLOCK_FILE_NAME))
            },
        )
    }

    /**
     * The L2→L3 voice turn API (ADR-020 D1/D2). Sprint 13 (ADR-026): voice turns DELEGATE
     * to the production text-turn orchestrator after the ASR-confidence gate, so spoken
     * commands run the SAME freeze-§8 chain (policy → authorize → execute → observe →
     * verify) with verification-gated wording — one execution chain for both channels,
     * no duplicated pipeline, no new module edge (both processors live in `:agent`).
     */
    val voiceTurns = VoiceTurnProcessor(
        conversationManager = conversationManager,
        assembler = assembler,
        model = model,
        responder = responder,
        audit = auditLog,
        delegate = textTurns,
    )

    /** L2 speaker sink — kept as a field so the demo/tests can inspect played audio. */
    val speaker: RecordingSpeaker = speaker

    // Rung 25 (ADR-041): real audio, when opted in. Both ends are bound together because
    // push-to-talk is ONE interaction with two ends, and a microphone without a speaker would
    // leave a driver able to speak to a car that cannot answer.
    private val androidCapture: AudioCaptureProvider? = pushToTalkHeld?.let { held ->
        // ADR-105: a real microphone ends the capture when the driver stops talking (or never
        // starts), not at the 30 s bound — the precondition for a spoken back-and-forth.
        AndroidAudioCapture(
            pcm = AudioRecordPcmFactory(),
            keepsCapturing = held,
            endpointer = { com.aurocopilot.voice.SpeechEndpointer() },
            onCaptureEnded = captureEnded ?: {},
        )
    }

    private val androidSpeaker: Speaker? = pushToTalkHeld?.let {
        AndroidAudioTrackSpeaker(pcm = AudioTrackPcmFactory())
    }

    /**
     * P14 (ADR-061): the ASR provider the voice session runs. `FAKE` is the fixture, exactly
     * as every rung before this one; `LOCAL_SERVER` binds the real engine transport. The two
     * are mutually exclusive by construction — a real binding never composes with the fixture,
     * so there is no path on which a broken engine silently reads a script instead.
     */
    /** ADR-089: the language the driver speaks: the selected driver's when one is set, the shell's choice otherwise. */
    internal val spokenLanguage: () -> com.aurocopilot.domain.Language = {
        when (driverRoster?.active?.language) {
            com.aurocopilot.domain.analytics.ProfileLanguage.EN -> com.aurocopilot.domain.Language.EN
            com.aurocopilot.domain.analytics.ProfileLanguage.UR -> com.aurocopilot.domain.Language.UR_SCRIPT
            null -> asrLanguage()
        }
    }

    /** ACR-H6 (ADR-140): kept as a field so [close] can free the native model. */
    private val inProcessAsr: com.aurocopilot.app.engine.InProcessWhisperInference? =
        if (asrBinding == AsrBinding.IN_PROCESS_WHISPER) {
            com.aurocopilot.app.engine.InProcessWhisperInference(
                modelPath = requireNotNull(slmModelDirectory) {
                    "AsrBinding.IN_PROCESS_WHISPER needs slmModelDirectory: side-loaded models live there"
                }.resolve(
                    asrModelFile?.takeIf { it.isNotBlank() }?.substringAfterLast('/')?.substringAfterLast('\\')
                        ?: com.aurocopilot.app.engine.InProcessWhisperInference.MODEL_FILE_NAME,
                ),
                // ADR-140 (guardian M3): the same rule as the platform recognizer.
                language = { if (spokenLanguage() == com.aurocopilot.domain.Language.UR_SCRIPT) "ur" else "en" },
                memoryProbe = modelMemoryProbe,
            )
        } else {
            null
        }

    private val resolvedAsr: com.aurocopilot.voice.StreamingAsrProvider = when (asrBinding) {
        AsrBinding.FAKE -> FakeStreamingAsrProvider()
        AsrBinding.IN_PROCESS_WHISPER -> OnDeviceAsrProvider(inference = requireNotNull(inProcessAsr))
        AsrBinding.LOCAL_SERVER -> OnDeviceAsrProvider(
            inference = LocalAsrServerInference(
                baseUrl = asrServerBaseUrl ?: LocalAsrServerInference.DEFAULT_BASE_URL,
                // ADR-107: the language the driver speaks, as the platform binding is told it.
                language = { if (asrLanguage() == com.aurocopilot.domain.Language.UR_SCRIPT) "ur" else "en" },
            ),
        )
        AsrBinding.PLATFORM_ON_DEVICE -> OnDeviceAsrProvider(
            inference = com.aurocopilot.app.engine.PlatformOnDeviceAsrInference(
                engines = requireNotNull(platformAsrFactory) {
                    "AuroCopilotGraph: asrBinding=PLATFORM_ON_DEVICE needs a platformAsrFactory — the shell supplies it"
                },
                // ADR-089: the selected driver's language wins; the shell's choice otherwise.
                languageTag = { com.aurocopilot.app.engine.asrLocaleTagFor(spokenLanguage()) },
            ),
            // No defaultLanguage: the session's LanguageIdentifier labels the transcript.
        )
    }

    /** L2 voice session with the deterministic fixture providers (D2). */
    val voiceSession = VoiceSession(
        // ADR-105: a microphone utterance keeps its mid-sentence pauses (the same span the
        // endpointer waits through); the fixture rungs keep the split-at-first-silence detector.
        vad = if (androidCapture != null || microphoneAudio) {
            EnergyVoiceActivityDetector(maxPauseChunks = com.aurocopilot.voice.SpeechEndpointer.MATCHING_PAUSE_CHUNKS)
        } else {
            EnergyVoiceActivityDetector()
        },
        asr = resolvedAsr,
        // Rung 25 (ADR-041 D5): platform TTS when opted in, the fixture otherwise. A synthesis
        // failure lands on the session's existing §30 path, so a car with no voice for a reply's
        // language shows that reply as TEXT instead of reading Urdu words with an English voice.
        // P7 (ADR-052): the resolved binding, not the raw parameter — the factory-only path
        // reaches the session through the same ternary.
        tts = resolvedPlatformTts?.let { AndroidPlatformTts(it.engineFactory, it.workDirectory) } ?: FakeTtsProvider(),
        languageIdentifier = LanguageIdentifier(),
        processor = voiceTurns,
        // A FAN-OUT, not a substitution: the recording sink stays in the chain, so every
        // existing assertion about what was spoken still holds when a real speaker is bound.
        // Substituting would either silence the device or break the deterministic rung.
        speaker = FanOutSpeaker.of(speaker, androidSpeaker),
        playbackScope = playbackScope,
        captureProvider = androidCapture,
    )

    /**
     * ADR-045: the push-to-talk seam for the shell, implemented over [voiceSession] — the
     * `:ui` interface exists precisely so `:aaos-shell` never needs a `:voice` type (no
     * dependency-set widening, no ACR; see `PushToTalkController`'s KDoc). This is the
     * FIRST production caller of the rung-25 `pushToTalk` capture path.
     */
    fun pushToTalkController(): com.aurocopilot.ui.PushToTalkController =
        com.aurocopilot.app.voice.PushToTalkControllerFactory.controller(voiceSession)

    /**
     * P8 (ADR-057): the session-backed §13.2 answer path — the shell submits the WORD for a
     * confirmation raised by a SPOKEN turn; the real pending stays inside the session.
     */
    fun voiceAnswerConfirmation(answer: String, language: com.aurocopilot.domain.Language?): com.aurocopilot.ui.UiAnswerOutcome =
        com.aurocopilot.app.voice.PushToTalkControllerFactory.confirmationAnswerer(voiceSession)
            .answer(answer, language)


    /**
     * Redesign rung (ADR-102): one bounded run of the multi-source context graph, reported as plain
     * data for the System surface's agent-graph explorer — which route the router chose, which nodes
     * executed in order, how it ended, and how much context each source contributed.
     *
     * ACTS ON NOTHING by construction: graph nodes hold no ToolCall, VehicleCommand or PolicyDecision
     * (GraphState's KDoc), so a probe reads vehicle state, memory and knowledge and never acts on the
     * car or the stores. The one write: a run ending FAILED/TIMEOUT appends an audit event (with this
     * probe's synthetic turn id). Live turns do not go through this graph. It runs the same bounded
     * runner the scenario-16 demo runs. Call it off the main thread — the vehicle node reads the adapter.
     */
    fun traceContextGraph(utterance: String): ContextGraphTrace {
        val result = agentGraph.execute(
            com.aurocopilot.agent.graph.AgentGraphRequest(utterance, java.util.UUID.randomUUID(), java.util.UUID.randomUUID()),
        )
        val state = result.state
        return ContextGraphTrace(
            route = state.route?.name,
            nodes = result.trace.map { it.wire },
            terminal = result.terminal.name,
            steps = result.stepsTaken,
            vehicleSignals = state.vehicleContext?.properties?.size ?: 0,
            memoryNotes = state.vehicleMemoryNotes.size + state.conversationNotes.size +
                (state.preferenceContext?.preferences?.size ?: 0),
            knowledgePassages = state.knowledge?.chunks?.size ?: 0,
            disclosures = state.disclosures.size,
        )
    }

    companion object {
        /** The OKF type of the bundle's navigation page; never cited as an answer (ADR-149). */
        private const val INDEX_CONCEPT_TYPE = "index"

        /**
         * ADR-102: every node the context graph CAN visit, in the order the explorer draws them —
         * the closed Phase 0.4 §22 vocabulary minus the two nodes this graph does not register
         * (context_planner, answer_generate: answers come from the deterministic turn path).
         */
        val CONTEXT_GRAPH_NODES: List<String> = listOf(
            com.aurocopilot.agent.graph.GraphNodeName.QUERY_ROUTER,
            com.aurocopilot.agent.graph.GraphNodeName.VEHICLE_CONTEXT_FETCH,
            com.aurocopilot.agent.graph.GraphNodeName.MEMORY_LOOKUP,
            com.aurocopilot.agent.graph.GraphNodeName.RAG_RETRIEVE,
            com.aurocopilot.agent.graph.GraphNodeName.RERANK,
            com.aurocopilot.agent.graph.GraphNodeName.CONTEXT_ASSEMBLE,
            com.aurocopilot.agent.graph.GraphNodeName.CLARIFICATION,
        ).map { it.wire }

        /** ADR-102: the bounds every context-graph run executes under (Phase 0.4 §23), for the explorer. */
        const val CONTEXT_GRAPH_MAX_STEPS: Int = com.aurocopilot.agent.graph.GraphBounds.DEFAULT_MAX_STEPS
        const val CONTEXT_GRAPH_MAX_EXPANSIONS: Int = com.aurocopilot.agent.graph.GraphBounds.DEFAULT_MAX_CONTEXT_EXPANSION
        const val CONTEXT_GRAPH_MAX_TOOL_CALLS: Int = com.aurocopilot.agent.graph.GraphBounds.DEFAULT_MAX_TOOL_CALLS

        /** High bits of the shipped corpus's deterministic chunk ids ("0KF" + chunk). */
        private const val OKF_CHUNK_ID_MSB: Long = 0x0_0CF_C4C0_0000_0000L

        /** `trips.json` → `trips.simulated.json`: the SIMULATED graph's own trip-history file. */
        internal fun simulatedSibling(path: java.nio.file.Path): java.nio.file.Path {
            val name = path.fileName.toString()
            val stem = name.substringBeforeLast(".", name)
            val extension = if ("." in name) "." + name.substringAfterLast(".") else ""
            return path.resolveSibling("$stem.simulated$extension")
        }

        /**
         * ADR-092: `activity.json` → `activity.json.key`, the pure-JVM custody of the activity log's
         * at-rest key — beside the log it seals, so the two always travel (and are erased) together.
         */
        internal fun activityKeyFile(log: java.nio.file.Path): java.nio.file.Path =
            log.resolveSibling("${log.fileName}.key")

        /**
         * P6 (ADR-056): the vehicle-memory scope the graph reads and writes. Same literal as
         * [com.aurocopilot.agent.graph.MultiSourceAgentGraph.DEFAULT_VEHICLE_SCOPE], spelled
         * here because `:app` should not depend on the graph module's constant for a name its
         * own writer needs; the two MUST agree and the wiring test pins that.
         */
        const val VEHICLE_MEMORY_SCOPE = "default_vehicle"

        /**
         * Preference key holding the driver's unit system. The stored value is the
         * [com.aurocopilot.agent.analytics.Units] constant NAME (`METRIC` / `IMPERIAL`),
         * resolved to a display system at the composition root — the conversion itself is
         * deterministic application logic, never a model instruction.
         */
        const val UNITS_PREFERENCE_KEY = "analytics.unit_system"

        /** P7 (ADR-052): the sentinel the init require compares against — never a real cwd. */
        val DEFAULT_TTS_WORK_DIR: java.nio.file.Path = java.nio.file.Paths.get(".")

        /**
         * Sprint 21 (ADR-037): erases every stored payload in a durable-memory [directory] — the
         * recovery action for the state ADR-035 D5 deliberately makes fatal.
         *
         * D5 is right that a store must not start empty over an undecodable payload (a wiped
         * history must never present as a fresh install), but that left an unreadable snapshot as
         * an app that cannot start at all — the gap ADR-035 N7 recorded as "the shell has no
         * recovery path". This is that path, and it lives here rather than in the shell because
         * the composition root owns the engine choice and the store ids: the caller names only a
         * directory, never a file name or a [MemoryStoreId].
         *
         * @return the number of stores erased
         */
        fun clearMemoryDirectory(directory: java.nio.file.Path): Int {
            val storage = FileMemoryStorage(directory)
            val present = storage.stores()
            present.forEach { storage.delete(it) }
            // Sprint 24 (ADR-040): the key goes too, so the action means "unrecoverable" and
            // not "unlinked". Leaving it behind would let anyone holding a copy of the erased
            // directory read the next generation of payloads sealed under the same key — the
            // one outcome §20's erase must not produce. The next bind generates a fresh key.
            java.nio.file.Files.deleteIfExists(directory.resolve(AT_REST_KEY_FILE_NAME))
            // Rung 27 (ADR-040 D2/D3): the Keystore-custody rung seals the key material in a
            // second file beside the payloads; the one erase action removes it with the rest,
            // under the same contract as the plain key. The Keystore KEY itself survives app
            // erasure by design — the next bind mints a fresh payload key wrapped under it.
            java.nio.file.Files.deleteIfExists(directory.resolve(AndroidKeystoreKeySource.WRAPPED_KEY_FILE_NAME))
            return present.size
        }

        /** Fixture-grade knowledge corpus (scenarios 13/16). Honest labels: demo-authored. */
        val DEFAULT_KNOWLEDGE_DOCUMENTS: List<RawDocument> = listOf(
            RawDocument(
                title = "Cabin climate quick guide",
                source = "demo-corpus",
                version = "1.0",
                vehicleScope = "default_vehicle",
                language = "EN",
                trustLevelWire = "project_authored",
                category = "HVAC",
                publicationDate = "2026-01-01",
                sourceType = "guide",
                text = "The recommended cabin temperature for balanced comfort and economy " +
                    "is 22 degrees. Keep the fan speed moderate to reduce cabin noise.",
            ),
            RawDocument(
                title = "Tire pressure guide",
                source = "demo-corpus",
                version = "1.0",
                vehicleScope = "default_vehicle",
                language = "EN",
                trustLevelWire = "project_authored",
                category = "VEHICLE",
                publicationDate = "2026-01-01",
                sourceType = "guide",
                text = "The recommended tire pressure for this vehicle is 32 PSI when the " +
                    "tires are cold. Check pressure monthly and before long trips.",
            ),
        )
    }
}

/** Demo permission gate: every capability granted (the "everything granted" rung). */
object GrantAllPermissions : PermissionState {
    override fun granted(capabilityId: String): Boolean? = true
    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
}

/** Demo permission gate: nothing granted (drives scenario 8's denial path). */
object DenyAllPermissions : PermissionState {
    override fun granted(capabilityId: String): Boolean? = false
    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
}

/**
 * L2 speaker sink for the composition root: collects every chunk it plays (deterministic;
 * the real AAOS audio output binding lands with the shell rung — ADR-025 D4).
 */
open class RecordingSpeaker : Speaker {
    val chunks = ArrayList<AudioChunk>()
    override suspend fun play(chunk: AudioChunk) {
        chunks += chunk
    }
}

/**
 * ADR-102: one context-graph run as the System surface's explorer draws it. Plain values only —
 * node and route NAMES from the closed sets and counts, never utterance text, state or evidence — so
 * the shell needs no `:agent` type to render it.
 */
data class ContextGraphTrace(
    /** The router's choice (QueryRoute name); null when the run ended before routing. */
    val route: String?,
    /** Executed nodes in order, as Phase 0.4 §22 wire names. */
    val nodes: List<String>,
    /** The §23 terminal (GraphTerminal name). */
    val terminal: String,
    val steps: Int,
    val vehicleSignals: Int,
    val memoryNotes: Int,
    val knowledgePassages: Int,
    /** Degradation / conflict disclosures the run accumulated (stated, never hidden). */
    val disclosures: Int,
)

/**
 * Plan Phase 6: the language model's state as the System surface states it. Closed (spec §0): a
 * state this enum does not name is not rendered as some other one.
 */
enum class ModelStatus {
    /** The scripted demo model — understands only the demo phrases (no on-device model in this build). */
    DEMO_SCRIPT,
    /** A local model server the developer started (dev/eval transport). */
    LOCAL_SERVER,
    /** An explicit engine override (tests, eval). */
    OVERRIDDEN,
    ON_DEVICE_READY,
    /** On-device engine present; the model loads on the first turn. */
    ON_DEVICE_NOT_LOADED,
    /** On-device engine selected, but the model file has not been side-loaded. */
    ON_DEVICE_MODEL_ABSENT,
    /** On-device engine selected, but this build did not package the native library. */
    ON_DEVICE_ENGINE_ABSENT,
    /** ADR-134: the model is here, but this device does not have the memory free to load it now. */
    ON_DEVICE_NOT_ENOUGH_MEMORY,
    /** The model failed to load, or the engine was closed. */
    ON_DEVICE_UNAVAILABLE,
}

/** One status per engine state, closed, so a new state cannot compile without one. */
internal fun modelStatusFor(availability: InProcessGgufInference.Availability): ModelStatus = when (availability) {
    InProcessGgufInference.Availability.READY -> ModelStatus.ON_DEVICE_READY
    InProcessGgufInference.Availability.NOT_LOADED -> ModelStatus.ON_DEVICE_NOT_LOADED
    InProcessGgufInference.Availability.MODEL_FILE_ABSENT -> ModelStatus.ON_DEVICE_MODEL_ABSENT
    InProcessGgufInference.Availability.NATIVE_ENGINE_ABSENT -> ModelStatus.ON_DEVICE_ENGINE_ABSENT
    InProcessGgufInference.Availability.NOT_ENOUGH_MEMORY -> ModelStatus.ON_DEVICE_NOT_ENOUGH_MEMORY
    InProcessGgufInference.Availability.LOAD_FAILED,
    InProcessGgufInference.Availability.CLOSED,
    -> ModelStatus.ON_DEVICE_UNAVAILABLE
}

/**
 * ADR-099: the live adapter's borrowed link as the analytics module's transport, so the stored-codes
 * source reads over the same single ELM327 connection. Closing it leaves the link open.
 */
private class LiveLinkTransport(private val link: ObdLink) : com.aurocopilot.domain.analytics.ObdTransport {
    override fun send(command: String): String = link.send(command)
    override fun close() = link.close()
}

/** Security events kept in memory (oldest dropped first). */
private const val AUDIT_LOG_CAPACITY: Int = 256

/** Beside the retention file. Renaming it loses the reference, so the next cleanup is treated as a first one. */
private const val RETENTION_CLOCK_FILE_NAME: String = "retention-clock.json"
