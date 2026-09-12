package com.aurocopilot.app

import com.aurocopilot.agent.conversation.CommandTurnProcessor
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.graph.MultiSourceAgentGraph
import com.aurocopilot.agent.graph.PreferenceUserSourceAdapter
import com.aurocopilot.agent.graph.RagKnowledgeSourceAdapter
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.LocalModelProvider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.memory.ConversationMemoryStore
import com.aurocopilot.memory.InMemoryConversationMemoryStore
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.memory.InMemoryVehicleMemoryStore
import com.aurocopilot.memory.PreferenceMemoryStore
import com.aurocopilot.memory.VehicleMemoryStore
import com.aurocopilot.rag.Chunker
import com.aurocopilot.rag.HashingEmbeddingProvider
import com.aurocopilot.rag.KnowledgeCorpus
import com.aurocopilot.rag.RAGOrchestratorPort
import com.aurocopilot.rag.RagOrchestrator
import com.aurocopilot.rag.RawDocument
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.tooling.CommandExecutor
import com.aurocopilot.tooling.CommandLifecycleTracker
import com.aurocopilot.tooling.ConfirmationCorrelationRegistry
import com.aurocopilot.tooling.ConfirmationExecutor
import com.aurocopilot.tooling.GroupReadExecutor
import com.aurocopilot.tooling.ToolRegistry
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.EnergyVoiceActivityDetector
import com.aurocopilot.voice.LanguageIdentifier
import com.aurocopilot.voice.Speaker
import com.aurocopilot.voice.VoiceSession
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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
 * | `StreamingAsrProvider`     | `FakeStreamingAsrProvider`                 |
 * | `TtsProvider`              | `FakeTtsProvider`                          |
 * | `EmbeddingProvider` (RAG)  | `HashingEmbeddingProvider`                 |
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
) {

    /** §23 security audit — the composition root's single audit instance (ADR-021 D2). */
    val auditLog = InMemoryBoundedAuditLog(capacity = 256)

    /** Deterministic capability truth (freeze principle 2), from the adapter's discovery. */
    val capabilityRegistry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }

    /** Single source of truth for tool shapes (L5) — shared by parser and processor. */
    val toolRegistry = ToolRegistry()

    /** L3 conversation lifecycle (spec §10). */
    val conversationManager = ConversationManager(ids, clock)

    // ---- L4 stores (Phase 0.4: four logical stores; two seeded here are the demo's) ----
    val preferenceStore: PreferenceMemoryStore = InMemoryPreferenceMemoryStore()
    val vehicleMemoryStore: VehicleMemoryStore = InMemoryVehicleMemoryStore()
    val conversationStore: ConversationMemoryStore = InMemoryConversationMemoryStore()

    // ---- L4 knowledge half: deterministic corpus + hybrid retrieval (D2: hashed embeddings) ----
    val ragOrchestrator: RAGOrchestratorPort = KnowledgeCorpus.ingest(
        rawDocuments = knowledgeDocuments,
        chunker = Chunker(),
        embeddingProvider = HashingEmbeddingProvider(),
        ids = ids,
    ).corpus.let { RagOrchestrator(it, HashingEmbeddingProvider()) }

    // ---- model seam (D2): the deterministic fake is the default LocalModelProvider ----
    // ADR-028 D5: the default binding stays the scripted fake — the deterministic CI gate
    // and the demo are model-independent. The REAL engine is an explicit opt-in override
    // (slmOverride), which binds OnDeviceSlmProvider over the given OnDeviceLlmInference
    // seam (e.g. LlamaServerInference for the Sprint 15 llama-server rung) at the SAME
    // port, with the SAME fail-closed decode path (SlmOutputDecoder) and audit.
    val model: LocalModelProvider = slmOverride
        ?.let { engine: OnDeviceLlmInference ->
            OnDeviceSlmProvider(
                modelHandle = engine,
                idGenerator = ids,
                clock = clock,
                audit = auditLog,
            )
        }
        ?: FakeSlmProvider(script = modelScript, idGenerator = ids, clock = clock, audit = auditLog)

    // ---- L3 components ----
    val responder = TurnResponder()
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
    )
    val assembler = ContextAssembler(
        adapter = adapter,
        capabilityRegistry = capabilityRegistry,
        conversationManager = conversationManager,
        knowledgeSource = RagKnowledgeSourceAdapter(ragOrchestrator),
        preferenceSource = PreferenceUserSourceAdapter(preferenceStore),
        clock = clock,
    )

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
    )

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

    /** L2 voice session with the deterministic fixture providers (D2). */
    val voiceSession = VoiceSession(
        vad = EnergyVoiceActivityDetector(),
        asr = FakeStreamingAsrProvider(),
        tts = FakeTtsProvider(),
        languageIdentifier = LanguageIdentifier(),
        processor = voiceTurns,
        speaker = speaker,
        playbackScope = playbackScope,
    )

    /** The multi-source context graph (scenario 16): vehicle + memory + knowledge. */
    val agentGraph = MultiSourceAgentGraph(
        adapter = adapter,
        capabilityRegistry = capabilityRegistry,
        rag = ragOrchestrator,
        preferenceStore = preferenceStore,
        vehicleMemoryStore = vehicleMemoryStore,
        conversationStore = conversationStore,
        audit = auditLog,
    )

    companion object {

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