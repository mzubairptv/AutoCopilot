package com.aurocopilot.aaos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AndroidKeystoreKeySource
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.ui.UiMemoryError
import com.aurocopilot.ui.UiStateMapper
import com.aurocopilot.vehicleintegration.aaos.aaosVehicleAdapterFromContext
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sprint 16 (ADR-029 D4): the AAOS shell entry — a THIN L1 surface over the portable
 * [AuroCopilotGraph] factory. This activity:
 *
 *  1. binds the REAL CarService rung through `:vehicle-integration`'s
 *     [aaosVehicleAdapterFromContext] (the `Car.createCar` -> `getCarManager(PROPERTY_SERVICE)`
 *     handshake lives INSIDE `:vehicle-integration`, the only android.car importer —
 *     freeze principle 8). This file names NO android.car type, and this module holds no
 *     android.car classpath entry: the factory returns the `:domain` `VehicleAdapter`
 *     port, so the shell never has to resolve an android.car type. At runtime the
 *     API-35 image resolves the platform's android.car classes from the BOOT classpath
 *     (the manifest declares no `<uses-library>` — see AndroidManifest.xml).
 *  2. constructs the frozen graph on that rung (SLM seam stays the deterministic fake —
 *     ADR-029 D4: a device-local engine binding is a later sprint);
 *  3. renders the `:ui` presentation state via Compose: conversation turns, reply text,
 *     verification badge of the last command;
 *  4. feeds text utterances through the production `CommandTurnProcessor` chain
 *     (policy → authorize → execute → observe → verify) — the same path the JVM demo
 *     drives, now against real CarService.
 */
class AuroCopilotActivity : ComponentActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Presentation state observed by the Compose surface (ADR-025 D1's L1 contract). */
    private var screenState by mutableStateOf<com.aurocopilot.ui.UiScreenState?>(null)

    private var graph: AuroCopilotGraph? = null
    private var session: UUID? = null
    private val visibleTurns = ArrayList<Pair<String, com.aurocopilot.agent.respond.TurnResponse>>()
    private val mapper = UiStateMapper()

    /**
     * ADR-045: the last push-to-talk outcome, as a driver-facing status line. Null after a
     * successful voiced reply (the reply itself is the visible outcome) and before the first
     * press, so the surface never shows a stale failure over a later success.
     */
    private var pushToTalkStatusLabel: String? by mutableStateOf(null)

    /**
     * Rung 27 (ADR-045 D4 discharge): the push-to-talk capture window the graph's
     * `pushToTalkHeld` opt-in samples — the production "UI's button state" the rung-25
     * capture loop reads once per 100 ms chunk. The shell's control is a click today, so the
     * press is modelled as held for the duration of the blocking controller call: true from the
     * moment the press begins, false only when the interaction has ended. The consequence is
     * stated rather than hidden — on an emulator whose virtual microphone delivers silence, a
     * press runs until the capture's §19 bound (30 s of silence) and then reports the honest
     * no-speech outcome. A real press-and-hold control replaces this model, not this seam.
     */
    @Volatile
    private var pushToTalkPressHeld: Boolean = false

    /**
     * Rung 27 (ADR-038 D4 route): the graph-injection seam the instrumented device proofs use.
     * Non-null, [bindGraph] binds THIS graph instead of constructing the standard one — the
     * confirmation press proof needs a confirmation-gated policy, which the shell's default
     * policy deliberately does not produce. Injected factories bypass the memory-failure
     * fallback on purpose: a graph that cannot be constructed under test is a test failure,
     * never a state to fall back out of. Never set in production code.
     */
    private var graphFactoryOverride: (() -> AuroCopilotGraph)? = null

    /**
     * Sprint 21 (ADR-037): the §20 persistence control this shell owns and the graph reads.
     * Every scope starts REVOKED (Phase 0.5 §20 + the fail-closed invariant "missing
     * authorization → DENY"): the app records nothing until the driver grants a scope here.
     */
    private val memoryPersistence = MemoryPersistenceSettings()

    /**
     * Sprint 21 (ADR-037): the §13.2 pending confirmation this shell is holding, and the register
     * of the turn that asked for it.
     *
     * The token stays HERE and never enters the presentation state, so the L1 surface can only
     * *ask*: the answer is submitted through the one §13.2 authority as the same words a typed or
     * spoken answer uses, and the registry's consume-once rule still applies. A control that
     * synthesized its own "user approved" signal would be an out-of-band authorization route —
     * the exact class of thing §13.2 correlation exists to prevent (ADR-027).
     */
    private var pending: PendingConfirmation? = null
    private var pendingLanguage: Language? = null

    /**
     * Sprint 21 (ADR-037): non-null when the durable store could not be READ and the graph fell
     * back to the in-memory rung. The failure is stated to the driver rather than swallowed, and
     * carries the recovery action (see [resetStoredMemory]).
     */
    private var memoryError: UiMemoryError? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The frozen graph on the REAL CarService rung. The adapter resolves the
        // CarService connection lazily per operation (no cached stale handle); the
        // android.car-free factory keeps every android.car type inside
        // :vehicle-integration (freeze principle 8).
        //
        // Sprint 20 (ADR-035): the shell is the app that must REMEMBER, so it opts in to
        // durable memory by handing the graph a directory under the app's private files
        // area. It passes a java.nio Path rather than a :memory type on purpose — the shell
        // reaches :app through `implementation(project(":app"))`, so :memory is not on this
        // module's compile classpath and naming its port here would widen the dependency
        // graph for no benefit. The composition root picks the engine (freeze principle 10).
        bindGraph()

        // Render the control surface BEFORE the first turn, so what the app may record — and
        // how much it already holds — is visible at launch. That launch render is also where
        // a RESTART shows its restored turn count.
        refreshScreen(lastResult = null)

        setContent {
            AuroCopilotTheme {
                AuroCopilotScreen(
                    state = screenState,
                    onSend = { text -> submitUtterance(text) },
                    onPushToTalk = { beginPushToTalk() },
                    pushToTalkStatusLabel = pushToTalkStatusLabel,
                    onTogglePersistence = { store, allowed -> setPersistence(store, allowed) },
                    onClearConversation = { clearConversation() },
                    onConfirm = { answerConfirmation(CONFIRM_ANSWER) },
                    onDeny = { answerConfirmation(DENY_ANSWER) },
                    onResetMemory = { resetStoredMemory() },
                )
            }
        }
    }

    /**
     * Constructs the frozen graph on the REAL CarService rung, opting in to durable memory.
     *
     * Sprint 21 (ADR-037) error surface: ADR-035 D5 makes an undecodable payload FATAL at
     * construction by design — a wiped history must never present as a fresh install — which also
     * left an unreadable snapshot as an app that could not start (the gap ADR-035 N7 recorded).
     * The STORE keeps its fail-closed behaviour; the SHELL refuses to brick. It falls back to the
     * in-memory rung, states the failure, and offers the erase-and-rebind recovery action.
     */
    private fun bindGraph() {
        val directory = filesDir.resolve(MEMORY_DIRECTORY_NAME).toPath()
        val adapter = aaosVehicleAdapterFromContext(this, ShellPermissionState)
        // Rung 27 test seam first (ADR-038 D4): an injected graph IS the graph — no fallback,
        // no custody override of the factory's own choices.
        graphFactoryOverride?.let { injected ->
            graph = injected()
            session = graph?.textTurns?.openSession()
            pending = null
            pendingLanguage = null
            return
        }
        graph = try {
            AuroCopilotGraph(
                adapter = adapter,
                permissions = ShellPermissionState,
                modelScript = DemoSlmScripts.standard(),
                memoryDirectory = directory,
                memoryPersistence = memoryPersistence,
                // Rung 27 (ADR-040 D2/D3 closure): the key material is wrapped under a
                // non-exportable AndroidKeyStore key and stored beside the payloads. The
                // cipher is untouched — only the custody half changed. A Keystore refusal
                // throws here, which the catch below turns into the stated in-memory fallback
                // (fail-closed at the same place, for the same reason, as an unreadable store).
                atRestKeySourceOverride = AndroidKeystoreKeySource(directory),
                // Rung 27 (ADR-045 D4 discharge): the capture window the mic press drives —
                // see [pushToTalkPressHeld] for the click-modelled-as-held consequence.
                pushToTalkHeld = { pushToTalkPressHeld },
            )
        } catch (e: Exception) {
            // The class name only: an exception message could carry stored content (Phase 0.5 §22).
            memoryError = UiMemoryError(cause = e.javaClass.simpleName, recoverable = true)
            AuroCopilotGraph(
                adapter = adapter,
                permissions = ShellPermissionState,
                modelScript = DemoSlmScripts.standard(),
                memoryDirectory = null,
                memoryPersistence = memoryPersistence,
                // The capture window survives the memory fallback: a shell that lost its durable
                // store must not also lose its microphone.
                pushToTalkHeld = { pushToTalkPressHeld },
            )
        }
        session = graph?.textTurns?.openSession()
        pending = null
        pendingLanguage = null
    }

    /**
     * One turn through the production chain; result mapped into the L1 screen state.
     *
     * `internal` for the rung-27 device proofs: the §13.2 press proof drives THIS entry (the one
     * the Send control calls) rather than synthesizing a turn out-of-band — the rung-22
     * discipline "no test presses a button", kept by driving the entry the button calls.
     */
    internal fun submitUtterance(text: String) {
        val g = graph ?: return
        val s = session ?: return
        uiScope.launch {
            val outcome = withContext(Dispatchers.Default) { g.textTurns.process(s, text) }
            visibleTurns += text to outcome.response
            // A turn that did not ask for a confirmation clears any pending token, which mirrors
            // the §13.2 registry's own consume-once state instead of tracking it separately.
            pending = outcome.pendingConfirmation
            pendingLanguage = outcome.response.language
            refreshScreen(outcome.result)
        }
    }

    /**
     * ADR-045: the push-to-talk control. The seam is the `:ui` `PushToTalkController` — the
     * shell never names a `:voice` type (no dependency-set widening, no ACR) — and the turn it
     * runs is the rung-25 capture path into the IDENTICAL `interaction` chain, so a spoken turn
     * and a typed turn share everything after the capture. The controller call is BLOCKING (the
     * seam's contract), so it runs on Default like a text turn; the reply is appended to the
     * visible conversation exactly as a typed reply would be, and the outcome is STATED via the
     * status label — "no speech detected" and "no microphone bound" are different facts.
     *
     * The screen state is refreshed from the store-backed counts (turn content arrives through
     * [visibleTurns]); a §13.2 confirmation raised by a voice turn is next-wiring work — the
     * reply itself plays, and this rung states that limitation rather than leaving it to be
     * discovered (the pending token this activity holds belongs to text turns).
     *
     * `internal` for the rung-27 press proof: the test drives this entry — the exact call the
     * Mic control makes — with the capture window bound, and asserts the RENDERED status line.
     */
    internal fun beginPushToTalk() {
        val g = graph ?: return
        uiScope.launch {
            pushToTalkPressHeld = true
            try {
                val outcome = withContext(Dispatchers.Default) { g.pushToTalkController().beginPushToTalk() }
                outcome.reply?.let { reply ->
                    visibleTurns += (outcome.utteranceText ?: "(spoken)") to reply
                }
                pushToTalkStatusLabel = pushToTalkStatusLabel(outcome)
                refreshScreen(lastResult = null)
            } finally {
                // The press ends when the interaction does — including the failure paths: a
                // capture that threw must not leave the window held for the next press.
                pushToTalkPressHeld = false
            }
        }
    }

    /** §20 grant/revoke for one scope. Takes effect on the NEXT write — the gate is live. */
    private fun setPersistence(store: MemoryStoreId, allowed: Boolean) {
        memoryPersistence.setAllowed(store, allowed)
        refreshScreen(lastResult = null)
    }

    /**
     * §20 "clear" for the conversation scope. Deletion is never gated by consent, so this
     * works in every state — including with persistence revoked, which is exactly when a
     * driver is most likely to want it.
     */
    private fun clearConversation() {
        graph?.conversationStore?.clear()
        refreshScreen(lastResult = null)
    }

    /**
     * Answers the §13.2 confirmation the control surface is showing.
     *
     * The answer is the WORD (`yes`/`no`), handed to the same closed-set classifier a typed or
     * spoken answer goes through — including its replay protection and consume-once registry.
     * Pressing Accept is therefore an affordance for a confirmation, never an approval channel of
     * its own: nothing here can authorize what the classifier or the registry would have refused
     * ([CONFIRM_ANSWER]/[DENY_ANSWER] are those exact words, not verdicts passed around the
     * classifier).
     *
     * `internal` for the rung-27 press proof: the test drives this entry — the exact call the
     * Yes/No controls make — with the answer WORD, through `processConfirmation`'s one §13.2
     * authority.
     */
    internal fun answerConfirmation(answer: String) {
        val g = graph ?: return
        val s = session ?: return
        val awaiting = pending ?: return
        uiScope.launch {
            val outcome = withContext(Dispatchers.Default) {
                g.textTurns.processConfirmation(s, answer, awaiting, pendingLanguage)
            }
            visibleTurns += answer to outcome.response
            pending = null
            pendingLanguage = null
            refreshScreen(outcome.result)
        }
    }

    /**
     * Erases the durable directory and rebinds from scratch — the recovery action for a store that
     * could not be read. It is deliberately explicit (a driver action, not an automatic repair):
     * erasing stored memory must never happen silently, and ADR-035 D5's refusal to start empty is
     * what makes the choice the driver's to make.
     */
    private fun resetStoredMemory() {
        AuroCopilotGraph.clearMemoryDirectory(filesDir.resolve(MEMORY_DIRECTORY_NAME).toPath())
        memoryError = null
        visibleTurns.clear()
        bindGraph()
        refreshScreen(lastResult = null)
    }

    /**
     * Rung 27 device-proof seam (ADR-038 D4 route): rebinds this shell over a caller-supplied
     * graph factory and resets the visible surface. Used ONLY by the instrumented proofs, to
     * bind a confirmation-gated policy the shell's default deliberately lacks; the next turn the
     * test drives runs through the same entries the controls call, on the same rendered surface.
     */
    internal fun rebindGraphWith(graphFactory: () -> AuroCopilotGraph) {
        graphFactoryOverride = graphFactory
        visibleTurns.clear()
        memoryError = null
        bindGraph()
        refreshScreen(lastResult = null)
    }

    /** Re-maps the L1 state from the visible turns + the live §20 control surface. */
    private fun refreshScreen(lastResult: CommandResult?) {
        val g = graph ?: return
        screenState = mapper.map(
            turns = visibleTurns.toList(),
            lastResult = lastResult,
            persistence = memoryPersistence.snapshot().filterKeys { it in WIRED_SCOPES },
            storedTurns = g.conversationStore.recentTurns(STORED_TURN_VIEW_LIMIT).size,
            // §23's audit vocabulary is closed, so a non-fatal memory write failure has no audit
            // class to go to — the recorder exposes it and this surface is where it is disclosed.
            writeFailure = g.conversationRecorder.lastWriteFailure,
            pendingConfirmation = pending,
            memoryError = memoryError,
        )
    }

    private companion object {
        /**
         * The §20 scopes this shell wires. `agent_checkpoint_store` is deliberately absent:
         * nothing consumes a checkpoint yet (ADR-035 D7), so offering its toggle would be a
         * switch that governs nothing.
         */
        val WIRED_SCOPES = setOf(
            MemoryStoreId.CONVERSATION,
            MemoryStoreId.PREFERENCE,
            MemoryStoreId.VEHICLE_MEMORY,
        )

        /** Cap on the §20 "stored turns" read — the surface shows a count, not an export. */
        const val STORED_TURN_VIEW_LIMIT = 500

        /** The durable-memory directory under the app's private files area (ADR-035 D6). */
        const val MEMORY_DIRECTORY_NAME = "l4-memory"

        /**
         * The words the accept/deny controls submit. Canonical English because they are the
         * classifier's inputs, not prose: `classifyConfirmation` accepts the closed set in every
         * register, and the REPLY register comes from the turn that asked (pendingLanguage).
         */
        const val CONFIRM_ANSWER = "yes"
        const val DENY_ANSWER = "no"
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
        graph = null
        session = null
    }
}

/**
 * On-device permission truth for the emulator dev rung (ADR-029 D4). Deliberately honest:
 *
 *  - DANGEROUS capabilities report granted — the manifest declares the car permissions and
 *    CarService re-enforces every property call regardless (defense in depth; a real
 *    runtime-grant flow is later-run polish).
 *  - SIGNATURE_PRIVILEGED reports UNKNOWN, which the frozen fail-closed rule resolves to
 *    NOT grantable — a stock Play-store image does not allowlist this dev shell for
 *    privileged writes (AaosCarConnection's KDoc), so any such denial must surface
 *    honestly through the chain, never be assumed away.
 */
private object ShellPermissionState : PermissionState {
    override fun granted(capabilityId: String): Boolean = true
    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
}

/** Minimal Automotive-styled theme placeholder (full shell polish is a later rung). */
@Composable
private fun AuroCopilotTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}
