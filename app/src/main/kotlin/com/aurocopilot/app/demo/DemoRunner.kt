package com.aurocopilot.app.demo

import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.DenyAllPermissions
import com.aurocopilot.app.GrantAllPermissions
import com.aurocopilot.app.RecordingSpeaker
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceProvenance
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.ui.UiHost
import com.aurocopilot.ui.UiStateMapper
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.BargeInType
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.InteractionTrigger
import com.aurocopilot.voice.Speaker
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Roadmap §28 Final Demo Scenario Set, driven through the COMPOSED graph (ADR-025 D3):
 * each scenario builds a fresh [AuroCopilotGraph] (known vehicle state, no cross-scenario
 * bleed), runs the production turn pipeline, and asserts at the composed rung. The L1
 * surface ([UiHost]) renders after every turn via the :ui mapper.
 *
 * Sprint 13 (ADR-026): voice turns DELEGATE to the production orchestrator
 * (`VoiceTurnProcessor` → `CommandTurnProcessor`, the same instance scenarios 1–9 drive),
 * so scenario 10's first turn now executes a VERIFIED SET through the full chain — the
 * Sprint-12 recorded seam (voice stops at the reply leg) is CLOSED here.
 *
 * Recorded seams (honest, not gaps of this sprint — see ADR-025 D4):
 *  - the executor-only chain's per-step transcripts live in `Sprint10ScenarioSuiteTest`
 *    (Part 27 forbids sharing the definitions); this runner asserts the same invariants
 *    (success ONLY from a licensing record) at the composed rung.
 */
class DemoRunner(
    private val graphFactory: (VehicleAdapter, PermissionState, RecordingSpeaker) -> AuroCopilotGraph,
    private val host: UiHost,
) {

    private val mapper = UiStateMapper()
    private val visibleTurns = ArrayList<Pair<String, TurnResponse>>()
    private var lastResult: CommandResult? = null

    /** Runs all 16 scenarios; never throws — failures are captured per scenario. */
    suspend fun runAll(): DemoReport {
        val results = ArrayList<DemoScenarioResult>()
        for (run in scenarioRuns) {
            results += runScenario(run.first, run.second)
        }
        return DemoReport(results)
    }

    // ------------------------------------------------------------ scenario drivers

    private val scenarioRuns: List<Pair<DemoScenarioSpec, suspend () -> String>> = listOf(
        DEMO_SCENARIOS[0] to { scenario1English() },
        DEMO_SCENARIOS[1] to { scenario2RomanUrdu() },
        DEMO_SCENARIOS[2] to { scenario3Urdu() },
        DEMO_SCENARIOS[3] to { scenario4Mixed() },
        DEMO_SCENARIOS[4] to { scenario5Contextual() },
        DEMO_SCENARIOS[5] to { scenario6CapabilityQuery() },
        DEMO_SCENARIOS[6] to { scenario7Unsupported() },
        DEMO_SCENARIOS[7] to { scenario8PermissionDenial() },
        DEMO_SCENARIOS[8] to { scenario9VerificationFailure() },
        DEMO_SCENARIOS[9] to { scenario10TtsInterruption() },
        DEMO_SCENARIOS[10] to { scenario11Ambiguous() },
        DEMO_SCENARIOS[11] to { scenario12MultiTurn() },
        DEMO_SCENARIOS[12] to { scenario13RagKnowledge() },
        DEMO_SCENARIOS[13] to { scenario14Preference() },
        DEMO_SCENARIOS[14] to { scenario15Offline() },
        DEMO_SCENARIOS[15] to { scenario16LangGraphMultiSource() },
    )

    private suspend fun runScenario(
        spec: DemoScenarioSpec,
        driver: suspend () -> String,
    ): DemoScenarioResult {
        val actual = try {
            driver()
        } catch (e: Exception) {
            "EXCEPTION: ${e::class.simpleName}: ${e.message?.take(200)}"
        }
        val pass = actual.startsWith("PASS")
        return DemoScenarioResult(
            spec = spec,
            actual = actual,
            pass = pass,
        )
    }

    // ------------------------------------------------------------------ scenarios

    private fun scenario1English(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.EN_SET_TEMP_24, Language.EN)
        val verified = outcome.result as? CommandResult.Verified
            ?: return "FAIL: expected Verified, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        val record = verified.record
        return check(
            "PASS: verified (${record.state}) — ${outcome.response.text}",
            licensesSuccessClaim(record) && record.state == VerificationState.MATCHED &&
                outcome.response.language == Language.EN && outcome.response.text.startsWith("Done — "),
        )
    }

    private fun scenario2RomanUrdu(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.RU_SET_TEMP_22, Language.ROMAN_UR)
        val verified = outcome.result as? CommandResult.Verified
            ?: return "FAIL: expected Verified, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        return check(
            "PASS: verified (${verified.record.state}) — ${outcome.response.text}",
            // ADR-133: the mock starts at 22, so this request changes nothing and the reply says so.
            outcome.response.language == Language.ROMAN_UR && outcome.response.text.startsWith("Tabdeeli ki zaroorat nahi — "),
        )
    }

    private fun scenario3Urdu(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.UR_SET_TEMP_22, Language.UR_SCRIPT)
        val verified = outcome.result as? CommandResult.Verified
            ?: return "FAIL: expected Verified, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        return check(
            "PASS: verified (${verified.record.state}) — ${outcome.response.text}",
            outcome.response.language == Language.UR_SCRIPT && outcome.response.text.startsWith("تبدیلی کی ضرورت نہیں — "),
        )
    }

    private fun scenario4Mixed(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.MIXED_SET_AC_22, Language.MIXED)
        val verified = outcome.result as? CommandResult.Verified
            ?: return "FAIL: expected Verified, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        return check(
            "PASS: verified (${verified.record.state}) — ${outcome.response.text}",
            // §29.1: MIXED requests are answered in the code-switch register (ROMAN_UR).
            outcome.response.language == Language.ROMAN_UR && outcome.response.text.startsWith("Tabdeeli ki zaroorat nahi — "),
        )
    }

    private fun scenario5Contextual(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val first = textTurn(graph, session, DemoUtterances.EN_SET_TEMP_22, Language.EN)
        val second = textTurn(graph, session, DemoUtterances.EN_MAKE_IT_24, Language.EN)
        val firstOk = first.result is CommandResult.Verified
        val secondVerified = second.result as? CommandResult.Verified
            ?: return "FAIL: expected second turn Verified, got ${second.result?.javaClass?.simpleName ?: "rejected"}"
        return check(
            "PASS: both verified; follow-up observed ${secondVerified.record.observedValue}",
            firstOk && secondVerified.record.observedValue == Value.NumberValue(24.0) &&
                licensesSuccessClaim(secondVerified.record),
        )
    }

    private fun scenario6CapabilityQuery(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.EN_READ_HVAC_STATE, Language.EN)
        // Read tools carry GROUP capability specifiers in the frozen catalog (spec §3.1),
        // so the read lands as the group binding (ADR-023 D1): no single command/result
        // exists, the outcome carries the per-member reads, and nothing was executed.
        val group = outcome.groupRead
            ?: return "FAIL: expected group read, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        val temperature = group.firstOrNull { it.capabilityId == "HVAC_TEMPERATURE_CONTROL" }?.observed
        return check(
            "PASS: read hvac temperature $temperature — ${outcome.response.text}",
            temperature == Value.NumberValue(22.0) && outcome.response.text.startsWith("Currently — "),
        )
    }

    private fun scenario7Unsupported(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.EN_UNSUPPORTED_LIGHTS, Language.EN)
        return check(
            "PASS: ${outcome.response.text}",
            outcome.result == null && outcome.response.text == "That isn't something I can do yet." &&
                graph.adapter.getProperty("HVAC_TEMPERATURE_CONTROL") == Value.NumberValue(22.0),
        )
    }

    private fun scenario8PermissionDenial(): String {
        // Audio volume promoted to DANGEROUS so the permission gate bites; nothing granted.
        val dangerousCaps = MockVehicleAdapter.DEFAULT_CAPABILITIES.map { capability ->
            if (capability.id == "AUDIO_VOLUME_CONTROL") {
                capability.copy(protectionLevel = ProtectionLevel.DANGEROUS)
            } else {
                capability
            }
        }
        val graph = graphFactory(
            MockVehicleAdapter(capabilities = dangerousCaps),
            DenyAllPermissions,
            RecordingSpeaker(),
        )
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.EN_SET_VOLUME_50, Language.EN)
        val denied = outcome.result as? CommandResult.Denied
            ?: return "FAIL: expected Denied, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        val audited = graph.auditLog.events().any { it.type == SecurityEventType.PERMISSION_DENIAL }
        return check(
            "PASS: DENY (${denied.decision.outcome}); audited=$audited",
            audited && outcome.response.text == "This app isn't permitted to control the audio on this car, so nothing was changed." &&
                graph.adapter.getProperty("AUDIO_VOLUME_CONTROL") == Value.NumberValue(20.0),
        )
    }

    private fun scenario9VerificationFailure(): String {
        // The write is ACKed but the vehicle reads 27.0 — beyond the CLOSE_MATCH band of a
        // 24.0 target: the only honest outcome is MISMATCH (§26), never success.
        val graph = graphFactory(MisapplyWriteAdapter(freshMock()), GrantAllPermissions, RecordingSpeaker())
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.EN_SET_TEMP_24, Language.EN)
        val unverified = outcome.result as? CommandResult.ExecutedUnverified
            ?: return "FAIL: expected ExecutedUnverified, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        val record = unverified.record
        val audited = graph.auditLog.events().any { it.type == SecurityEventType.VERIFICATION_MISMATCH }
        return check(
            "PASS: ${record.state}; no success claim; audited=$audited",
            record.state == VerificationState.MISMATCH && !licensesSuccessClaim(record) &&
                audited && outcome.response.text ==
                "I couldn't confirm that took effect — the temperature reads 27 °C, and you asked for 24 °C. Please double-check the setting.",
        )
    }

    private suspend fun scenario10TtsInterruption(): String {
        val gate = GatedSpeaker()
        val graph = graphFactory(freshMock(), GrantAllPermissions, gate)
        val before = graph.adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        // Turn 1: push-to-talk. ADR-112 (S1): a SPOKEN write asks first and states the value it
        // heard; the gated speaker holds the session in SPEAKING on that question. Nothing executes.
        val first = graph.voiceSession.interaction(listOf(textAudio(DemoUtterances.EN_SET_TEMP_22)))
        val speaking = first as? InteractionResult.Speaking
            ?: return "FAIL: expected Speaking, got $first"
        if (speaking.reply.text != "Set the temperature to 22? Say yes or no.") {
            return "FAIL: expected the value-stating confirmation, got: ${speaking.reply.text}"
        }
        if (graph.adapter.getProperty("HVAC_TEMPERATURE_CONTROL") != before) {
            return "FAIL: a spoken write executed before it was confirmed"
        }
        if (speaking.turnId == null) {
            return "FAIL: the delegated voice turn opened no conversation turn"
        }
        // The question must really be playing (parked at the gate) before the barge-in; see
        // GatedSpeaker.holding for the race this closes.
        withTimeoutOrNull(GATE_ENGAGE_TIMEOUT_MS) { gate.holding.await() }
            ?: return "FAIL: the first reply never started playing"
        // Turn 2: the driver says "yes" over the question -> barge-in (§22), and the spoken answer
        // confirms (ADR-105): the full chain re-runs and the success wording comes ONLY from the
        // licensing verification record (ADR-026 delegation).
        val barge = graph.voiceSession.interaction(listOf(textAudio("yes")))
        val bargeIn = barge as? InteractionResult.BargeIn
            ?: return "FAIL: expected BargeIn, got $barge"
        val eventTypes = bargeIn.events.map { it.type }
        val next = bargeIn.next as? InteractionResult.Speaking
            ?: return "FAIL: expected the interrupting turn to speak, got ${bargeIn.next?.javaClass?.simpleName}"
        // ADR-133: the mock starts at 22, so the verified reply says no change was needed.
        if (!next.reply.text.startsWith("No change needed — ")) {
            return "FAIL: expected a verified SET reply after yes, got: ${next.reply.text}"
        }
        if (graph.adapter.getProperty("HVAC_TEMPERATURE_CONTROL") != Value.NumberValue(22.0)) {
            return "FAIL: the confirmed voice turn did not land on the commanded value"
        }
        graph.voiceSession.awaitSpeechEnd()
        return check(
            "PASS: spoken SET asked first, then verified on yes (landed 22.0); barge-in events=$eventTypes; " +
                "next=${next.reply.text}",
            eventTypes == listOf(BargeInType.USER_INTERRUPT, BargeInType.TTS_CANCELLED),
        )
    }

    private fun scenario11Ambiguous(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.EN_AMBIGUOUS_COMFORT, Language.EN)
        return check(
            "PASS: ${outcome.response.text}",
            outcome.result == null &&
                outcome.response.text == "Could you please tell me more clearly what you'd like me to do?",
        )
    }

    private fun scenario12MultiTurn(): String {
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val en = textTurn(graph, session, DemoUtterances.EN_SET_TEMP_22, Language.EN)
        val ru = textTurn(graph, session, DemoUtterances.RU_SET_TEMP_22, Language.ROMAN_UR)
        val mixed = textTurn(graph, session, DemoUtterances.MIXED_SET_AC_22, Language.MIXED)
        val languages = listOf(en.response.language, ru.response.language, mixed.response.language)
        val allVerified = listOf(en.result, ru.result, mixed.result).all { it is CommandResult.Verified }
        return check(
            "PASS: languages=$languages",
            allVerified && languages == listOf(Language.EN, Language.ROMAN_UR, Language.ROMAN_UR),
        )
    }

    private fun scenario13RagKnowledge(): String {
        val graph = freshGraph()
        val result = graphRun(graph, DemoUtterances.EN_KNOWLEDGE_TIRE_PRESSURE)
        return check(
            "PASS: terminal=${result.terminal} knowledge=${result.state.knowledge != null}",
            result.terminal.name == "SUCCESS" && result.state.knowledge != null,
        )
    }

    private fun scenario14Preference(): String {
        val graph = freshGraph()
        graph.preferenceStore.put(
            PreferenceEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                key = "cabin_temperature",
                value = Value.NumberValue(22.0),
                confidence = 1.0f,
                provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
                updatedAt = Instant.parse("2026-01-01T00:00:00Z"),
            )
        )
        val result = graphRun(graph, DemoUtterances.EN_PREFERENCE_TEMPERATURE)
        return check(
            "PASS: terminal=${result.terminal} preference=${result.state.preferenceContext != null}",
            result.terminal.name == "SUCCESS" && result.state.preferenceContext != null,
        )
    }

    private fun scenario15Offline(): String {
        // Offline is structural: the composed graph is pure JVM with no network path in any
        // component (Sprint 8 network guard). The proof is a full verified chain running
        // with no network — this process never opens a socket.
        val graph = freshGraph()
        val session = graph.textTurns.openSession()
        val outcome = textTurn(graph, session, DemoUtterances.EN_SET_TEMP_22, Language.EN)
        val verified = outcome.result as? CommandResult.Verified
            ?: return "FAIL: expected Verified, got ${outcome.result?.javaClass?.simpleName ?: "rejected"}"
        return check(
            "PASS: verified offline (${verified.record.state}); no network dependency in the chain",
            licensesSuccessClaim(verified.record),
        )
    }

    private fun scenario16LangGraphMultiSource(): String {
        val graph = freshGraph()
        val result = graphRun(graph, DemoUtterances.EN_KNOWLEDGE_TEMP_DRIVING)
        return check(
            "PASS: terminal=${result.terminal} vehicle=${result.state.vehicleContext != null} " +
                "knowledge=${result.state.knowledge != null}",
            result.terminal.name == "SUCCESS" &&
                result.state.vehicleContext != null && result.state.knowledge != null,
        )
    }

    // ---------------------------------------------------------------- helpers

    private fun freshGraph(): AuroCopilotGraph = graphFactory(freshMock(), GrantAllPermissions, RecordingSpeaker())

    private fun freshMock(): MockVehicleAdapter = MockVehicleAdapter()

    private fun graphRun(
        graph: AuroCopilotGraph,
        utterance: String,
    ): com.aurocopilot.agent.graph.AgentGraphResult {
        val session = graph.conversationManager.createSession().sessionId
        val turn = graph.conversationManager.startTurn(session, utterance).turnId
        return graph.agentGraph.execute(
            com.aurocopilot.agent.graph.AgentGraphRequest(
                utterance = utterance,
                sessionId = session,
                turnId = turn,
            )
        )
    }

    private fun textTurn(
        graph: AuroCopilotGraph,
        session: UUID,
        utterance: String,
        language: Language?,
    ): com.aurocopilot.agent.conversation.CommandTurnOutcome {
        val outcome = graph.textTurns.process(session, utterance, language)
        visibleTurns += utterance to outcome.response
        lastResult = outcome.result
        host.render(mapper.map(visibleTurns.toList(), lastResult))
        return outcome
    }

    private fun check(actual: String, pass: Boolean): String =
        if (pass) actual else "FAIL: $actual"

    /** Fixture transport: one character per 16-bit sample (HIGH byte) — mirrors the voice tests. */
    private fun textAudio(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }
}

/** How long scenario 10 waits for its first reply to start playing (the playback is local). */
private const val GATE_ENGAGE_TIMEOUT_MS = 10_000L

/**
 * Speaker that suspends after the FIRST chunk until released or cancelled — lets the demo
 * hold the voice session in SPEAKING deterministically (same gate the voice suite uses).
 *
 * [holding] completes once that first playback is actually parked at the gate. A caller that
 * barges in must await it first: a voice turn returns `Speaking` when its playback is LAUNCHED,
 * not when it RUNS, and a barge-in that cancelled the playback before it ran left the gate
 * unengaged — so the INTERRUPTING speech became the "first" chunk, parked here with nobody to
 * release it, and `awaitSpeechEnd()` waited forever (the intermittent §28 device stall, ADR-101).
 */
class GatedSpeaker : RecordingSpeaker() {
    private val gate = Channel<Unit>(capacity = 1)
    private val gated = AtomicBoolean(false)
    val holding = CompletableDeferred<Unit>()

    override suspend fun play(chunk: AudioChunk) {
        super.play(chunk)
        if (gated.compareAndSet(false, true)) {
            holding.complete(Unit)
            gate.receive()
        }
    }
}

/**
 * Failure-injection adapter (scenario 9): delegates everything, but reads
 * HVAC_TEMPERATURE_CONTROL as 27.0 — the vehicle "acknowledged" the write and did not land
 * on the target, so verification must report MISMATCH and no success claim is possible.
 */
class MisapplyWriteAdapter(private val inner: VehicleAdapter) : VehicleAdapter by inner {
    override fun getProperty(id: String): Value =
        if (id == "HVAC_TEMPERATURE_CONTROL") Value.NumberValue(27.0) else inner.getProperty(id)
}

/** One scenario's outcome. */
data class DemoScenarioResult(
    val spec: DemoScenarioSpec,
    val actual: String,
    val pass: Boolean,
)

/** The full demo report: 16 results + pass/fail counts. */
data class DemoReport(val results: List<DemoScenarioResult>) {
    val passed: Int get() = results.count { it.pass }
    val failed: Int get() = results.size - passed
    val allPassed: Boolean get() = failed == 0
}