package com.aurocopilot.aaos

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aurocopilot.aaos.ui.theme.AuroCopilotTheme
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.ChromeLanguageProvider
import com.aurocopilot.aaos.ui.theme.ChromeLanguageStore
import com.aurocopilot.aaos.ui.theme.SharedPreferencesChromeLanguageStore
import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AndroidKeystoreKeySource
import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.app.engine.TextToSpeechEngineFactory
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.UxMode
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.ui.UiMemoryError
import com.aurocopilot.ui.UiStateMapper
import com.aurocopilot.ui.UiTurnFailure
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.AnalyticsDashboard
import com.aurocopilot.ui.analytics.AnalyticsUiState
import com.aurocopilot.ui.analytics.DefaultAnalyticsUiState
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import com.aurocopilot.vehicleintegration.aaos.aaosVehicleAdapterFromContext
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
     * Port-ladder rung 2 (ADR-064): the ambient driving mode, observed from the port's
     * `drivingStateUpdates` stream (ADR-063).
     *
     * Live activity state, deliberately NOT a `UiScreenState` field — the ADR-051 D2 reasoning
     * applies unchanged: the mapper runs at settle points (a turn completing), while the mode can
     * change at any moment, so a mode carried through the mapper would be a snapshot that goes
     * stale exactly when a driver is moving. The default is UNKNOWN, which the surface treats as
     * the restrictive mode, so the pre-observation window is fail-closed rather than open.
     */
    private var drivingMode: UxMode by mutableStateOf(UxMode.UNKNOWN)

    /**
     * Port-ladder rung 2 (ADR-064) device-proof seam: forces the rendered mode.
     *
     * The split it encodes is stated rather than implied: the mode → surface mapping is proved
     * EXHAUSTIVELY on the JVM (`DrivingSurfaceLockTest`), and what an emulator adds is the RENDERED
     * tree — whether the locked controls are actually absent and whether the badge carries its
     * spoken description. A forced mode makes that deterministic without pretending the platform
     * stimulus ran, which is the one thing this seam must not be read as proving. A forced mode
     * also wins over the live stream so the proof cannot race a StateFlow re-emit.
     */
    private var forcedDrivingMode: UxMode? = null

    /** The live collection of the adapter's stream; replaced (not stacked) on a graph rebind. */
    private var drivingObservation: Job? = null

    /**
     * Starts observing the driving-state stream after the graph exists.
     *
     * Both bind paths call this (the injected test graph and the real one), because a shell whose
     * seams were injected still has to render the mode. Unbound/absent adapters leave the state at
     * UNKNOWN — the port's own default answers that, so there is no second default here.
     */
    private fun observeDrivingState() {
        val g = graph ?: return
        drivingObservation?.cancel()
        drivingObservation = uiScope.launch {
            g.adapter.drivingStateUpdates.collect { mode ->
                if (forcedDrivingMode == null) {
                    drivingMode = mode
                    // The analytics dashboard reads its OWN mode copy (its banner and any
                    // gated interaction derive from it), so the live stream must reach it
                    // too — measured on emulator-5554, 2026-10-03: with only the init-time
                    // push, the shell badge said PARKED while the dashboard still said
                    // "Driving state unknown", a stale mode presented to the driver.
                    analyticsUiState?.updateDrivingMode(mode)
                }
            }
        }
    }

    /** Forced-mode seam for the instrumented proofs — see [forcedDrivingMode]. */
    internal fun installDrivingModeTestSeam(mode: UxMode) {
        forcedDrivingMode = mode
        drivingMode = mode
        // Also update analytics UI state if initialized
        analyticsUiState?.updateDrivingMode(mode)
    }

    /**
     * Post-Sprint-27 extension rung: analytics UI state — collects live vehicle telemetry
     * for the dashboard. Initialized after graph bind when analytics is enabled.
     */
    private var analyticsUiState: AnalyticsUiState? = null

    /** The analytics collectors' parent job; replaced (not stacked) on a graph rebind. */
    private var analyticsScopeJob: Job? = null

    /** Plan Phase 5: the drive simulator's clock on a SIMULATED build; replaced on a rebind. */
    private var simulatorJob: Job? = null

    /**
     * ADR-045: the last push-to-talk outcome, as a driver-facing status line. Null after a
     * successful voiced reply (the reply itself is the visible outcome) and before the first
     * press, so the surface never shows a stale failure over a later success.
     *
     * P2 (ADR-049): a resource-backed spec rather than resolved prose — the shell no longer knows
     * what language the status line is in, which is the point.
     */
    private var pushToTalkStatusLabel: LabelSpec? by mutableStateOf(null)

    /**
     * P2 (ADR-049): the language of the chrome, held here and restored from the store in
     * `onCreate`.
     *
     * It is deliberately NOT re-read on resume: unlike the microphone permission (which the
     * platform can change behind the app's back, so P1 re-derives it), nothing outside this
     * activity can change the chrome language, so a resume re-read would only add a way for a
     * stale store value to fight the driver's live toggle.
     */
    private var chromeLanguage: ChromeLanguage by mutableStateOf(ChromeLanguage.DEFAULT)

    /**
     * P3 (ADR-050): whether the §20 memory-control card is open.
     *
     * It lives here rather than inside the composition for the same reason [micPermission] does:
     * it is surface state the device proofs drive through an entry the control itself calls, so a
     * proof can assert the layout in BOTH states without pressing a button (the rung-22
     * discipline). Its default is CLOSED, and that is a measured decision, not a taste one — with
     * the card always rendered the conversation list was left 40dp of a 620dp window
     * (ADR-046 D2's defect, re-measured by this rung's layout guard).
     *
     * A display state, not a §20 consent scope: opening the card grants nothing, and every switch
     * inside it still starts REVOKED. It is deliberately NOT persisted across launches — a card
     * that remembered being open would restore the very layout the driver dismissed.
     */
    private var memoryExpanded: Boolean by mutableStateOf(false)

    /**
     * Sprint 30: whether the analytics dashboard is open.
     *
     * Same discipline as [memoryExpanded] — surface state driven by the control itself so the
     * device proofs can assert both states. Default CLOSED to preserve conversation list height
     * (ADR-046 D2's measurement). The dashboard is glanceable (ADR-029 D4) so it renders even
     * when driving, but interactions are gated by DrivingModeLayout.
     */
    private var analyticsExpanded: Boolean by mutableStateOf(false)

    /**
     * P2 (ADR-049): where the chrome language is remembered. A `SharedPreferences`-backed store —
     * deliberately not a §20 consent scope, whose stores default to REVOKED and would reset the
     * interface on every launch (see [ChromeLanguageStore]).
     */
    private var chromeLanguageStore: ChromeLanguageStore? = null

    /**
     * P1 (ADR-048): the microphone's runtime-permission state, re-derived on every render rather
     * than latched. Derived state is the honest shape here: the driver can revoke the permission
     * from system settings while this activity is alive, and a latched "granted" would keep
     * offering a capture the platform will refuse.
     */
    private var micPermission: MicPermissionState by mutableStateOf(MicPermissionState.NOT_YET_ASKED)

    /**
     * P1 (ADR-048): whether THIS install has already launched a permission request.
     *
     * It is the ONLY thing that separates [MicPermissionState.NOT_YET_ASKED] from
     * [MicPermissionState.PERMANENTLY_DENIED], because the platform answers `false` to
     * `shouldShowRequestPermissionRationale` in both cases. It is therefore saved across
     * recreation: without that, a process death would relabel a permanently blocked microphone
     * as "never asked", the next press would launch a request that can never show a dialog, and
     * the driver would be left with a button that silently does nothing — the exact dead-control
     * shape this rung exists to remove.
     */
    private var hasRequestedMicPermission: Boolean = false

    /**
     * P1 (ADR-048): the runtime permission request. Registered as a property initializer, which
     * is the one place `registerForActivityResult` is legal — it must happen before `onCreate`
     * returns, and a lazily-created launcher would throw at the first press instead.
     *
     * The result callback does NOT need to branch on `granted`: it re-derives the state and
     * dispatches the press only on a grant, so the denial path states its label through the same
     * closed-set mapping every other render uses, with no second source of truth.
     */
    private val micPermissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasRequestedMicPermission = true
        refreshMicPermission()
        if (granted) beginPushToTalk()
    }

    /**
     * P1 (ADR-048) instrumented-proof seam — the ADR-038 D4 pattern, applied to the permission
     * gate. Non-null ONLY while an instrumented test is driving this activity.
     *
     * The device proof has a real problem the JVM one does not: the not-granted paths LAUNCH
     * platform UI. A `RequestPermission` launch on an image where the rule did not pre-grant
     * opens a system dialog, and an `ACTION_APPLICATION_DETAILS_SETTINGS` launch pushes the
     * settings app over this one — both turn an assertion into a hang or a lost surface. So the
     * seam does not weaken the gate; it records the DECISION the gate made (which action the
     * state selected) while suppressing the platform launch, which is exactly the fact under
     * test. A seam that instead faked the STATE would prove nothing.
     */
    private var micActionRecorder: MicActionRecorder? = null

    /**
     * P1 (ADR-048) device-proof seam: forces the derived state and records the gate's decisions.
     *
     * [hasRequestedMicPermission] is set alongside so the forced state is one the derivation
     * could actually have produced — a `NOT_YET_ASKED` that claims a prior request would be a
     * state the platform cannot report, and a test built on one would prove nothing.
     */
    internal fun installMicTestSeam(state: MicPermissionState, recorder: MicActionRecorder) {
        micActionRecorder = recorder
        hasRequestedMicPermission = state != MicPermissionState.NOT_YET_ASKED
        micPermission = state
    }

    /**
     * P2 (ADR-049): flips the chrome between its two languages and PERSISTS the choice.
     *
     * Two members, so the toggle is a flip rather than a picker — with exactly two options a
     * picker is a menu that can only ever hold the other one. The write happens on every flip,
     * including the flip back to the default: a store that only recorded the non-default value
     * would silently keep a driver's earlier Urdu choice after they deliberately returned to
     * English.
     */
    internal fun toggleChromeLanguage() {
        val next = if (chromeLanguage == ChromeLanguage.EN) ChromeLanguage.UR else ChromeLanguage.EN
        chromeLanguage = next
        chromeLanguageStore?.write(next)
        // P6 (ADR-056): the driver's register choice is recorded as an EXPLICIT user
        // statement — the preference store's provenance enum exists for exactly this, and
        // this is the store's first production writer. Behind the §20 preference gate at
        // the byte seam; a refused write is counted by the gate, never fatal here.
        try {
            graph?.preferenceMemoryWriter?.recordResponseRegister(next.name)
        } catch (e: Exception) {
            // A failed preference record must not break the language toggle itself.
        }
    }

    /**
     * P2 (ADR-049) device-proof seam: installs a store and applies its value, so an instrumented
     * test can render a specific locale deterministically.
     *
     * It takes a STORE rather than setting the field directly, and that is the whole point: the
     * proof then exercises the same read path production uses, so a store that failed to persist
     * (or a read that ignored what was written) fails the test instead of being bypassed by it.
     */
    internal fun installChromeLanguageStore(store: ChromeLanguageStore) {
        chromeLanguageStore = store
        chromeLanguage = store.read()
    }

    /**
     * P3 (ADR-050): opens or closes the §20 memory-control card.
     *
     * `internal` for the device proofs, which assert the conversation list's height in both
     * states through the same entry the control calls.
     */
    internal fun toggleMemoryExpanded() {
        memoryExpanded = !memoryExpanded
    }

    /**
     * Sprint 30: opens or closes the analytics dashboard.
     *
     * `internal` for the device proofs — same discipline as [toggleMemoryExpanded].
     */
    internal fun toggleAnalyticsExpanded() {
        analyticsExpanded = !analyticsExpanded
    }

    /**
     * P1 (ADR-048): re-derives the microphone's runtime-permission state from the platform.
     *
     * Deliberately called on every resume, not once: the driver can grant or revoke RECORD_AUDIO
     * from system settings while this activity is backgrounded, and a latched state would keep
     * offering a capture the platform is about to refuse — or hide an affordance for a
     * permission that is now missing.
     */
    internal fun refreshMicPermission() {
        micPermission = micPermissionState(
            granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
            showRationale = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO),
            hasRequested = hasRequestedMicPermission,
        )
    }

    /**
     * P1 (ADR-048): the Mic control's press, and the gate this whole rung exists for.
     *
     * The decision is [micPressAction] — the same tested pure function the label mapping is
     * built from, so there is one source of truth for "what can a press do here". The three
     * outcomes are three different facts:
     *
     *  - CAPTURE → the press IS a capture; the existing path runs unchanged.
     *  - REQUEST → ASK. Nothing is captured this press: a capture attempted before the grant is
     *    the fail-closed refusal the driver has no way to fix.
     *  - OPEN_SETTINGS → the platform will show no dialog, so the press goes to the only screen
     *    that can change the answer.
     */
    internal fun onMicPressed() {
        when (micPressAction(micPermission)) {
            MicPressAction.CAPTURE -> beginPushToTalk()
            MicPressAction.REQUEST -> requestMicPermission()
            MicPressAction.OPEN_SETTINGS -> openAppSettings()
        }
    }

    /**
     * P1 (ADR-048): the affordance the screen renders beside the permission label. Same two
     * actions as a press in the same states — a control that offered a re-request where a press
     * opened settings (or the reverse) would be two sources of truth for one decision.
     */
    internal fun onMicPermissionAction() {
        when (micPressAction(micPermission)) {
            MicPressAction.REQUEST -> requestMicPermission()
            MicPressAction.OPEN_SETTINGS -> openAppSettings()
            // The affordance renders in neither of these states (see [micActionLabel]), so
            // reaching here would mean a stale control outlived its state. Stated, not asserted
            // away: there is nothing to do and doing nothing is the correct behaviour.
            MicPressAction.CAPTURE -> Unit
        }
    }

    /**
     * Launches the platform request — the action that CAN show a dialog.
     *
     * `hasRequestedMicPermission` flips BEFORE the launch, because it is the flag that
     * distinguishes "never asked" from "asked and blocked" after the fact, and the result
     * callback is not guaranteed to be the only path out (a process death mid-dialog would
     * otherwise forget that a request ever happened).
     */
    private fun requestMicPermission() {
        hasRequestedMicPermission = true
        val recorder = micActionRecorder
        if (recorder != null) {
            recorder.requestLaunches++
            return
        }
        micPermissionRequest.launch(Manifest.permission.RECORD_AUDIO)
    }

    /**
     * Opens this package's system settings page — the ONLY route that can move a permanently
     * denied permission. Re-requesting there shows no dialog at all, so offering one would be
     * the dead control this rung removes.
     */
    private fun openAppSettings() {
        val recorder = micActionRecorder
        if (recorder != null) {
            recorder.settingsLaunches++
            return
        }
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ),
        )
    }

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
     * P8 (ADR-057): the DISPLAY-ONLY prompt facts of a §13.2 pending raised by a SPOKEN turn.
     * Deliberately NOT a `PendingConfirmation` — the real token and target value stay inside
     * the voice session where the registry put them, and the shell's answer path forwards the
     * WORD through the session-backed authority. The shell can only ASK; it can never submit
     * an answer for a token it invented (ADR-027's out-of-band rule, held by construction).
     */
    private var voicePendingToolName: String? = null
    private var voicePendingArgumentsSummary: String? = null
    private var voicePendingLanguage: Language? = null

    /**
     * P4 (ADR-051): the turn-phase state the surface renders — IN_FLIGHT from dispatch to
     * settle, FAILED only for an UNEXPECTED throw outside the chain's closed failure
     * vocabulary (the chain completes its own failures as deterministic replies; those are
     * not failures OF the shell). The failure notice is deliberately NOT auto-cleared: the
     * driver dismisses it, because a notice that vanishes on the next success is how "the
     * last one failed" becomes "everything is fine".
     */
    private var turnPhase by mutableStateOf(UiTurnPhase.IDLE)
    private var partialTokenCount by mutableStateOf(0)
    private var turnFailure by mutableStateOf<UiTurnFailure?>(null)

    /**
     * Sprint 21 (ADR-037): non-null when the durable store could not be READ and the graph fell
     * back to the in-memory rung. The failure is stated to the driver rather than swallowed, and
     * carries the recovery action (see [resetStoredMemory]).
     */
    private var memoryError: UiMemoryError? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // P10 (ADR-054): the crash surface — an uncaught exception is LOGGED (class name +
        // stack trace; the §22 rule governs what reaches the DRIVER, and logcat is not the
        // driver) before the platform's own handler runs, so a crash leaves evidence instead
        // of a silent process death. The default handler still terminates: swallowing
        // uncaught throws would trade a diagnosable crash for a corrupted half-state.
        val platformHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            android.util.Log.e(
                "AAOS_CRASH",
                "uncaught on ${thread.name}: ${throwable.javaClass.name}",
                throwable,
            )
            platformHandler?.uncaughtException(thread, throwable)
        }

        // P1 (ADR-048): a prior process already asked for the microphone — see
        // [hasRequestedMicPermission] for why this cannot be re-derived from the platform.
        hasRequestedMicPermission = savedInstanceState?.getBoolean(KEY_MIC_REQUESTED) ?: false
        refreshMicPermission()

        // P2 (ADR-049): the chrome language is a driver PREFERENCE, not a consent scope, so it is
        // read once at bind time from its own store. The test seam wins when one is installed, so
        // the instrumented proofs can render both locales on demand.
        val languageStore = chromeLanguageStore ?: SharedPreferencesChromeLanguageStore(this)
            .also { chromeLanguageStore = it }
        chromeLanguage = languageStore.read()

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

        // P6 (ADR-056): the durable conversation store is the record of past turns — read it
        // back so a restart does not present as a fresh install. Reads are deliberately NOT
        // consent-gated (ADR-037 D3: gating reads would cause silent data loss), so the
        // restored history appears regardless of the current persistence toggles; the
        // toggles govern WRITES.
        restoreVisibleHistory()
        // P6 (ADR-056): the vehicle-memory writer gets its first production observation —
        // the capability snapshot the graph's registry already consumed at construction.
        // Behind the §20 gate: a revoked scope refuses the write at the byte seam (counted,
        // never silent).
        // A3: on a degraded bind there is no registry to observe — the snapshot is simply not
        // taken this launch; the bind failure already stated remains the visible surface.
        try {
            graph?.vehicleMemoryWriter?.recordCapabilitySnapshot(graph?.capabilityRegistry?.all ?: emptyList())
        } catch (e: Exception) {
            // A failed observation must not brick the bind — the surface states store failures
            // through [MemoryErrorSurface], and this writer's failures are the same class.
            memoryError = UiMemoryError(cause = e.javaClass.simpleName, recoverable = false)
        }

        // Render the control surface BEFORE the first turn, so what the app may record — and
        // how much it already holds — is visible at launch. That launch render is also where
        // a RESTART shows its restored turn count.
        refreshScreen(lastResult = null)

        setContent {
            // P2 (ADR-049): the chrome language wraps the theme, so `stringResource` resolves
            // through a locale-adjusted Context everywhere below — including inside Material3's
            // own composition — and the chrome's layout direction follows the same value.
            ChromeLanguageProvider(chromeLanguage) {
                AuroCopilotTheme {
                    AuroCopilotScreen(
                        state = screenState,
                        drivingMode = drivingMode,
                        dataOrigin = VEHICLE_SOURCE,
                        turnPhase = turnPhase,
                        partialTokenCount = partialTokenCount,
                        turnFailure = turnFailure,
                        chromeLanguage = chromeLanguage,
                        onToggleChromeLanguage = { toggleChromeLanguage() },
                        memoryExpanded = memoryExpanded,
                        onToggleMemoryExpanded = { toggleMemoryExpanded() },
                        analyticsExpanded = analyticsExpanded,
                        onToggleAnalyticsExpanded = { toggleAnalyticsExpanded() },
                        analyticsUiState = analyticsUiState,
                        onSend = { text -> submitUtterance(text) },
                        onPushToTalk = { onMicPressed() },
                        pushToTalkStatusLabel = pushToTalkStatusLabel,
                        micStatusLabel = micStatusLabel(micPermission),
                        micActionLabel = micActionLabel(micPermission),
                        onMicPermissionAction = { onMicPermissionAction() },
                        onTogglePersistence = { store, allowed -> setPersistence(store, allowed) },
                        onClearConversation = { clearConversation() },
                        onConfirm = { answerConfirmation(CONFIRM_ANSWER) },
                        onDeny = { answerConfirmation(DENY_ANSWER) },
                        onResetMemory = { resetStoredMemory() },
                        onRetryVehicleBind = { retryVehicleBind() },
                        onDismissTurnFailure = { turnFailure = null },
                    )
                }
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
    /**
     * Rung 29 (ADR-065, D7 as amended): reads the shipped knowledge corpus out of the APK's
     * assets. Read-only — no copy, no directory, no write. The corpus does not need to exist as a
     * file for the graph to ingest it, which is why the seam carries content rather than a path:
     * nothing is written, and nothing can go stale across an APK upgrade.
     *
     * Deliberately NOT inside a fallback: an asset that cannot be read is a corrupt install rather
     * than a driver condition, and the content is guarded at BUILD time (`ShippedKnowledgeBundleTest`
     * ingests this exact asset on every JVM gate run). The failure mode this therefore cannot have
     * is the one that matters — an app that quietly started with a smaller knowledge base.
     */
    private fun readKnowledgeBundle(): String =
        assets.open(KNOWLEDGE_BUNDLE_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun bindGraph() {
        val directory = filesDir.resolve(MEMORY_DIRECTORY_NAME).toPath()
        // Plan Phase 5 (J-2): a SIMULATED build binds the deterministic drive simulator instead of
        // CarService, and DECLARES that origin to the graph (`dataOrigin` below), which is what
        // every surface reads to say so. A PLATFORM build is exactly the pre-existing path.
        simulatorJob?.cancel()
        val simulator = if (VEHICLE_SOURCE == VehicleDataOrigin.SIMULATED) ScriptedDriveVehicleAdapter() else null
        val adapter = simulator ?: aaosVehicleAdapterFromContext(this, PlatformShellPermissionState(this))
        // A3 startup-crash closure: the adapter resolves the CarService connection lazily per
        // operation, and the FIRST such operation is the graph's capability discovery. On a
        // cold boot that handshake can briefly fail — the discovered crash was exactly that
        // window (a null `Car` handle while the car service was still coming up). Wait out a
        // short, bounded window BEFORE the first construction attempt; the handshake itself
        // runs on Default, never the main thread. (No handshake exists for the simulator.)
        for (attempt in 1..(if (simulator != null) 0 else CONNECTION_RETRY_COUNT)) {
            try {
                // The handshake is a synchronous binder call either way; the Default hop keeps
                // the blocking work off the main worker while onCreate is still parked here —
                // the whole window is bounded by the retry constants below.
                runBlocking {
                    withContext(Dispatchers.Default) { adapter.getCapabilities() }
                }
                break
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == CONNECTION_RETRY_COUNT) {
                    // Stated, never crashed: the shell renders the degraded surface and the
                    // driver can retry the bind from it. The marker cause is what the memory-
                    // error surface branches on to offer RECONNECT (not the memory-erase
                    // action); the detail lives in logcat, never in driver-facing prose (§22).
                    memoryError = UiMemoryError(cause = VEHICLE_BIND_FAILURE_CAUSE, recoverable = true)
                    graph = null
                    session = null
                    pending = null
                    pendingLanguage = null
                    return
                }
                Thread.sleep(CONNECTION_RETRY_DELAY_MS)
            }
        }
        // P7 (ADR-052): the device-capable rung — the model transport that survives Android
        // (no java.net.http) and platform TTS built over THIS context. Both are opt-in
        // seams on the graph; a device with no engine process running fails closed at the
        // first turn exactly as the JVM eval rung always has.
        //
        // P13 (ADR-060) NOTE: this comment is where the release-shell guard (ADR-046 D8)
        // bit. It scans source TEXT, comments included, and it is right to: the endpoint's
        // name has no business in the installed artifact's sources even as prose, and this
        // one slipped past because Gradle's up-to-date check served a cached green after
        // P7 edited the line. The transport is now selected by name through the config seam
        // and its endpoint arrives as a build fact — see SLM_BINDING/SLM_BASE_URL below.
        val ttsFactory = TextToSpeechEngineFactory(this)
        // Rung 27 test seam first (ADR-038 D4): an injected graph IS the graph — no fallback,
        // no custody override of the factory's own choices.
        graphFactoryOverride?.let { injected ->
            graph = injected()
            observeDrivingState()
            initializeAnalytics()
            session = graph?.textTurns?.openSession()
            pending = null
            pendingLanguage = null
            return
        }
        // Rung 29 (ADR-065, D7 as amended): the L4 knowledge corpus ships as a read-only ASSET
        // (ADR-005 leaves no network route, and the APK is the only delivery channel) and crosses
        // the boundary as its JSON CONTENT, because `:app` is pure JVM and can never read an asset
        // while this module cannot name a `:rag` type.
        //
        // Read ONCE, before either construction attempt, so the memory fallback below is a
        // fallback for the durable STORE only: a shell that lost its store must not also silently
        // trade its shipped corpus for the fixture one. A failure here is a corrupt install rather
        // than a driver condition, and it is prevented upstream anyway — the guard test
        // `ShippedKnowledgeBundleTest` ingests THIS asset on every `gradlew test` run, so a
        // bundle that cannot load fails the gate instead of a launch.
        val knowledgeBundle = readKnowledgeBundle()
        graph = try {
            AuroCopilotGraph(
                adapter = adapter,
                permissions = PlatformShellPermissionState(this),
                modelScript = DemoSlmScripts.standard(),
                okfBundleJson = knowledgeBundle,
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
                // P4 (ADR-051): the decode-progress mirror — the production caller the
                // streaming seam never had. It ticks the in-flight counter only; the FINAL
                // token's envelope feeds the identical chain, so this can never alter a
                // turn's outcome (ADR-042 D4). Streaming TRANSPORT stays unbound.
                decodeProgress = { _, partial ->
                    if (!partial.isFinal) partialTokenCount = partial.index + 1
                },
                // P7 (ADR-052): platform TTS + the device-capable SLM transport.
                platformTtsFactory = ttsFactory,
                platformTtsWorkDirectory = cacheDir.resolve("tts").toPath(),
                slmBinding = SLM_BINDING,
                // P13/P14 (ADR-060, ADR-061): the transport endpoints + the ASR half, all
                // resolved from the build seam above.
                slmBaseUrl = SLM_BASE_URL,
                asrBinding = ASR_BINDING,
                asrServerBaseUrl = ASR_BASE_URL,
                // Post-Sprint-27 extension rung: the analytics pipeline + dashboard. Enabled
                // on the device rung; the metrics that appear are exactly the capabilities
                // the bound adapter discovers (a signal the image lacks has no card, and a
                // refused read is stated as unavailable — never fabricated).
                enableAnalytics = true,
                analyticsTripHistoryFile = analyticsTripHistoryFile(),
                dataOrigin = VEHICLE_SOURCE,
            )
        } catch (e: Exception) {
            // A3 startup-crash closure: the memory fallback shares the PRIMARY attempt's
            // adapter, so when the failure was capability discovery (the discovered crash),
            // the fallback's construction repeated the identical failing discovery — which
            // was uncaught, and killed the process at launch. A bind that fails here now
            // DEGRADES instead: the graph stays null, the failure is stated through the
            // memory-error surface, and every turn entry no-ops safely on a null graph.
            memoryError = UiMemoryError(cause = e.javaClass.simpleName, recoverable = true)
            try {
            AuroCopilotGraph(
                adapter = adapter,
                permissions = PlatformShellPermissionState(this),
                modelScript = DemoSlmScripts.standard(),
                // The corpus is NOT part of the memory fallback: the same shipped bundle seeds
                // both attempts, so losing durable memory cannot change what the app KNOWS.
                okfBundleJson = knowledgeBundle,
                memoryDirectory = null,
                memoryPersistence = memoryPersistence,            // The capture window survives the memory fallback: a shell that lost its durable
            // store must not also lose its microphone.
            pushToTalkHeld = { pushToTalkPressHeld },
            // P7 (ADR-052): the fallback graph binds the same config seams — a shell that
            // lost its durable store must not silently lose TTS or the model either.
            platformTtsFactory = ttsFactory,
            platformTtsWorkDirectory = cacheDir.resolve("tts").toPath(),
            slmBinding = SLM_BINDING,
            slmBaseUrl = SLM_BASE_URL,
            asrBinding = ASR_BINDING,
            asrServerBaseUrl = ASR_BASE_URL,
            // The analytics pipeline survives the memory fallback too (same discipline as
            // TTS/model): a shell that lost its durable store must not lose its dashboard.
            enableAnalytics = true,
            analyticsTripHistoryFile = analyticsTripHistoryFile(),
            dataOrigin = VEHICLE_SOURCE,
            )
            } catch (e: Exception) {
                // The fallback construction itself failed too: DEGRADED bind — the expression
                // evaluates to null, the failure is stated on the surface, and the session/
                // pending resets below run unconditionally. The memory-error marker is what
                // the surface branches on to offer RECONNECT rather than the erase action.
                memoryError = UiMemoryError(cause = VEHICLE_BIND_FAILURE_CAUSE, recoverable = true)
                null
            }
        }
        session = graph?.textTurns?.openSession()
        pending = null
        pendingLanguage = null
        // Port-ladder rung 2 (ADR-064): observe the mode AFTER the graph exists — the stream comes
        // from the adapter the graph holds, so binding is the earliest point it can be read.
        // A degraded bind has no adapter to observe: the mode stays at the port's own default
        // (UNKNOWN — restrictive, never fabricated) until the driver's rebind succeeds.
        if (graph != null) {
            observeDrivingState()
            initializeAnalytics()
            // The simulator's clock: one advance per second, so its telemetry streams behave
            // like a continuous property and its driving state follows the scripted drive.
            if (simulator != null) {
                simulatorJob = uiScope.launch(Dispatchers.Default) { simulator.run() }
            }
        }
    }

    /**
     * Post-Sprint-27 extension rung: binds the analytics dashboard's state to the graph's
     * analytics pipeline and starts telemetry collection. Safe to call on every (re)bind:
     * the previous analytics scope and collector are cancelled first, so a rebind cannot
     * leave two collectors writing the same repository.
     *
     * The state holder gets a CHILD scope of [uiScope]: its collectors die with the screen,
     * and a rebind replaces them without touching the Activity's own scope.
     */
    private fun initializeAnalytics() {
        val g = graph ?: return
        val repository = g.vehicleRepository ?: return
        val provider = g.vehicleDataProvider ?: return
        analyticsScopeJob?.cancel()
        g.stopAnalytics()
        val job = SupervisorJob(uiScope.coroutineContext[Job])
        analyticsScopeJob = job
        analyticsUiState = DefaultAnalyticsUiState(
            repository = repository,
            provider = provider,
            scope = CoroutineScope(uiScope.coroutineContext + job),
        )
        analyticsUiState?.updateDrivingMode(drivingMode)
        g.startAnalytics()
    }

    /** Where completed trips are persisted; a single file, deliberately not a database. */
    private fun analyticsTripHistoryFile(): java.nio.file.Path =
        java.nio.file.Path.of(filesDir.absolutePath, "analytics_trips.json")

    /**
     * One turn through the production chain; result mapped into the L1 screen state.
     *
     * `internal` for the rung-27 device proofs: the §13.2 press proof drives THIS entry (the one
     * the Send control calls) rather than synthesizing a turn out-of-band — the rung-22
     * discipline "no test presses a button", kept by driving the entry the button calls.
     */
    internal fun submitUtterance(text: String) {
        // A3 startup-closure: on a degraded bind there is no pipeline to run — the press is
        // STATED as the connection failure it is, never a silent dead control.
        val g = graph ?: run {
            turnFailure = UiTurnFailure(cause = VEHICLE_NOT_BOUND_CAUSE)
            refreshScreen(lastResult = null)
            return
        }
        val s = session ?: return
        uiScope.launch {
            // P4 (ADR-051): the turn is visible as in-flight for its WHOLE span, before the
            // first coroutine suspension — the 23-second screen gap this rung closes began
            // before the first await, not after it.
            turnPhase = UiTurnPhase.IN_FLIGHT
            partialTokenCount = 0
            try {
                val outcome = withContext(Dispatchers.Default) { g.textTurns.process(s, text) }
                visibleTurns += text to outcome.response
                // A turn that did not ask for a confirmation clears any pending token, which
                // mirrors the §13.2 registry's own consume-once state instead of tracking it
                // separately.
                pending = outcome.pendingConfirmation
                pendingLanguage = outcome.response.language
                refreshScreen(outcome.result)
                turnPhase = UiTurnPhase.IDLE
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // P4 (ADR-051): an UNEXPECTED throw is stated, never a dead process. The
                // class name only — an exception message could carry utterance content (§22).
                // The phase returns to IDLE so the next press runs; the notice stays until
                // the driver dismisses it.
                turnPhase = UiTurnPhase.IDLE
                turnFailure = UiTurnFailure(cause = e.javaClass.simpleName)
                refreshScreen(lastResult = null)
            }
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
        // A3 startup-closure: a degraded bind leaves no capture window — the press is STATED,
        // never a silent dead control (same rule as [submitUtterance]).
        val g = graph ?: run {
            turnFailure = UiTurnFailure(cause = VEHICLE_NOT_BOUND_CAUSE)
            refreshScreen(lastResult = null)
            return
        }
        uiScope.launch {
            turnPhase = UiTurnPhase.IN_FLIGHT
            partialTokenCount = 0
            pushToTalkPressHeld = true
            try {
                val outcome = withContext(Dispatchers.Default) { g.pushToTalkController().beginPushToTalk() }
                outcome.reply?.let { reply ->
                    visibleTurns += (outcome.utteranceText ?: "(spoken)") to reply
                }
                // P8 (ADR-057): a SPOKEN command that asked for confirmation is ANSWERABLE — the
                // DISPLAY-ONLY prompt facts cross the `:ui` seam (tool + argument summary + the
                // register), the SAME Yes/No controls render, and the answer travels the SAME
                // §13.2 authority. Critically, the shell does NOT fabricate a token: the real
                // correlation id and target value stay in the voice session, and the answer is
                // submitted through the session-backed answer path below, which forwards the
                // WORD to `processConfirmation` against the REAL pending the registry holds.
                // A synthesized PendingConfirmation with a shell-invented token would be an
                // out-of-band approval route — the exact class of thing §13.2 correlation
                // exists to prevent (ADR-027).
                voicePendingToolName = outcome.pendingToolName
                voicePendingArgumentsSummary = outcome.pendingArgumentsSummary
                voicePendingLanguage = outcome.pendingLanguage
                pushToTalkStatusLabel = pushToTalkStatusLabel(outcome)
                refreshScreen(lastResult = null)
                turnPhase = UiTurnPhase.IDLE
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // P4 (ADR-051): stated, not crashed — same rule as the text path, and the
                // capture window is released by the finally below.
                turnPhase = UiTurnPhase.IDLE
                turnFailure = UiTurnFailure(cause = e.javaClass.simpleName)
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
        val g = graph ?: run {
            turnFailure = UiTurnFailure(cause = VEHICLE_NOT_BOUND_CAUSE)
            refreshScreen(lastResult = null)
            return
        }
        val s = session ?: return
        val awaiting = pending
        // P8 (ADR-057): a pending raised by a SPOKEN turn has no shell-held token — its
        // authority lives in the voice session. The answer is forwarded through the session's
        // OWN processConfirmation against the REAL pending the registry holds; the shell
        // submits only the WORD. (A text-path pending takes the pre-existing path below.)
        if (awaiting == null) {
            if (voicePendingToolName == null) return
            uiScope.launch {
                turnPhase = UiTurnPhase.IN_FLIGHT
                try {
                    val outcome = withContext(Dispatchers.Default) {
                        g.voiceAnswerConfirmation(answer, voicePendingLanguage)
                    }
                    visibleTurns += answer to outcome.reply
                    voicePendingToolName = null
                    voicePendingArgumentsSummary = null
                    voicePendingLanguage = null
                    refreshScreen(lastResult = null)
                    turnPhase = UiTurnPhase.IDLE
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    turnPhase = UiTurnPhase.IDLE
                    turnFailure = UiTurnFailure(cause = e.javaClass.simpleName)
                    refreshScreen(lastResult = null)
                }
            }
            return
        }
        uiScope.launch {
            turnPhase = UiTurnPhase.IN_FLIGHT
            partialTokenCount = 0
            try {
                val outcome = withContext(Dispatchers.Default) {
                    g.textTurns.processConfirmation(s, answer, awaiting, pendingLanguage)
                }
                visibleTurns += answer to outcome.response
                pending = null
                pendingLanguage = null
                refreshScreen(outcome.result)
                turnPhase = UiTurnPhase.IDLE
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                turnPhase = UiTurnPhase.IDLE
                turnFailure = UiTurnFailure(cause = e.javaClass.simpleName)
                refreshScreen(lastResult = null)
            }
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
     * A3 startup-crash closure: the recovery action for a degraded bind. Rebinds the REAL
     * rung WITHOUT touching stored memory — the inverse of [resetStoredMemory], for a
     * CarService handshake that failed at launch and may succeed now.
     *
     * `internal` for the device proofs: the degraded-bind surface the proofs drive is this
     * entry — the exact call the recovery control makes (the rung-22 discipline: no test
     * presses a button; the entry the control calls is what the test drives).
     */
    internal fun retryVehicleBind() {
        memoryError = null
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

    /**
     * P6 (ADR-056): seeds the conversation surface from the durable store at bind.
     *
     * The store records BOTH speakers per turn (ADR-037 D4), so the pairs the surface wants
     * (utterance + reply) are recovered by walking the records in order and pairing each
     * USER record with the ASSISTANT record that follows it — the recorder writes them
     * adjacently. An unpaired trailing USER record (a crash mid-turn) is dropped: half a
     * conversation is not a conversation to render.
     *
     * Reads are NOT consent-gated (ADR-037 D3), so this restores whatever was stored while
     * scopes were granted, even if they are revoked now; the toggles govern writes.
     */
    private fun restoreVisibleHistory() {
        val store = graph?.conversationStore ?: return
        val records = try {
            store.recentTurns(HISTORY_RESTORE_LIMIT)
        } catch (e: Exception) {
            // An unreadable store fails closed at construction (ADR-035 D5), so this catch is
            // for a failure DURING the read — stated through the same surface, never swallowed.
            memoryError = UiMemoryError(cause = e.javaClass.simpleName, recoverable = false)
            return
        }
        if (records.isEmpty()) return
        val pairs = ArrayList<Pair<String, com.aurocopilot.agent.respond.TurnResponse>>()
        var i = 0
        while (i < records.size) {
            val record = records[i]
            val reply = records.getOrNull(i + 1)
            if (record.speaker.name == "USER" && reply != null && reply.speaker.name == "ASSISTANT") {
                val language = runCatching { Language.valueOf(reply.language) }.getOrDefault(Language.EN)
                pairs += record.text to com.aurocopilot.agent.respond.TurnResponse(
                    text = reply.text,
                    language = language,
                    mode = ResponseMode.CONFIRM_RESULT,
                )
                i += 2
            } else {
                // An unpaired or unexpected record: skip it rather than render a broken pair.
                i += 1
            }
        }
        if (pairs.isNotEmpty()) {
            visibleTurns.clear()
            visibleTurns.addAll(pairs)
        }
    }

    /** Re-maps the L1 state from the visible turns + the live §20 control surface. */
    private fun refreshScreen(lastResult: CommandResult?) {
        // A3: a degraded bind still renders — with the stated bind failure. The graph-backed
        // facts (§20 counts, recorder failures) do not exist without a graph, so they fall to
        // the mapper's own defaults; a successful rebind re-renders them from the real rung.
        val g = graph
        screenState = mapper.map(
            turns = visibleTurns.toList(),
            lastResult = lastResult,
            persistence = memoryPersistence.snapshot().filterKeys { it in WIRED_SCOPES },
            // P12 (ADR-059): the count comes from the recorder's own accounting instead of
            // decrypting up to 500 durable payloads on every render — the read was the count's
            // only consumer, and the decryption cost scaled with history.
            storedTurns = g?.conversationStore?.countAll() ?: 0,
            // §23's audit vocabulary is closed, so a non-fatal memory write failure has no audit
            // class to go to — the recorder exposes it and this surface is where it is disclosed.
            writeFailure = g?.conversationRecorder?.lastWriteFailure,
            pendingConfirmation = pending
                // P8 (ADR-057): a voice-raised pending renders the SAME display prompt from its
                // display-only facts — the mapper's prompt carries no correlation id either way.
                ?: voicePendingToolName?.let { toolName ->
                    com.aurocopilot.agent.conversation.PendingConfirmation(
                        correlationId = java.util.UUID(0, 0),
                        toolName = toolName,
                        argumentsSummary = voicePendingArgumentsSummary ?: "",
                        targetValue = com.aurocopilot.domain.Value.StringValue(""),
                    )
                },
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

        /** The durable-memory directory under the app's private files area (ADR-035 D6). */
        const val MEMORY_DIRECTORY_NAME = "l4-memory"

        /**
         * A3 startup-crash closure: the bounded CarService-handshake retry window. The
         * handshake itself runs on Default inside [bindGraph] — never the main thread; a
         * failure that survives this window degrades the bind (stated surface) instead of
         * crashing the process.
         */
        const val CONNECTION_RETRY_COUNT = 3

        /** Delay between handshake attempts; [CONNECTION_RETRY_COUNT] minus 1 fires total. */
        const val CONNECTION_RETRY_DELAY_MS = 1_500L

        /**
         * A3 startup-closure: the cause shown when a turn is attempted with no bound graph
         * (the degraded-bind state before a successful reconnect). Class-name shape, content
         * free — the §22 rule holds.
         */
        const val VEHICLE_NOT_BOUND_CAUSE = "VehicleNotBound"

        /**
         * Rung 29 (ADR-065): the shipped L4 knowledge corpus, an Open Knowledge Format bundle.
         * Demo-grade content, labelled as such in the bundle itself — this is the INTAKE PATH
         * being exercised in the shipped app, not a claim about corpus quality (§22's corpora
         * remain DATA REQUIRED).
         */
        const val KNOWLEDGE_BUNDLE_ASSET = "okf/knowledge.okf.json"

        /** P6 (ADR-056): how much stored history a launch restores — bounded for glanceability. */
        const val HISTORY_RESTORE_LIMIT = 40

        /**
         * P12 (ADR-059): the restore cap for the recentTurns read at bind — kept for the
         * restore path; the §20 count no longer reads records at all (see countAll). The old
         * STORED_TURN_VIEW_LIMIT = 500 is retired with the read that needed it.
         */
        const val STORED_TURN_VIEW_LIMIT = 500

        /**
         * P7 (ADR-052) / P13 (ADR-060): the shell's SLM transport, now RESOLVED from the
         * build's config seam (`aaos.slmBinding` → `BuildConfig.SLM_BINDING`) instead of
         * being pinned to the fake. A build that names no property keeps `FAKE`, so the
         * deterministic rung and the device proofs are unchanged; a build that names the
         * device transport binds it, and a device without a reachable server fails closed at
         * the turn (stated MODEL_FAILURE), never silently.
         *
         * Parsed through the CLOSED enum (spec §0): the Gradle side validated the name at
         * build time, so an unknown value cannot ship — and if one ever did, this throws
         * rather than coercing to a working transport.
         */
        val SLM_BINDING: SlmBinding = SlmBinding.parseWire(BuildConfig.SLM_BINDING)

        /**
         * P14 (ADR-061): the same seam for the ASR half — the first time a real speech engine
         * has been selectable from the installed artifact. `FAKE` (the default) is the
         * fixture; `LOCAL_SERVER` binds the real transport, which needs an engine the user
         * started (the repo ships none).
         */
        val ASR_BINDING: AsrBinding = AsrBinding.parseWire(BuildConfig.ASR_BINDING)

        /**
         * Plan Phase 5 (J-2): the vehicle data source, from the build's `aaos.vehicleSource`.
         * `valueOf` on the closed enum: the build already validated the name, and an unknown one
         * throws here rather than being coerced to either source.
         */
        val VEHICLE_SOURCE: VehicleDataOrigin = VehicleDataOrigin.valueOf(BuildConfig.VEHICLE_SOURCE)

        /**
         * The loopback endpoints, when the build names them. Blank means "use the transport's
         * own default". These are the ONLY place the shell touches an endpoint, and they are
         * build facts rather than source literals — `SlmEngineBoundaryTest` (ADR-046 D8)
         * forbids the latter in this module's production sources.
         */
        val SLM_BASE_URL: String? = BuildConfig.SLM_BASE_URL.ifBlank { null }
        val ASR_BASE_URL: String? = BuildConfig.ASR_BASE_URL.ifBlank { null }

        /**
         * P1 (ADR-048): the saved-instance key carrying [hasRequestedMicPermission]. It is a
         * SAVED key rather than a durable preference on purpose — the flag only has to outlive a
         * configuration change or a process death within one task, and persisting it forever
         * would make the permission state impossible to reset.
         */
        const val KEY_MIC_REQUESTED = "aurocopilot.mic.requested"

        /**
         * The words the accept/deny controls submit. Canonical English because they are the
         * classifier's inputs, not prose: `classifyConfirmation` accepts the closed set in every
         * register, and the REPLY register comes from the turn that asked (pendingLanguage).
         */
        const val CONFIRM_ANSWER = "yes"
        const val DENY_ANSWER = "no"
    }

    /**
     * P1 (ADR-048): the state is re-derived on every resume — see [refreshMicPermission] for why
     * a latched value would be wrong. This is also the return path from the system settings
     * screen, which is the only action that can change a permanently denied permission.
     */
    override fun onResume() {
        super.onResume()
        refreshMicPermission()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_MIC_REQUESTED, hasRequestedMicPermission)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Stop telemetry before the scope goes: one collector per bound graph, and a
        // destroyed screen must not keep polling the adapter.
        graph?.stopAnalytics()
        uiScope.cancel()
        graph = null
        session = null
    }
}

/**
 * P1 (ADR-048): the record of which action the microphone gate chose, for the instrumented
 * proofs. See [AuroCopilotActivity.installMicTestSeam] — the seam suppresses the platform
 * launch and counts the decision, so the test asserts the GATE, not a dialog's side effects.
 */
internal class MicActionRecorder {
    var requestLaunches: Int = 0
    var settingsLaunches: Int = 0
}

/**
 * On-device permission truth. P1 (ADR-048) split the two permission questions apart; P7
 * (ADR-052) makes the CAR-CAPABILITY half derive from the PLATFORM instead of assuming:
 *
 *  - a DANGEROUS car permission is granted iff the package actually holds it
 *    (`checkPermission` on the platform — the same derivation shape the RECORD_AUDIO gate
 *    uses, because it is the same kind of fact);
 *  - a NORMAL permission is held by construction (install-time, auto-granted);
 *  - SIGNATURE_PRIVILEGED reports UNKNOWN (null), which the frozen fail-closed rule resolves
 *    to NOT grantable — allowlisting is a provisioning fact no runtime query can answer, and
 *    AaosCarConnection's KDoc records why a stock image answers "no".
 *
 * CarService remains the real enforcement point for every property call (defense in depth);
 * what changed is that the chain's OWN gate no longer asserts a grant the package may not
 * hold — a denial now surfaces as policy DENIED with a REASON instead of an access error from
 * CarService the driver cannot distinguish from a broken car.
 */
private class PlatformShellPermissionState(private val context: android.content.Context) : PermissionState {
    override fun granted(capabilityId: String): Boolean {
        val protection = CarPermissionProtection.of(capabilityId) ?: return true
        return when (protection) {
            // Install-time: granted by construction on every image this app installs on.
            CarPermissionProtection.NORMAL -> true
            // Runtime: derive from the package's actual grant — the honest derivation.
            CarPermissionProtection.DANGEROUS ->
                context.checkPermission(capabilityId, android.os.Process.myPid(), android.os.Process.myUid()) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            // Not runtime-derivable: fail closed to UNKNOWN and let the chain resolve it.
            CarPermissionProtection.SIGNATURE_PRIVILEGED -> false
        }
    }

    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
}
