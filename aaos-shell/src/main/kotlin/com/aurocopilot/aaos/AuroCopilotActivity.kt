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
import androidx.lifecycle.ViewModelProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

    /** Plan Phase 1: the retained session — see [ShellSession]. Resolved on first use, after onCreate began. */
    private val shell: ShellSession by lazy { ViewModelProvider(this)[ShellSession::class.java] }

    /** Plan Phase 1: the turn scope is the retained session's, so a recreation does not cancel a turn. */
    private val uiScope: CoroutineScope get() = shell.scope

    /** Presentation state observed by the Compose surface (ADR-025 D1's L1 contract). */
    private var screenState by retained(ShellSession::screenState)

    private var graph by retained(ShellSession::graph)
    private var session by retained(ShellSession::conversationSession)
    private val visibleTurns get() = shell.visibleTurns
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
    private var drivingMode by retained(ShellSession::drivingMode)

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
    private var forcedDrivingMode by retained(ShellSession::forcedDrivingMode)

    /** The live collection of the adapter's stream; replaced (not stacked) on a graph rebind. */
    private var drivingObservation by retained(ShellSession::drivingObservation)

    /**
     * Starts observing the driving-state stream after the graph exists.
     *
     * Both bind paths call this (the injected test graph and the real one), because a shell whose
     * seams were injected still has to render the mode. Unbound/absent adapters leave the state at
     * UNKNOWN — the port's own default answers that, so there is no second default here.
     */
    private fun observeDrivingState() {
        val g = graph ?: return
        // Plan Phase 1 (guardian B1): this collector lives as long as the RETAINED session, so it
        // must close over the session, never over this Activity — reading the delegated fields
        // through `this` kept the first Activity (window, composition) reachable until onCleared.
        val s = shell
        s.drivingObservation?.cancel()
        s.drivingObservation = s.scope.launch {
            g.adapter.drivingStateUpdates.collect { mode ->
                if (s.forcedDrivingMode == null) {
                    s.drivingMode = mode
                    // The analytics dashboard reads its OWN mode copy (its banner and any
                    // gated interaction derive from it), so the live stream must reach it
                    // too — measured on emulator-5554, 2026-10-03: with only the init-time
                    // push, the shell badge said PARKED while the dashboard still said
                    // "Driving state unknown", a stale mode presented to the driver.
                    s.analyticsUiState?.updateDrivingMode(mode)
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
    private var analyticsUiState by retained(ShellSession::analyticsUiState)
    private var maintenance by retained(ShellSession::maintenance)
    private var profileBooks by retained(ShellSession::profileBooks)
    private var pins by retained(ShellSession::pins)

    /** The analytics collectors' parent job; replaced (not stacked) on a graph rebind. */
    private var analyticsScopeJob by retained(ShellSession::analyticsScopeJob)

    /** Plan Phase 5: the drive simulator's clock on a SIMULATED build; replaced on a rebind. */
    private var simulatorJob by retained(ShellSession::simulatorJob)
    private var obdLiveJob by retained(ShellSession::obdLiveJob)

    /**
     * ADR-045: the last push-to-talk outcome, as a driver-facing status line. Null after a
     * successful voiced reply (the reply itself is the visible outcome) and before the first
     * press, so the surface never shows a stale failure over a later success.
     *
     * P2 (ADR-049): a resource-backed spec rather than resolved prose — the shell no longer knows
     * what language the status line is in, which is the point.
     */
    private var pushToTalkStatusLabel by retained(ShellSession::pushToTalkStatusLabel)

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
    private var memoryExpanded by retained(ShellSession::memoryExpanded)

    /**
     * Sprint 30: whether the analytics dashboard is open.
     *
     * Same discipline as [memoryExpanded] — surface state driven by the control itself so the
     * device proofs can assert both states. Default CLOSED to preserve conversation list height
     * (ADR-046 D2's measurement). The dashboard is glanceable (ADR-029 D4) so it renders even
     * when driving, but interactions are gated by DrivingModeLayout.
     */
    private var analyticsExpanded by retained(ShellSession::analyticsExpanded)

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
        if (granted) startMicInteraction()
    }

    /** ACR-O1 (ADR-091): BLUETOOTH_CONNECT, asked only from the OBD-II card's "Allow Bluetooth". */
    private val bluetoothPermissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        shell.bluetoothRequested = true
        refreshObdState()
    }

    /** ACR-D1 (ADR-118): the export range waiting for the driver to pick a destination. */
    private var pendingDrivingDataExport: Pair<java.time.Instant, java.time.Instant>? = null

    /** ACR-D1: the last export's outcome, shown on the Data and privacy card. */
    private val drivingDataExportOutcome =
        kotlinx.coroutines.flow.MutableStateFlow<com.aurocopilot.ui.analytics.DrivingDataExportOutcome?>(null)

    /**
     * ACR-D1: the driver picks where the CSV goes (the system's save dialog — the app holds no storage
     * permission). The export streams chunk by chunk from the archive into that document, off the
     * main thread; nothing is staged in plaintext on disk, and nothing is sent anywhere.
     */
    private val drivingDataExportRequest = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        val range = pendingDrivingDataExport
        pendingDrivingDataExport = null
        val archive = graph?.drivingDataArchive
        if (uri == null || range == null || archive == null) return@registerForActivityResult
        uiScope.launch(com.aurocopilot.ui.analytics.StoreDispatcher) {
            drivingDataExportOutcome.value = try {
                val result = contentResolver.openOutputStream(uri)?.use { stream ->
                    java.io.OutputStreamWriter(stream, Charsets.UTF_8).let { w -> archive.exportCsv(range.first, range.second, w) }
                } ?: throw java.io.IOException("no output stream")
                com.aurocopilot.ui.analytics.DrivingDataExportOutcome(result.rows, result.problems.size)
            } catch (e: Exception) {
                com.aurocopilot.ui.analytics.DrivingDataExportOutcome(0, 0, failure = e.javaClass.simpleName)
            }
        }
    }

    /** ACR-D3 (ADR-120): the location permission was refused; GPS speed stays off and the card says so. */
    private var gpsPermissionDenied by androidx.compose.runtime.mutableStateOf(false)

    /**
     * ACR-D3: the location permission, asked ONLY when the driver turns on GPS for speed. On a grant the
     * setting is saved; on a refusal it stays off and the card states why.
     */
    private val locationPermissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        // Approximate location alone gives no usable speed: GPS speed needs PRECISE location.
        val precise = results[Manifest.permission.ACCESS_FINE_LOCATION] == true
        gpsPermissionDenied = !precise
        if (precise) setGpsForSpeed(true)
    }

    /** ACR-D3: the card's GPS switch. Turning it ON asks for the permission first when it is not held. */
    internal fun onGpsChoice(on: Boolean) {
        if (on && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // Android 12+: FINE is asked together with COARSE (the driver may choose approximate).
            locationPermissionRequest.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        gpsPermissionDenied = false
        setGpsForSpeed(on)
    }

    private fun setGpsForSpeed(on: Boolean) {
        val book = graph?.motionSettings ?: return
        uiScope.launch(com.aurocopilot.ui.analytics.StoreDispatcher) { book.set(book.settings.value.copy(gpsForSpeed = on)) }
    }

    /** ACR-O1 (guardian): asked, denied, and no rationale ⇒ the platform will show no dialog again. */
    private fun bluetoothBlocked(): Boolean =
        // ACR-H5 (ADR-137): below Android 12 the permission is granted at install, so it can never be blocked.
        bluetoothNeedsRuntimeRequest(android.os.Build.VERSION.SDK_INT) &&
            shell.bluetoothRequested && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)

    /**
     * "Allow Bluetooth" — the card's one permission action: ask while the platform would show a
     * dialog; otherwise open this app's settings. `internal` so the ACR-D device audit drives the
     * exact entry the card calls. The requested flag flips BEFORE the launch (the ADR-048 rule: a
     * process death mid-dialog must not forget that a request happened).
     */
    internal fun onAllowBluetooth() {
        val recorder = bluetoothActionRecorder
        if (shell.obdState == com.aurocopilot.ui.analytics.ObdAdapterState.PermissionBlocked) {
            if (recorder != null) {
                recorder.settingsLaunches++
                return
            }
            startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null),
                ),
            )
        } else {
            shell.bluetoothRequested = true
            if (recorder != null) {
                recorder.requestLaunches++
                return
            }
            bluetoothPermissionRequest.launch(bluetoothPermissionFor(android.os.Build.VERSION.SDK_INT))
        }
    }

    /**
     * ADR-092 — ACR-D's per-permission device audit for BLUETOOTH_CONNECT, on the ADR-048 P1 seam.
     * Non-null ONLY while an instrumented test drives this activity: it records which platform
     * action the gate chose and suppresses the launch (a system dialog or the settings app would
     * turn the assertion into a hang). It never changes the DECISION — that is what is under test.
     */
    private var bluetoothActionRecorder: PermissionActionRecorder? = null

    /**
     * Forces the derived adapter state and installs the recorder. `bluetoothRequested` is set to
     * match, so the forced state is one the derivation could have produced (BLOCKED implies a prior
     * request). While installed, [refreshObdState] does not re-derive over the forced state.
     */
    internal fun installBluetoothTestSeam(
        state: com.aurocopilot.ui.analytics.ObdAdapterState,
        recorder: PermissionActionRecorder,
    ) {
        bluetoothActionRecorder = recorder
        shell.bluetoothRequested = state == com.aurocopilot.ui.analytics.ObdAdapterState.PermissionBlocked
        shell.obdState = state
    }

    /** The adapter state the shell derived (or a test forced) — read by the ACR-D audit. */
    internal val obdStateForAudit: com.aurocopilot.ui.analytics.ObdAdapterState? get() = shell.obdState

    /**
     * ACR-O1 (ADR-091): re-derives the OBD-II card's state. Application context only — the read
     * that calls this runs in the session scope, which outlives any one Activity.
     */
    internal fun refreshObdState() {
        if (bluetoothActionRecorder != null) return // a forced audit state is not re-derived over
        // ADR-094 (closes ADR-091's recorded item): the derivation is a preferences read plus a
        // `bondedDevices` binder call, so it runs on IO and only the result is published on main.
        // The rationale check is an Activity call and is read HERE, on main, before the switch.
        val app = applicationContext
        val session = shell
        val reading = session.obdReading
        val blocked = bluetoothBlocked()
        val generation = ++session.obdStateGeneration
        uiScope.launch {
            val state = withContext(Dispatchers.IO) { computeObdState(app, reading, OBD_PATH, blocked) }
            // Guardian (ADR-094): results arrive in completion order; only the NEWEST request
            // publishes, so an older "not reading" can never land over a newer "reading".
            if (bluetoothActionRecorder == null && generation == session.obdStateGeneration) session.obdState = state
        }
    }

    /**
     * The synchronous derivation, for the ACR-D device audit only: it reads the state straight
     * back on the main thread, which is what [refreshObdState] no longer does.
     */
    internal fun refreshObdStateNow() {
        if (bluetoothActionRecorder != null) return
        shell.obdState = computeObdState(applicationContext, shell.obdReading, OBD_PATH, bluetoothBlocked())
    }

    private fun readObdNow() {
        val g = graph ?: return
        val app = applicationContext
        val session = shell
        session.obdReading = true
        val blocked = bluetoothBlocked()
        val started = ++session.obdStateGeneration
        uiScope.launch {
            // Blocking Bluetooth I/O and the state derivation, off the main thread (ADR-094); the
            // source keeps the reading it returns. Each publish claims a newer generation.
            val reading = withContext(Dispatchers.IO) {
                computeObdState(app, reading = true, platformBuild = OBD_PATH, permissionBlocked = blocked)
            }
            if (started == session.obdStateGeneration) session.obdState = reading
            withContext(Dispatchers.IO) { g.refreshObdDiagnostics() }
            session.obdReading = false
            session.analyticsUiState?.refreshDiagnostics()
            val finished = ++session.obdStateGeneration
            val done = withContext(Dispatchers.IO) {
                computeObdState(app, reading = false, platformBuild = OBD_PATH, permissionBlocked = blocked)
            }
            if (finished == session.obdStateGeneration) session.obdState = done
        }
    }

    private fun chooseObdAdapter(adapter: com.aurocopilot.domain.analytics.PairedAdapter) {
        ObdAdapterPrefs(applicationContext).write(adapter)
        // ADR-100: on a head unit the live loop opens the new link itself (within one reconnect
        // interval); reading codes before it has would state "unreachable" for an adapter that is fine.
        if (dropObdLiveLink()) refreshObdState() else readObdNow()
    }

    /** ADR-100: a new choice (or none) closes the head unit's live link; its loop reconnects to the choice. */
    private fun dropObdLiveLink(): Boolean {
        val obd = graph?.adapter as? com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter ?: return false
        uiScope.launch(Dispatchers.IO) { obd.disconnect() }
        return true
    }

    private fun forgetObdAdapter() {
        ObdAdapterPrefs(applicationContext).clear()
        dropObdLiveLink()
        graph?.forgetObdDiagnostics()
        shell.analyticsUiState?.refreshDiagnostics()
        refreshObdState()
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

    /** ADR-105: flips Voice / Text and persists it. A running conversation is stopped first. */
    internal fun toggleConversationMode() {
        if (handsFreePhase != null) stopHandsFreeConversation()
        val next = if (conversationMode == com.aurocopilot.ui.ConversationMode.VOICE) {
            com.aurocopilot.ui.ConversationMode.TEXT
        } else {
            com.aurocopilot.ui.ConversationMode.VOICE
        }
        conversationMode = next
        conversationModeStore?.write(next)
    }

    /** ADR-105 test seam: installs a store and applies its value (the language seam's pattern). */
    internal fun installConversationModeStore(store: ConversationModeStore) {
        conversationModeStore = store
        conversationMode = store.read()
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
        // ADR-135 D4.3: no usable recognizer on this build/device — ask for nothing, record nothing, say so.
        if (voiceInputBlocked()) return
        when (micPressAction(micPermission)) {
            MicPressAction.CAPTURE -> startMicInteractionAfterWakeLoop()
            MicPressAction.REQUEST -> requestMicPermission()
            MicPressAction.OPEN_SETTINGS -> openAppSettings()
        }
    }

    /**
     * ADR-105: what a permitted Mic press does. While a hands-free conversation runs it is the Stop
     * control; otherwise VOICE mode starts a conversation and TEXT mode takes one request.
     */
    private fun startMicInteraction() {
        // ADR-135 D4.3: checked again here — the permission-result callback also lands here, and a
        // permission granted from outside the app (system settings, `adb pm grant`) must not open a capture.
        if (voiceInputBlocked()) return
        when {
            handsFreePhase != null -> stopHandsFreeConversation()
            conversationMode == com.aurocopilot.ui.ConversationMode.VOICE -> startHandsFreeConversation()
            else -> beginPushToTalk()
        }
    }

    /**
     * ADR-135 D4.3, ACR-H5: true (and the line stated) when this build has no usable speech recognizer on this
     * device: the INFO_ONLY and OBD_ADAPTER builds below Android 13. Every other build answers false.
     */
    private fun voiceInputBlocked(): Boolean {
        if (!voiceInputUnavailable(VEHICLE_SOURCE, ASR_BINDING, android.os.Build.VERSION.SDK_INT)) return false
        if (handsFreePhase != null) stopHandsFreeConversation()
        pushToTalkStatusLabel = LabelSpec(R.string.shell_mic_voice_unavailable)
        return true
    }

    /**
     * P1 (ADR-048): the affordance the screen renders beside the permission label. Same two
     * actions as a press in the same states — a control that offered a re-request where a press
     * opened settings (or the reverse) would be two sources of truth for one decision.
     */
    internal fun onMicPermissionAction() {
        // ADR-135 D4.3 (guardian N1): where voice is unavailable, the card's button asks for nothing either.
        if (voiceInputBlocked()) return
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
    // @Volatile lives on the retained field (ShellSession.pushToTalkPressHeld).
    private var pushToTalkPressHeld by retained(ShellSession::pushToTalkPressHeld)

    // ADR-105: the hands-free conversation (retained, so a recreation neither stops nor duplicates it).
    private var conversationMode by retained(ShellSession::conversationMode)
    private var handsFreePhase by retained(ShellSession::handsFreePhase)
    private var handsFreeStopRequested by retained(ShellSession::handsFreeStopRequested)
    private var conversationModeStore: ConversationModeStore? = null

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
    private val memoryPersistence get() = shell.memoryPersistence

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
    private var pending by retained(ShellSession::pending)
    private var pendingLanguage by retained(ShellSession::pendingLanguage)

    /**
     * P8 (ADR-057): the DISPLAY-ONLY prompt facts of a §13.2 pending raised by a SPOKEN turn.
     * Deliberately NOT a `PendingConfirmation` — the real token and target value stay inside
     * the voice session where the registry put them, and the shell's answer path forwards the
     * WORD through the session-backed authority. The shell can only ASK; it can never submit
     * an answer for a token it invented (ADR-027's out-of-band rule, held by construction).
     */
    private var voicePendingToolName by retained(ShellSession::voicePendingToolName)
    private var voicePendingArgumentsSummary by retained(ShellSession::voicePendingArgumentsSummary)
    private var voicePendingLanguage by retained(ShellSession::voicePendingLanguage)

    /**
     * P4 (ADR-051): the turn-phase state the surface renders — IN_FLIGHT from dispatch to
     * settle, FAILED only for an UNEXPECTED throw outside the chain's closed failure
     * vocabulary (the chain completes its own failures as deterministic replies; those are
     * not failures OF the shell). The failure notice is deliberately NOT auto-cleared: the
     * driver dismisses it, because a notice that vanishes on the next success is how "the
     * last one failed" becomes "everything is fine".
     */
    private var turnPhase by retained(ShellSession::turnPhase)
    private var partialTokenCount by retained(ShellSession::partialTokenCount)
    private var turnFailure by retained(ShellSession::turnFailure)

    /**
     * Sprint 21 (ADR-037): non-null when the durable store could not be READ and the graph fell
     * back to the in-memory rung. The failure is stated to the driver rather than swallowed, and
     * carries the recovery action (see [resetStoredMemory]).
     */
    private var memoryError by retained(ShellSession::memoryError)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // P10 (ADR-054): the crash surface — an uncaught exception is LOGGED (class name +
        // stack trace; the §22 rule governs what reaches the DRIVER, and logcat is not the
        // driver) before the platform's own handler runs, so a crash leaves evidence instead
        // of a silent process death. The default handler still terminates: swallowing
        // uncaught throws would trade a diagnosable crash for a corrupted half-state.
        // Plan I-13: once per PROCESS — installing it per Activity instance chained a new wrapper
        // around the previous one on every recreation (duplicate crash logs).
        if (!crashSurfaceInstalled) {
            crashSurfaceInstalled = true
            val platformHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                android.util.Log.e(
                    "AAOS_CRASH",
                    "uncaught on ${thread.name}: ${throwable.javaClass.name}",
                    throwable,
                )
                platformHandler?.uncaughtException(thread, throwable)
            }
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
        // ADR-105: the Voice / Text choice, same read-at-bind rule and the same test-seam precedence.
        val modeStore = conversationModeStore ?: SharedPreferencesConversationModeStore(this)
            .also { conversationModeStore = it }
        conversationMode = modeStore.read()

        // Plan Phase 1: bind ONCE per retained session, off the main thread (see [bindGraph]). A
        // recreation (day/night, locale, font scale) finds the session bound — or binding — and
        // simply renders it: no CarService rebind, no cancelled turn, no lost confirmation. A
        // degraded bind is NOT retried automatically; the driver's Reconnect does that.
        if (graph == null && shell.bindJob?.isActive != true && memoryError == null) {
            bindGraph()
        }

        // Render the control surface BEFORE the first turn, so what the app may record — and
        // how much it already holds — is visible at launch. The bind re-renders when it lands,
        // which is where a RESTART shows its restored turn count.
        refreshScreen(shell.lastResult)

        setContent {
            // P2 (ADR-049): the chrome language wraps the theme, so `stringResource` resolves
            // through a locale-adjusted Context everywhere below — including inside Material3's
            // own composition — and the chrome's layout direction follows the same value.
            // ADR-089: selecting a driver switches the interface to their language — once per
            // selection (retained key), so a later manual toggle is not undone by a recreation.
            val activeDriver = profileBooks?.roster?.roster?.collectAsState()?.value?.active
            val activeDriverKey = activeDriver?.let { "${it.id}:${it.language}" }
            androidx.compose.runtime.LaunchedEffect(activeDriverKey) {
                if (activeDriverKey != null && activeDriverKey != shell.lastAppliedDriver) {
                    shell.lastAppliedDriver = activeDriverKey
                    val wanted = if (activeDriver.language == com.aurocopilot.domain.analytics.ProfileLanguage.UR) ChromeLanguage.UR else ChromeLanguage.EN
                    if (chromeLanguage != wanted) {
                        chromeLanguage = wanted
                        chromeLanguageStore?.write(wanted)
                    }
                }
            }
            ChromeLanguageProvider(chromeLanguage) {
                AuroCopilotTheme {
                    // Plan Phase 6: the cockpit frame around the unchanged Copilot surface.
                    CockpitScreen(
                        destination = shell.destination,
                        onNavigate = { navigateTo(it) },
                        systemStatus = shell.systemStatus,
                        needsAttention = needsAttention(),
                        drivingMode = drivingMode,
                        analyticsUiState = analyticsUiState,
                        maintenance = maintenance,
                        pins = pins,
                        profiles = profileBooks,
                        obdCard = shell.obdState?.let { state ->
                            {
                                com.aurocopilot.ui.analytics.ObdAdapterCard(
                                    state = state,
                                    drivingMode = drivingMode,
                                    onAllowBluetooth = { onAllowBluetooth() },
                                    onChoose = { chooseObdAdapter(it) },
                                    onReadNow = { readObdNow() },
                                    onForget = { forgetObdAdapter() },
                                )
                            }
                        },
                        // ADR-102: the System surface's agent-graph explorer (read-only; null graph = stated).
                        contextProbe = { utterance -> graph?.traceContextGraph(utterance) },
                        systemControls = { SystemControls() },
                        // ACR-D3 (ADR-120): the device's motion and the driver's speeding measure.
                        motionCard = graph?.let { g ->
                            val motion = g.motion
                            val settings = g.motionSettings
                            if (motion != null && settings != null) {
                                {
                                    com.aurocopilot.ui.analytics.MotionCard(
                                        report = motion.report,
                                        settings = settings,
                                        drivingMode = drivingMode,
                                        onGpsChoice = { onGpsChoice(it) },
                                        gpsPermissionDenied = gpsPermissionDenied,
                                    )
                                }
                            } else {
                                null
                            }
                        },
                        copilot = { AuroCopilotScreen(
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
                        conversationMode = conversationMode,
                        handsFreePhase = handsFreePhase,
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
                        // ADR-136: the observed mode above is unchanged; only the surface's gate reads this.
                        benchMode = BENCH_MODE_ACTIVE,
                        wakeWord = shellWakeWord(),
                        onToggleWakeWord = { onToggleWakeWord(it) },
                    ) },
                        // ADR-136 (ACR-H4): INFO_ONLY debug bench test mode — opens the rail only, observes nothing new.
                        benchMode = BENCH_MODE_ACTIVE,
                    )
                }
            }
        }
    }

    /**
     * Plan Phase 1 (I-05): binds the graph OFF the main thread. The CarService handshake (with its
     * bounded retry), the asset read, OKF ingestion, the embedding fit, durable-store decryption and
     * the Keystore unwrap all ran inside `onCreate` on the main thread before this — the launch
     * window was blocked for all of it. Now [constructGraph] runs on Default and [applyBind] lands
     * the result on Main; a turn entry that arrives meanwhile waits for it ([awaitBindThen]) rather
     * than stating a failure.
     *
     * The rung-27 injection seam stays SYNCHRONOUS on purpose: a test graph is cheap, and the
     * device proofs drive the entry right after injecting.
     */
    private fun bindGraph() {
        // Plan Phase 1 (guardian B2): a new bind SUPERSEDES any bind still in flight — a
        // Reconnect double-tap or a test injection right after launch used to let the earlier
        // construction land afterwards, overwrite the current graph and leak its own (CarService
        // connection and telemetry collector included). The generation token decides who lands.
        val generation = ++shell.bindGeneration
        shell.bindJob?.cancel()
        shell.bindJob = null
        simulatorJob?.cancel()
        obdLiveJob?.cancel()
        // A rebind replaces the graph: release the old one's CarService connection first (I-07) —
        // but never ON the UI thread (ADR-100 guardian F1): closing can wait on a Bluetooth connect
        // in flight (the head unit's OBD link, up to its 10 s deadline) or an inference in flight.
        val closing = graph
        graph = null
        // Rung 27 test seam first (ADR-038 D4): an injected graph IS the graph — no fallback,
        // no custody override of the factory's own choices.
        graphFactoryOverride?.let { injected ->
            closing?.close() // test seam: injected fakes close at once, as before
            graph = injected()
            observeDrivingState()
            initializeAnalytics()
            initializeProfiles()
            session = graph?.textTurns?.openSession()
            pending = null
            pendingLanguage = null
            return
        }
        // The APPLICATION context only: the graph built here outlives the Activity (it lives in
        // the retained session), so nothing it holds may reference a destroyed screen.
        val app = applicationContext
        val retainedSession = shell
        // ATOMIC + NonCancellable: a superseding rebind can cancel this job, but never before the old
        // graph is closed — the close runs first, off Main, and the new construction only after it.
        shell.bindJob = uiScope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            closing?.let { old ->
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { old.close() }
            }
            // The construction always runs to completion; a result nobody will use — this bind was
            // superseded, or the session cleared mid-bind — is CLOSED, never dropped with its
            // CarService connection open (see [constructUnlessSuperseded]).
            val result = constructUnlessSuperseded(
                context = Dispatchers.Default,
                build = { constructGraph(app, retainedSession) },
                close = { it.graph?.close() },
                isCurrent = { generation == retainedSession.bindGeneration },
            ) ?: return@launch
            applyBind(result)
        }
    }

    /** Lands a background construction on Main: the post-bind steps the synchronous bind ran. */
    private fun applyBind(result: ShellBindResult) {
        graph = result.graph
        memoryError = result.memoryError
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
            initializeProfiles()
            // The simulator's clock: one advance per second, so its telemetry streams behave
            // like a continuous property and its driving state follows the scripted drive.
            result.simulator?.let { simulator ->
                simulatorJob = uiScope.launch(Dispatchers.Default) { simulator.run() }
            }
            // ADR-100: the head unit's live data — blocking Bluetooth I/O, so on IO; reconnects on
            // its own when the driver chooses an adapter or grants the permission.
            result.obdLive?.let { obd ->
                val app = applicationContext
                obdLiveJob = uiScope.launch(Dispatchers.IO) {
                    runObdLive(obd, adapterChosen = { ObdAdapterPrefs(app).read() != null }, permissionHeld = { hasBluetoothConnect(app) })
                }
            }
            // The model loads now, not on the first request. A build or a unit without room for it does nothing here.
            graph?.takeIf { it.inProcessEngine != null }?.let { bound ->
                uiScope.launch(Dispatchers.IO) { bound.warmUpModel() }
            }
            // P6 (ADR-056): the durable conversation store is the record of past turns — read it
            // back so a restart does not present as a fresh install. Reads are deliberately NOT
            // consent-gated (ADR-037 D3); the toggles govern WRITES.
            restoreVisibleHistory()
            // P6 (ADR-056): the vehicle-memory writer's first production observation — behind the
            // §20 gate (a revoked scope refuses at the byte seam, counted, never silent).
            try {
                graph?.vehicleMemoryWriter?.recordCapabilitySnapshot(graph?.capabilityRegistry?.all ?: emptyList())
            } catch (e: Exception) {
                memoryError = UiMemoryError(cause = e.javaClass.simpleName, recoverable = false)
            }
        }
        refreshScreen(lastResult = null)
    }

    /**
     * Plan Phase 1: true when a bind is in flight — [action] then runs once it lands, which is how
     * a press made during the (now asynchronous) launch window still reaches the chain.
     */
    private fun awaitBindThen(action: () -> Unit): Boolean {
        val job = shell.bindJob ?: return false
        if (!job.isActive) return false
        // Plan Phase 1 (guardian B5): never a silent wait — the press shows as in flight for the
        // bind's whole span (ADR-051), and IN_FLIGHT disables the controls, so repeated presses
        // during the window cannot queue up into concurrent turns once the bind lands.
        turnPhase = UiTurnPhase.IN_FLIGHT
        uiScope.launch {
            job.join()
            // The deferred entry sets its own phase; a failed bind states VehicleNotBound instead.
            turnPhase = UiTurnPhase.IDLE
            action()
        }
        return true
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
            dataOrigin = g.dataOrigin,
            diagnosticsSource = g.diagnosticsSource,
        )
        analyticsUiState?.updateDrivingMode(drivingMode)
        // Dashboard-features rung: the schedule loads from the graph's store (user data only).
        // The driver's stores load OFF the main thread (file I/O), inside the analytics scope so a
        // rebind cancels a load still in flight; the surfaces state "not available" until they land.
        val maintenanceStore = g.maintenanceStore
        val pinsStore = g.dashboardPreferencesStore
        CoroutineScope(uiScope.coroutineContext + job).launch {
            val (loadedMaintenance, loadedPins) = withContext(com.aurocopilot.ui.analytics.StoreDispatcher) {
                maintenanceStore?.let { com.aurocopilot.ui.analytics.MaintenanceController(it) } to
                    pinsStore?.let { com.aurocopilot.ui.analytics.PinnedSignalsController(it) }
            }
            maintenance = loadedMaintenance
            pins = loadedPins
        }
        g.startAnalytics()
    }

    /** ADR-089: the retention loop's job — retained, cancelled and replaced on every (re)bind. */
    private var profilesJob by retained(ShellSession::profilesJob)

    /**
     * ADR-089: the driver's books (constructed with the graph) and the retention sweep — at bind,
     * then every [RETENTION_SWEEP_INTERVAL_MS] while the session lives, on the store dispatcher.
     * Independent of analytics: conversation and activity retention must run even on a bind with no
     * analytics pipeline. ONE observer of the sweep report refreshes the trip list whenever any sweep
     * (the loop's, or the one a period change triggers) removed trips — no pruned trip stays on screen.
     */
    private fun initializeProfiles() {
        val g = graph ?: return
        // ACR-D3 (ADR-120): the device's motion listeners run while a graph is bound.
        g.motion?.start()
        profilesJob?.cancel()
        val job = SupervisorJob(uiScope.coroutineContext[Job])
        profilesJob = job
        val session = shell
        val repository = g.vehicleRepository
        profileBooks = ProfileBooks(
            roster = g.driverRoster,
            activity = g.activityLog,
            retention = g.retentionPolicy,
            sweeper = g.retentionSweeper,
            // An erase is not a sweep, so it refreshes the trip list itself (StateFlows are thread-safe).
            eraseTrips = repository?.let { r -> { r.removeAllTrips().also { if (it > 0) session.analyticsUiState?.refreshTrips() } } },
            activityCustodyUnavailable = session.activityCustodyUnavailable,
            vehicleProfile = g.vehicleProfile,
            drivingData = g.drivingDataArchive,
            drivingDataExport = g.drivingDataArchive?.let {
                com.aurocopilot.ui.analytics.DrivingDataExport(
                    start = { from, to ->
                        pendingDrivingDataExport = from to to
                        drivingDataExportRequest.launch("aurocopilot-driving-data.csv")
                    },
                    outcome = drivingDataExportOutcome,
                )
            },
        )
        val sweeper = g.retentionSweeper ?: return
        val scope = CoroutineScope(uiScope.coroutineContext + job)
        scope.launch {
            sweeper.lastReport.collect { report ->
                if ((report?.tripsRemoved ?: 0) > 0) session.analyticsUiState?.refreshTrips()
            }
        }
        scope.launch(com.aurocopilot.ui.analytics.StoreDispatcher) {
            while (true) {
                sweeper.sweep()
                kotlinx.coroutines.delay(RETENTION_SWEEP_INTERVAL_MS)
            }
        }
    }

    /**
     * Plan Phase 1 device-proof seam: true once no graph construction is in flight. The bind is
     * asynchronous now, so a proof that measures the BOUND surface (restored history, the store's
     * count, the layout floors) waits for this instead of measuring the pre-bind frame.
     */
    internal val isBindSettled: Boolean get() = shell.bindJob?.isActive != true

    /**
     * Plan Phase 6: moves the cockpit to [destination]. `internal` for the device proofs, which drive
     * the entry the rail calls (the rung-22 discipline: no test presses a button).
     */
    internal fun navigateTo(destination: ShellDestination) {
        shell.destination = destination
    }

    /**
     * Plan Phase 6: what the System surface states, read from the bound graph at composition time.
     * The graph and the bind job are retained-session state, and every bind re-renders the screen
     * (refreshScreen), so the status follows the bind without a separate observer.
     */
    private fun systemStatus(): UiSystemStatus {
        val g = graph
        return UiSystemStatus(
            vehicle = when {
                g != null -> VehicleLink.CONNECTED
                shell.bindJob?.isActive == true -> VehicleLink.CONNECTING
                else -> VehicleLink.NOT_CONNECTED
            },
            // Guardian F3b: the bound graph's DECLARED origin, not the build constant.
            dataOrigin = g?.dataOrigin,
            model = g?.modelStatus(),
            // Guardian F3c: a section count is stated only when the knowledge leg is wired to use it.
            knowledgeSections = g?.takeIf { it.knowledgeLeg != null }?.knowledgeSectionCount,
        )
    }

    /**
     * Guardian F1/N1: something only the conversation surface lets the driver ACT on is standing —
     * a pending confirmation (typed or spoken), a turn failure to dismiss, or a recoverable memory or
     * vehicle-bind error (Reconnect / reset). Sticky, non-actionable facts (a past write failure, an
     * unrecoverable read error) do NOT pin the cockpit: they stay stated on the conversation surface,
     * and pinning on them made the other destinations unreachable for the rest of the session.
     */
    private fun needsAttention(): Boolean {
        val state = screenState
        return state?.confirmation != null || turnFailure != null || state?.memoryError?.recoverable == true
    }

    /** Plan Phase 6: the System destination's controls — the existing memory card and language toggle. */
    @androidx.compose.runtime.Composable
    private fun SystemControls() {
        val state = screenState
        // Port-ladder rung 2 (ADR-064): the §20 controls stay unavailable while restrictive.
        // ADR-136: gated on the bench-aware gate mode, like every other shell control.
        if (com.aurocopilot.ui.drivingSurfaceLockFor(uiGateMode(drivingMode, BENCH_MODE_ACTIVE)).memoryControl) {
            MemoryControlSection(
                scopes = state?.memoryPersistence ?: emptyList(),
                storedTurns = state?.storedTurns ?: 0,
                writeFailure = state?.memoryWriteFailure,
                onToggle = { store, allowed -> setPersistence(store, allowed) },
                onClear = { clearConversation() },
            )
        }
        // Guardian F5: the same spoken description the Copilot surface's toggle carries.
        val languageDescription = labelText(LabelSpec(R.string.shell_a11y_language_toggle))
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Button(
                onClick = { toggleChromeLanguage() },
                modifier = androidx.compose.ui.Modifier
                    .heightIn(min = 76.dp)
                    .semantics { contentDescription = languageDescription },
            ) {
                androidx.compose.material3.Text(
                    labelText(
                        if (chromeLanguage == ChromeLanguage.EN) LabelSpec(R.string.shell_language_switch_to_ur)
                        else LabelSpec(R.string.shell_language_switch_to_en),
                    ),
                )
            }
            // ADR-105: Voice (default) / Text. The choice is a preference; the mic and typing both stay.
            androidx.compose.material3.Button(
                onClick = { toggleConversationMode() },
                modifier = androidx.compose.ui.Modifier.heightIn(min = 76.dp).testTag(CONVERSATION_MODE_TEST_TAG),
            ) {
                androidx.compose.material3.Text(labelText(conversationModeSwitchLabel(conversationMode)))
            }
            androidx.compose.material3.Text(
                labelText(conversationModeLabel(conversationMode)),
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            )
        }
    }

    /** Plan Phase 1: a field stored in the retained [ShellSession] (see [RetainedProperty]). */
    private fun <T> retained(field: kotlin.reflect.KMutableProperty1<ShellSession, T>) =
        RetainedProperty({ shell }, field)

    /**
     * One turn through the production chain; result mapped into the L1 screen state.
     *
     * `internal` for the rung-27 device proofs: the §13.2 press proof drives THIS entry (the one
     * the Send control calls) rather than synthesizing a turn out-of-band — the rung-22
     * discipline "no test presses a button", kept by driving the entry the button calls.
     */
    internal fun submitUtterance(text: String) {
        // A3 startup-closure: on a degraded bind there is no pipeline to run — the press is
        // STATED as the connection failure it is, never a silent dead control. Plan Phase 1: a
        // bind still in flight is not a failure — the press runs when it lands.
        val g = graph ?: run {
            if (awaitBindThen { submitUtterance(text) }) return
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
                visibleTurns += ShellTurn(
                    text,
                    outcome.response,
                    outcome.knowledge?.sources.orEmpty().map { it.title },
                    generated = outcome.knowledge?.generated == true,
                )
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
            if (awaitBindThen { beginPushToTalk() }) return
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
                applyVoiceOutcome(outcome)
                pushToTalkStatusLabel = pushToTalkStatusLabel(outcome)
                refreshAfterSpokenTurn(outcome)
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

    /**
     * ADR-105: the hands-free conversation — the default VOICE mode's Mic press.
     *
     * Each step is the SAME push-to-talk turn as a single press (capture, recognition, the one turn
     * chain, verification, the spoken reply); the loop only decides whether to listen again
     * ([com.aurocopilot.ui.HandsFreeConversation], pure and JVM-tested) and waits for the reply to
     * finish playing before it reopens the microphone, so the car never hears its own voice. It
     * ends on Stop, silence, a failure, a goodbye or the turn bound, and states which. It runs in
     * the retained session scope and stops when the screen leaves the foreground ([onStop]).
     */
    internal fun startHandsFreeConversation() {
        val g = graph ?: run {
            if (awaitBindThen { startHandsFreeConversation() }) return
            turnFailure = UiTurnFailure(cause = VEHICLE_NOT_BOUND_CAUSE)
            refreshScreen(lastResult = null)
            return
        }
        if (handsFreePhase != null) return
        handsFreeStopRequested = false
        handsFreePhase = com.aurocopilot.ui.HandsFreePhase.LISTENING
        pushToTalkStatusLabel = null
        val controller = g.pushToTalkController()
        uiScope.launch {
            var turns = 0
            var stop: com.aurocopilot.ui.HandsFreeStop? = null
            var failureLine: LabelSpec? = null
            try {
                while (stop == null) {
                    handsFreePhase = com.aurocopilot.ui.HandsFreePhase.LISTENING
                    turnPhase = UiTurnPhase.IN_FLIGHT
                    partialTokenCount = 0
                    pushToTalkPressHeld = true
                    val outcome = try {
                        withContext(Dispatchers.Default) { controller.beginPushToTalk() }
                    } finally {
                        pushToTalkPressHeld = false
                    }
                    turns++
                    applyVoiceOutcome(outcome)
                    // Before the phase settles, so the previous command's result never shows again in between.
                    refreshAfterSpokenTurn(outcome)
                    turnPhase = UiTurnPhase.IDLE
                    failureLine = pushToTalkStatusLabel(outcome)
                    stop = com.aurocopilot.ui.HandsFreeConversation.afterTurn(outcome, turns, handsFreeStopRequested)
                    if (outcome.reply != null) {
                        handsFreePhase = com.aurocopilot.ui.HandsFreePhase.SPEAKING
                        withContext(Dispatchers.Default) { controller.awaitReplySpoken() }
                    }
                    if (stop == null && handsFreeStopRequested) stop = com.aurocopilot.ui.HandsFreeStop.DRIVER_STOPPED
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                turnFailure = UiTurnFailure(cause = e.javaClass.simpleName)
                shell.lastResult = null
                stop = com.aurocopilot.ui.HandsFreeStop.FAILURE
            } finally {
                pushToTalkPressHeld = false
                handsFreePhase = null
                handsFreeStopRequested = false
                turnPhase = UiTurnPhase.IDLE
                pushToTalkStatusLabel = stop?.let { handsFreeStopLabel(it, failureLine) }
                refreshScreen(shell.lastResult)
            }
        }
    }

    /**
     * ADR-105: Stop. Releasing the capture window ends a capture in progress at once (what was
     * said so far is still that turn's request, as a released push-to-talk press always was); the
     * loop then stops after the current step.
     */
    internal fun stopHandsFreeConversation() {
        handsFreeStopRequested = true
        pushToTalkPressHeld = false
        // ADR-114 (V6): a reply that is playing is cut now (the barge-in cut), not played out.
        val g = graph ?: return
        uiScope.launch { withContext(Dispatchers.Default) { g.pushToTalkController().stopReply() } }
    }

    /** ADR-105: leaving the foreground ends a conversation: no microphone runs behind another app. */
    override fun onStart() {
        super.onStart()
        // ACR-D3: resumes the motion listeners stopped in onStop (a no-op before the first bind).
        graph?.motion?.start()
        // ADR-150: the wake word listens only while the app is in front.
        startWakeWordSupervisor()
    }

    override fun onStop() {
        super.onStop()
        // ADR-150: leaving the foreground stops the wake word with the rest of the microphone (the ADR-105 rule).
        stopWakeWordSupervisor()
        if (handsFreePhase != null && !isChangingConfigurations) stopHandsFreeConversation()
        // ACR-D3 (guardian): the device's motion and GPS listeners stop while the app is not in front
        // (data minimisation — the ADR-105 microphone precedent); they start again on the next start.
        if (!isChangingConfigurations) graph?.motion?.stop()
        // ACR-D1: the minute being collected is written before the app leaves the foreground.
        graph?.drivingDataArchive?.let { archive ->
            uiScope.launch(com.aurocopilot.ui.analytics.StoreDispatcher) { runCatching { archive.flush() } }
        }
    }

    // ---- ADR-150: the offline wake word ("Hey Copilot") ------------------------------------------------------------

    private val wakePreferences by lazy { getSharedPreferences(WAKE_WORD_PREFERENCES, MODE_PRIVATE) }
    private var wakeWordEnabled by mutableStateOf(false)
    private var wakeWordMissing by mutableStateOf<String?>(null)
    private var wakeWordFailure by mutableStateOf<String?>(null)
    private var wakeWordJustWoke by mutableStateOf(false)
    @Volatile private var wakeWordForeground = false
    /** True while the wake loop holds the microphone; a press waits for it to let go (guardian F1). */
    @Volatile private var wakeLoopRunning = false
    /** True from a mic press until that press's own capture has started: the wake loop must not reopen in between. */
    @Volatile private var wakeWordHeld = false
    private var wakeWordJob: Job? = null
    private var wakeWordListener: com.aurocopilot.app.engine.WakeWordService? = null
    /** Guards [wakeWordListener] between the loading thread and [stopWakeWordSupervisor] (guardian re-audit F5). */
    private val wakeWordEngineLock = Any()

    /** The card's content, or null when this build carries no wake-word engine (the card is then not shown). */
    private fun shellWakeWord(): ShellWakeWord? = if (!WakeWordEngines.AVAILABLE) null else ShellWakeWord(
        enabled = wakeWordEnabled,
        status = wakeWordStatus(
            enabled = wakeWordEnabled,
            micGranted = micPermission == MicPermissionState.GRANTED,
            missing = wakeWordMissing,
            failure = wakeWordFailure,
            busy = !wakeWordShellIdle(),
            justWoke = wakeWordJustWoke,
        ),
    )

    private fun onToggleWakeWord(enabled: Boolean) {
        wakeWordEnabled = enabled
        wakePreferences.edit().putBoolean(WAKE_WORD_ENABLED_KEY, enabled).apply()
        wakeWordFailure = null
        wakeWordMissing = null
        if (enabled) startWakeWordSupervisor() else stopWakeWordSupervisor()
    }

    /** Idle = no turn, no hands-free conversation, no pending confirmation, no mic press: only then may it listen. */
    private fun wakeWordShellIdle(): Boolean =
        !wakeWordHeld && turnPhase != com.aurocopilot.ui.UiTurnPhase.IN_FLIGHT && handsFreePhase == null && pending == null &&
            !pushToTalkPressHeld

    /**
     * ADR-150 (guardian F1): a press while the wake loop holds the microphone first lets it go, then captures. The loop
     * sees [wakeWordHeld] on its next chunk (at most about 100 ms) and releases the recorder.
     */
    private fun startMicInteractionAfterWakeLoop() {
        if (!wakeLoopRunning) {
            startMicInteraction()
            return
        }
        wakeWordHeld = true
        uiScope.launch {
            try {
                while (wakeLoopRunning) kotlinx.coroutines.delay(WAKE_WORD_HANDOVER_POLL_MS)
                startMicInteraction()
            } finally {
                wakeWordHeld = false
            }
        }
    }

    private fun startWakeWordSupervisor() {
        if (!WakeWordEngines.AVAILABLE) return
        wakeWordEnabled = wakePreferences.getBoolean(WAKE_WORD_ENABLED_KEY, false)
        wakeWordForeground = true
        if (!wakeWordEnabled || wakeWordJob?.isActive == true) return
        wakeWordJob = uiScope.launch {
            while (wakeWordForeground && wakeWordEnabled) {
                // Guardian F3: where this build cannot hear the driver at all, the wake word must not open the microphone.
                if (voiceInputUnavailable(VEHICLE_SOURCE, ASR_BINDING, android.os.Build.VERSION.SDK_INT)) {
                    wakeWordFailure = WAKE_WORD_VOICE_UNAVAILABLE
                    return@launch
                }
                if (micPermission != MicPermissionState.GRANTED || !wakeWordShellIdle()) {
                    kotlinx.coroutines.delay(WAKE_WORD_POLL_MS)
                    continue
                }
                wakeWordJustWoke = false
                // Guardian F5 (re-audit): the engine is kept or closed INSIDE the uncancellable block, under the lock the
                // stop path takes, so a stop during loading can never lose a loaded engine.
                val listener = wakeWordListener ?: run {
                    val missing = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        when (val made = WakeWordEngines.create(filesDir.toPath().resolve(MODEL_DIRECTORY_NAME))) {
                            is WakeEngineResult.Missing -> made.what
                            is WakeEngineResult.Ready -> {
                                synchronized(wakeWordEngineLock) {
                                    if (wakeWordForeground && wakeWordEnabled) {
                                        wakeWordListener = com.aurocopilot.app.engine.WakeWordService(made.engine)
                                    } else {
                                        runCatching { made.engine.close() }
                                    }
                                }
                                null
                            }
                        }
                    }
                    if (missing != null) wakeWordMissing = missing
                    wakeWordListener ?: return@launch
                }
                wakeLoopRunning = true
                val outcome = try {
                    withContext(Dispatchers.IO) {
                        listener.run(
                            keepListening = { wakeWordForeground && wakeWordEnabled },
                            canListen = { wakeWordShellIdle() },
                        )
                    }
                } finally {
                    wakeLoopRunning = false
                }
                when (outcome) {
                    com.aurocopilot.app.engine.WakeWordLoop.Outcome.WOKE -> {
                        // The same path as a press of the mic: the voice turn, its confirmation and its checks are unchanged.
                        // Guardian F3: the driver may have pressed the mic in the same instant; then that press wins.
                        if (wakeWordShellIdle()) {
                            wakeWordJustWoke = true
                            startMicInteraction()
                        }
                        kotlinx.coroutines.delay(WAKE_WORD_POLL_MS)
                    }
                    com.aurocopilot.app.engine.WakeWordLoop.Outcome.STOPPED -> Unit
                    is com.aurocopilot.app.engine.WakeWordLoop.Outcome.Failed -> { wakeWordFailure = outcome.reason; return@launch }
                }
            }
        }
    }

    private fun stopWakeWordSupervisor() {
        wakeWordForeground = false
        wakeWordJustWoke = false
        val job = wakeWordJob ?: return
        wakeWordJob = null
        job.cancel()
        // The native engine is closed only after the microphone loop has returned (it stops within one 100 ms read once
        // keepListening is false): closing it while that thread still feeds it would free memory in use.
        // A load still running sees wakeWordForeground false under the lock and closes its own engine.
        val listener = synchronized(wakeWordEngineLock) { wakeWordListener.also { wakeWordListener = null } } ?: return
        uiScope.launch { job.join(); withContext(Dispatchers.IO) { runCatching { listener.close() } } }
    }

    private fun refreshAfterSpokenTurn(outcome: com.aurocopilot.ui.UiPushToTalkOutcome) =
        refreshScreen(resultAfterSpokenTurn(outcome, shell.lastResult))

    /** One spoken turn's outcome into the visible conversation and the §13.2 prompt (shared by both modes). */
    private fun applyVoiceOutcome(outcome: com.aurocopilot.ui.UiPushToTalkOutcome) {
                outcome.reply?.let { reply ->
                    visibleTurns += ShellTurn(outcome.utteranceText ?: "(spoken)", reply, outcome.sources)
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
    }

    /** §20 grant/revoke for one scope. Takes effect on the NEXT write — the gate is live. */
    private fun setPersistence(store: MemoryStoreId, allowed: Boolean) {
        memoryPersistence.setAllowed(store, allowed)
        refreshScreen(shell.lastResult) // a memory switch is not a command
    }

    /**
     * §20 "clear" for the conversation scope. Deletion is never gated by consent, so this
     * works in every state — including with persistence revoked, which is exactly when a
     * driver is most likely to want it.
     */
    private fun clearConversation() {
        graph?.conversationStore?.clear()
        refreshScreen(shell.lastResult)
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
            if (awaitBindThen { answerConfirmation(answer) }) return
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
                    visibleTurns += ShellTurn(answer, outcome.reply)
                    voicePendingToolName = null
                    voicePendingArgumentsSummary = null
                    voicePendingLanguage = null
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
            return
        }
        uiScope.launch {
            turnPhase = UiTurnPhase.IN_FLIGHT
            partialTokenCount = 0
            try {
                val outcome = withContext(Dispatchers.Default) {
                    g.textTurns.processConfirmation(s, answer, awaiting, pendingLanguage)
                }
                visibleTurns += ShellTurn(answer, outcome.response, outcome.knowledge?.sources.orEmpty().map { it.title })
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
                // Plan I-12: a stored register this build does not know is SKIPPED, never coerced
                // to English (spec §0: closed enums reject, never default) — rendering an Urdu reply
                // left-to-right in the English style would misstate what was said.
                val language = runCatching { Language.valueOf(reply.language) }.getOrNull()
                if (language == null) {
                    i += 2
                    continue
                }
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
            visibleTurns.addAll(pairs.map { (utterance, response) -> ShellTurn(utterance, response) })
        }
    }

    /** Re-maps the L1 state from the visible turns + the live §20 control surface. */
    private fun refreshScreen(lastResult: CommandResult?) {
        shell.lastResult = lastResult
        shell.systemStatus = systemStatus()
        // A3: a degraded bind still renders — with the stated bind failure. The graph-backed
        // facts (§20 counts, recorder failures) do not exist without a graph, so they fall to
        // the mapper's own defaults; a successful rebind re-renders them from the real rung.
        val g = graph
        screenState = mapper.map(
            turns = visibleTurns.map { it.utterance to it.response },
            // Plan Phase 6: each knowledge answer's cited sections, index-aligned with the turns.
            sources = visibleTurns.map { it.sources },
            // ADR-104: which replies the on-device model wrote (the surface says so beside the citation).
            generated = visibleTurns.map { it.generated },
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
        // The files this device has saved. Renaming one abandons what was saved under the old name.
        const val TRIPS_FILE_NAME = "analytics_trips.json"
        const val MAINTENANCE_FILE_NAME = "maintenance.json"
        const val DASHBOARD_PINS_FILE_NAME = "dashboard_pins.json"
        const val DRIVERS_FILE_NAME = "drivers.json"
        const val ACTIVITY_FILE_NAME = "activity.json"
        const val VEHICLE_PROFILE_FILE_NAME = "vehicle_profile.json"
        const val MOTION_SETTINGS_FILE_NAME = "motion_settings.json"
        const val RETENTION_FILE_NAME = "retention.json"
        /** Plan I-13: the crash surface is installed once per process. */
        @Volatile
        var crashSurfaceInstalled: Boolean = false

        /**
         * Plan Phase 1: the whole graph construction, run on Default. A COMPANION function on
         * purpose: it cannot reach the Activity, so nothing the graph keeps — its callbacks, its
         * contexts — can hold a screen the retained session outlives. Callbacks close over
         * [session]; contexts are the application's.
         *
         * Behaviour is the pre-Phase-1 bind, moved: the bounded CarService handshake (A3), the
         * shipped OKF corpus read once for both attempts (ADR-065 D7), the durable-store attempt
         * with Keystore custody (ADR-040), the in-memory fallback, and the degraded result.
         */
        fun constructGraph(app: android.content.Context, session: ShellSession): ShellBindResult {
            val directory = app.filesDir.resolve(MEMORY_DIRECTORY_NAME).toPath()
            // Plan Phase 5 (J-2): a SIMULATED build binds the deterministic drive simulator and
            // DECLARES that origin to the graph; a PLATFORM build binds CarService.
            val simulator = simulatorFor(VEHICLE_SOURCE, BuildConfig.SIM_SCENARIO)
            // ADR-100 (ACR-H1): a head-unit build reads the car through the paired OBD-II adapter,
            // behind ACR-O1's command policy, gated by BLUETOOTH_CONNECT (the legacy BLUETOOTH below Android 12,
            // ACR-H5). It never touches android.car.
            val obdLive = if (VEHICLE_SOURCE == VehicleDataOrigin.OBD_ADAPTER) {
                com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter(
                    opener = {
                        ObdAdapterPrefs(app).read()?.let { PolicedObdLink(BluetoothObdTransport.open(app, it.address)) }
                    },
                    permissions = HeadUnitPermissionState { hasBluetoothConnect(app) },
                    linkProtection = bluetoothProtectionFor(android.os.Build.VERSION.SDK_INT),
                )
            } else {
                null
            }
            // ADR-135 (ACR-H3): an INFO_ONLY build has no vehicle at all. It binds the vehicle-less
            // adapter and never reaches CarService, android.car, Bluetooth or the simulator.
            val infoOnly = infoOnlyAdapterFor(VEHICLE_SOURCE)
            // ADR-095: car permissions gate CAR data. The simulated vehicle is not the car and needs
            // none, so a SIMULATED build states that explicitly instead of relying on the old
            // "unknown means granted" default that no longer exists.
            val permissions: com.aurocopilot.domain.PermissionState =
                when {
                    simulator != null -> com.aurocopilot.app.GrantAllPermissions
                    obdLive != null -> HeadUnitPermissionState { hasBluetoothConnect(app) }
                    // ADR-135: no vehicle, no grants — the second wall behind the empty capability set.
                    infoOnly != null -> com.aurocopilot.app.DenyAllPermissions
                    else -> PlatformShellPermissionState(app)
                }
            val adapter = simulator ?: obdLive ?: infoOnly ?: aaosVehicleAdapterFromContext(app, permissions)
            // A3: wait out the cold-boot window BEFORE the first construction attempt — bounded,
            // and on a background thread now, so the sleep blocks nothing the driver sees.
            for (attempt in 1..(if (simulator != null || obdLive != null || infoOnly != null) 0 else CONNECTION_RETRY_COUNT)) {
                try {
                    adapter.getCapabilities()
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (attempt == CONNECTION_RETRY_COUNT) {
                        (adapter as? AutoCloseable)?.close()
                        return ShellBindResult(
                            graph = null,
                            memoryError = UiMemoryError(cause = VEHICLE_BIND_FAILURE_CAUSE, recoverable = true),
                            simulator = null,
                        )
                    }
                    Thread.sleep(CONNECTION_RETRY_DELAY_MS)
                }
            }
            // P7 (ADR-052): platform TTS + the device-capable SLM transport, from the build seam.
            val ttsFactory = TextToSpeechEngineFactory(app)
            // Rung 29 (ADR-065, D7 as amended): read ONCE, before either attempt, so the memory
            // fallback is a fallback for the durable STORE only. ADR-065 D9's owed item — the
            // asset is ~39 KB — is discharged by construction: [constructGraph] is a COMPANION
            // function that cannot reach the Activity, and its caller statement runs on
            // Dispatchers.Default (Plan Phase 1), so this read never touches the main thread.
            // KEYNOTE: no scope is available here and none is required — an async wrapper that
            // referenced an Activity scope would deadlock the guarantee this function exists for
            // (the graph must not hold a screen the retained session outlives).
            val knowledgeBundle = app.assets.open(KNOWLEDGE_BUNDLE_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val tripFile = java.nio.file.Paths.get(app.filesDir.absolutePath, TRIPS_FILE_NAME)
            // ADR-092: the activity log is sealed under a Keystore-wrapped key in its own directory,
            // resolved ONCE before either attempt so a Keystore refusal costs the activity log only —
            // never the bind, and never a plaintext log (stated on the Activity surface).
            val activityKey = try {
                AndroidKeystoreKeySource(app.filesDir.toPath().resolve(ACTIVITY_CUSTODY_DIRECTORY))
            } catch (e: Exception) {
                null
            }
            session.activityCustodyUnavailable = activityKey == null
            // ACR-D3 (ADR-120): the device's motion sensors; GPS only while the driver's setting says so.
            // The holder (not the Activity) carries the settings: the source lives as long as the graph.
            val motionSettingsRef = java.util.concurrent.atomic.AtomicReference<com.aurocopilot.domain.analytics.MotionSettingsBook?>(null)
            val motionSource = AndroidMotionSensorSource(app) { motionSettingsRef.get()?.settings?.value?.gpsForSpeed == true }
            fun build(durable: Boolean) = AuroCopilotGraph(
                adapter = adapter,
                permissions = permissions,
                modelScript = DemoSlmScripts.standard(),
                okfBundleJson = knowledgeBundle,
                memoryDirectory = if (durable) directory else null,
                memoryPersistence = session.memoryPersistence,
                // Rung 27 (ADR-040 D2/D3): key material wrapped under a non-exportable
                // AndroidKeyStore key; a Keystore refusal throws into the stated fallback.
                atRestKeySourceOverride = if (durable) AndroidKeystoreKeySource(directory) else null,
                // Rung 27 (ADR-045 D4): the capture window the mic press drives.
                pushToTalkHeld = { session.pushToTalkPressHeld },
                // ADR-105: the capture stopped listening — a running conversation is now "thinking".
                captureEnded = {
                    if (session.handsFreePhase == com.aurocopilot.ui.HandsFreePhase.LISTENING) {
                        session.handsFreePhase = com.aurocopilot.ui.HandsFreePhase.THINKING
                    }
                },
                // P4 (ADR-051): the decode-progress mirror — ticks the in-flight counter only.
                // Kept in the fallback too (plan I-14: the old fallback silently dropped it).
                decodeProgress = { _, partial ->
                    if (!partial.isFinal) session.partialTokenCount = partial.index + 1
                },
                platformTtsFactory = ttsFactory,
                platformTtsWorkDirectory = app.cacheDir.resolve("tts").toPath(),
                slmBinding = SLM_BINDING,
                slmBaseUrl = SLM_BASE_URL,
                // ADR-129: tool retrieval and the deterministic critic. Grammar narrowing stays off until the
                // eval has measured it on the real model (ADR-033: a narrowing is verified, not assumed). No
                // calibration: the bound model has never been measured for one, so its confidence stays ignored.
                toolRouting = com.aurocopilot.agent.routing.ToolRoutingConfig(narrowGrammar = false),
                // Plan Phase 2: where the side-loaded model lives (`adb push` target, see
                // tools/eval/README.md); only the IN_PROCESS_GGUF binding reads it.
                slmModelDirectory = app.filesDir.toPath().resolve(MODEL_DIRECTORY_NAME),
                slmModelFile = BuildConfig.SLM_MODEL_FILE,
                asrModelFile = BuildConfig.ASR_MODEL_FILE,
                // ADR-134: a model that does not fit is refused, with the status saying so, so it cannot cost the
                // app. Closed commands and state questions need no model.
                modelMemoryProbe = {
                    val info = android.app.ActivityManager.MemoryInfo()
                    app.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(info)
                    com.aurocopilot.app.engine.DeviceMemory(info.availMem, info.threshold)
                },
                asrBinding = ASR_BINDING,
                asrServerBaseUrl = ASR_BASE_URL,
                // ACR-V1 (ADR-086): the on-device recognizer and the language the driver SPEAKS,
                // read per utterance from the persisted chrome choice (no Activity reference).
                platformAsrFactory = AndroidSpeechRecognitionEngine.Factory(app),
                asrLanguage = {
                    if (SharedPreferencesChromeLanguageStore(app).read() == ChromeLanguage.UR) {
                        com.aurocopilot.domain.Language.UR_SCRIPT
                    } else {
                        com.aurocopilot.domain.Language.EN
                    }
                },
                // The analytics pipeline + dashboard; the metrics that appear are exactly the
                // capabilities the bound adapter discovers. A SIMULATED graph keeps its own trip
                // file (AuroCopilotGraph enforces that).
                enableAnalytics = true,
                analyticsTripHistoryFile = tripFile,
                dataOrigin = VEHICLE_SOURCE,
                maintenanceFile = java.nio.file.Paths.get(app.filesDir.absolutePath, MAINTENANCE_FILE_NAME),
                dashboardPreferencesFile = java.nio.file.Paths.get(app.filesDir.absolutePath, DASHBOARD_PINS_FILE_NAME),
                // ADR-089: on-device only — the roster, the activity log, the retention choices.
                driverRosterFile = java.nio.file.Paths.get(app.filesDir.absolutePath, DRIVERS_FILE_NAME),
                activityLogFile = activityKey?.let { java.nio.file.Paths.get(app.filesDir.absolutePath, ACTIVITY_FILE_NAME) },
                activityKeySource = activityKey,
                // ACR-D4 (ADR-128): no secure custody, no file: the card says so instead.
                vehicleProfileFile = activityKey?.let { java.nio.file.Paths.get(app.filesDir.absolutePath, VEHICLE_PROFILE_FILE_NAME) },
                // ACR-D1 (ADR-118): the trips are sealed under the activity log's Keystore custody. A
                // Keystore refusal leaves the pure-JVM file key beside the trips (stated in ADR-118),
                // never a plaintext file.
                tripKeySource = activityKey,
                // ACR-D1: the opt-in driving-data archive; its key is Keystore-wrapped in its OWN
                // custody directory inside the archive, so erasing the archive erases the key.
                drivingDataDirectory = java.nio.file.Paths.get(app.filesDir.absolutePath, DRIVING_DATA_DIRECTORY),
                drivingDataKeySource = { custody -> AndroidKeystoreKeySource(custody) },
                motionSource = motionSource,
                motionSettingsFile = java.nio.file.Paths.get(app.filesDir.absolutePath, MOTION_SETTINGS_FILE_NAME),
                retentionPolicyFile = java.nio.file.Paths.get(app.filesDir.absolutePath, RETENTION_FILE_NAME),
                // ACR-O1 (ADR-091): a PLATFORM build may read stored codes through the paired adapter the
                // driver chose; a SIMULATED build keeps its labelled demo codes. Null from the factory = none chosen.
                obdAdapters = if (VEHICLE_SOURCE == VehicleDataOrigin.PLATFORM) {
                    com.aurocopilot.domain.analytics.ObdTransportFactory {
                        ObdAdapterPrefs(app).read()?.let { BluetoothObdTransport.open(app, it.address) }
                    }
                } else {
                    null
                },
            )
            var memoryError: UiMemoryError? = null
            val graph = try {
                build(durable = true).also { motionSettingsRef.set(it.motionSettings) }
            } catch (e: Exception) {
                // A3: the memory fallback shares the adapter; a fallback that fails too DEGRADES
                // (null graph, stated failure, RECONNECT offered) instead of killing the process.
                memoryError = UiMemoryError(cause = e.javaClass.simpleName, recoverable = true)
                try {
                    build(durable = false).also { motionSettingsRef.set(it.motionSettings) }
                } catch (e: Exception) {
                    memoryError = UiMemoryError(cause = VEHICLE_BIND_FAILURE_CAUSE, recoverable = true)
                    null
                }
            }
            if (graph == null) (adapter as? AutoCloseable)?.close()
            return ShellBindResult(
                graph = graph,
                memoryError = memoryError,
                simulator = if (graph != null) simulator else null,
                obdLive = if (graph != null) obdLive else null,
            )
        }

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

        /** Plan Phase 2: the side-loaded model's directory under the app's private files area. */
        const val MODEL_DIRECTORY_NAME = "models"

        /** ADR-150: the wake-word switch, remembered on this device; off until the driver turns it on. */
        const val WAKE_WORD_PREFERENCES = "wake_word"
        const val WAKE_WORD_ENABLED_KEY = "enabled"
        const val WAKE_WORD_POLL_MS = 500L
        const val WAKE_WORD_HANDOVER_POLL_MS = 20L

        /**
         * ADR-092: where the activity log's wrapped key lives — its own directory, so it can never
         * collide with the durable memory's wrapped key (same blob name) in [MEMORY_DIRECTORY_NAME].
         */
        const val ACTIVITY_CUSTODY_DIRECTORY = "activity-custody"

        /** ACR-D1 (ADR-118): the driving-data archive (chunks + its own key custody). */
        const val DRIVING_DATA_DIRECTORY = "driving-data"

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
         * ADR-089: how often the retention sweep runs while the app is open (it also runs at
         * every bind). Periods are whole days, so a few hours late is never days late.
         */
        const val RETENTION_SWEEP_INTERVAL_MS = 6L * 60 * 60 * 1000

        /**
         * ACR-O1 (ADR-091): a PLATFORM build has an OBD-II adapter path for stored codes, and (ADR-100) a
         * head-unit build's whole vehicle IS that adapter. SIMULATED keeps its demo codes.
         */
        val OBD_PATH: Boolean get() = VEHICLE_SOURCE == VehicleDataOrigin.PLATFORM || VEHICLE_SOURCE == VehicleDataOrigin.OBD_ADAPTER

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
         * ADR-136 (ACR-H4): INFO_ONLY bench test mode — true only when the build opted in, the build is
         * DEBUG, and the origin is INFO_ONLY. Read by the shell's UI gates ONLY: it never reaches the graph,
         * the adapter, the analytics state, policy or execution. Declared after [VEHICLE_SOURCE] on purpose
         * (companion initialisation order).
         */
        val BENCH_MODE_ACTIVE: Boolean = benchModeActive(BuildConfig.BENCH_MODE, BuildConfig.DEBUG, VEHICLE_SOURCE)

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
        // ACR-O1: also the return path from the car's Bluetooth settings (pairing an adapter).
        refreshObdState()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_MIC_REQUESTED, hasRequestedMicPermission)
    }

    // Plan Phase 1: no onDestroy teardown. A recreation must keep the graph, its collectors and
    // any in-flight turn; a screen finishing for good clears its ShellSession, whose onCleared
    // cancels the scope and closes the graph (CarService included, plan I-07).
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
 * ADR-092 (ACR-D): the same record for any other runtime permission's gate — first used by
 * BLUETOOTH_CONNECT. See [AuroCopilotActivity.installBluetoothTestSeam].
 */
internal class PermissionActionRecorder {
    var requestLaunches: Int = 0
    var settingsLaunches: Int = 0
}

/**
 * On-device permission truth. P1 (ADR-048) split the two permission questions apart; P7
 * (ADR-052) makes the CAR-CAPABILITY half derive from the PLATFORM instead of assuming; ADR-095
 * makes that derivation actually happen:
 *
 *  - a capability's grant is the platform's grant of ITS permission (the catalog's
 *    `readPermission`), via `checkPermission` — for a DANGEROUS permission the runtime grant, for
 *    a NORMAL one whether the install holds it (held iff the manifest declares it, spec §4 as
 *    amended by ADR-095);
 *  - a capability the catalog does not bind has no permission to derive from: UNKNOWN (null);
 *  - ADR-132 (ACR-G1): a SIGNATURE_PRIVILEGED capability answers the same way. Android grants such a
 *    permission only to a platform-signed or allowlisted install, so holding it is the answer. This
 *    reads the platform's decision and cannot grant anything: a stock install still answers false.
 *
 * CarService remains the real enforcement point for every property call (defense in depth);
 * what changed is that the chain's OWN gate no longer asserts a grant the package may not
 * hold — a denial now surfaces as policy DENIED with a REASON instead of an access error from
 * CarService the driver cannot distinguish from a broken car.
 */
internal class PlatformShellPermissionState(
    private val holds: (permission: String) -> Boolean,
    private val permissionOf: (capabilityId: String) -> String? =
        com.aurocopilot.vehicleintegration.aaos.AaosCapabilityCatalog.DEFAULT::readPermissionOf,
) : PermissionState {

    constructor(context: android.content.Context) : this(holds = { permission ->
        context.checkPermission(permission, android.os.Process.myPid(), android.os.Process.myUid()) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    })

    /**
     * ADR-095: the grant of the PLATFORM permission that governs [capabilityId] (from the catalog's
     * `readPermission`). Before ADR-095 this was looked up by capability id in a table keyed by
     * permission strings, never matched, and answered "granted" for every capability. A capability
     * the catalog does not bind has no permission to derive from: unknown (fail-closed).
     */
    private fun holdsFor(capabilityId: String): Boolean? = permissionOf(capabilityId)?.let(holds)

    override fun granted(capabilityId: String): Boolean? = holdsFor(capabilityId)

    // ADR-132 (ACR-G1, reversing ADR-052 D4): the platform's own record of the grant. It says nothing
    // about HOW it was granted, and policy does not ask that.
    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = holdsFor(capabilityId)
}

/**
 * The build's simulator, or null for a PLATFORM build. A PLATFORM build never constructs the
 * simulator, whatever scenario it names — so a scenario can never stand in for real vehicle data
 * (release forces PLATFORM in build.gradle.kts). Pure, so the JVM tests pin it.
 */
internal fun simulatorFor(source: VehicleDataOrigin, scenarioName: String): ScriptedDriveVehicleAdapter? =
    if (source == VehicleDataOrigin.SIMULATED) {
        ScriptedDriveVehicleAdapter(scenario = com.aurocopilot.vehicleintegration.DriveScenario.valueOf(scenarioName))
    } else null

/**
 * ADR-135 (ACR-H3): the vehicle-less adapter for an INFO_ONLY build, or null for every other build. Only
 * INFO_ONLY constructs it, so no build with a vehicle can bind "no vehicle", and an INFO_ONLY build never
 * constructs the simulator (see [simulatorFor]). Pure, so the JVM tests pin it.
 */
internal fun infoOnlyAdapterFor(source: VehicleDataOrigin): com.aurocopilot.vehicleintegration.InfoOnlyVehicleAdapter? =
    if (source == VehicleDataOrigin.INFO_ONLY) com.aurocopilot.vehicleintegration.InfoOnlyVehicleAdapter() else null
