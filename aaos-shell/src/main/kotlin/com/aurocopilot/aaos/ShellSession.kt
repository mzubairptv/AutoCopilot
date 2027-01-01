package com.aurocopilot.aaos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.UxMode
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.ui.UiMemoryError
import com.aurocopilot.ui.UiScreenState
import com.aurocopilot.ui.UiTurnFailure
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.AnalyticsUiState
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty

/**
 * Plan Phase 1 (I-05/I-06): everything the shell must NOT lose when the Activity is recreated.
 *
 * Before this, the Activity owned the graph, the visible conversation, the §13.2 pending
 * confirmation and every turn coroutine, and `onDestroy` cancelled and nulled all of it — so an
 * AAOS day/night switch (`uiMode`, not in the manifest's `configChanges`), a locale change or a
 * font-scale change re-bound CarService, cancelled an in-flight turn, dropped a pending
 * confirmation the driver was about to answer, and (with conversation consent REVOKED, the
 * default) erased the visible conversation. A [ViewModel] outlives recreation and is cleared only
 * when the screen truly finishes; [onCleared] is where the graph is closed.
 *
 * What lives here is STATE and its scope, not policy: the Activity still owns permissions, the
 * chrome language and the platform launchers, and drives every entry. Nothing here may capture
 * the Activity — the graph's callbacks close over THIS object, which is exactly why they moved.
 *
 * Compose snapshot state is used for everything the surface renders, so a change made while the
 * Activity is being recreated is still rendered by the next one.
 */
internal class ShellSession : ViewModel() {

    /** The turn and collector scope. Main-dispatched; outlives the Activity, dies in [onCleared]. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** ADR-094: the newest OBD state request; only it may publish (written and read on Main). */
    var obdStateGeneration: Long = 0

    /** The in-flight graph construction, when one is running (entries wait on it). */
    var bindJob: Job? = null

    /** Bumped by every bind; a construction that lands under an older generation closes its graph. */
    var bindGeneration: Long = 0

    var graph: AuroCopilotGraph? = null
    var conversationSession: UUID? = null
    val visibleTurns = ArrayList<ShellTurn>()

    var screenState by mutableStateOf<UiScreenState?>(null)
    var drivingMode: UxMode by mutableStateOf(UxMode.UNKNOWN)
    var forcedDrivingMode: UxMode? = null
    var drivingObservation: Job? = null

    /** State, not a plain field: an async bind sets it AFTER the first composition. */
    var analyticsUiState: AnalyticsUiState? by mutableStateOf(null)

    /** Dashboard-features rung: the driver's maintenance schedule (null when the graph has no store). */
    var maintenance: com.aurocopilot.ui.analytics.MaintenanceController? by mutableStateOf(null)

    /** Favourites rung: the driver's pinned signals (null when the graph has no store). */
    var pins: com.aurocopilot.ui.analytics.PinnedSignalsController? by mutableStateOf(null)

    /** ACR-O1 (ADR-091): the OBD-II card's state (null on a build with no adapter path). */
    var obdState: com.aurocopilot.ui.analytics.ObdAdapterState? by mutableStateOf(null)

    /** ACR-O1: a stored-codes read is in flight (retained, so a recreation still shows it). */
    var obdReading: Boolean = false

    /** ACR-O1 (guardian): BLUETOOTH_CONNECT has been requested once (the ADR-048 permanent-denial test). */
    var bluetoothRequested: Boolean = false

    /** ADR-089: the roster, activity and retention books (null until the bind lands). */
    var profileBooks: ProfileBooks? by mutableStateOf(null)

    /**
     * ADR-092: the Keystore refused custody for the activity log's key, so this session keeps NO
     * activity log (never a plaintext one). Set by the bind before the graph is published.
     */
    @Volatile var activityCustodyUnavailable: Boolean = false

    /**
     * ADR-089: the driver (id + language) whose language the chrome last switched to. Retained, so
     * a recreation does not re-apply it over a manual toggle the driver made afterwards.
     */
    var lastAppliedDriver: String? = null
    var analyticsScopeJob: Job? = null

    /**
     * ADR-089 (guardian): the retention loop's job, RETAINED like [analyticsScopeJob] — as a plain
     * Activity field a recreation lost it, and the next rebind left the old graph's loop writing the
     * same activity file as the new one (a lost-update path on driver data).
     */
    var profilesJob: Job? = null
    var simulatorJob: Job? = null

    /** ADR-100: the head unit's OBD-II live-data loop, retained and replaced on every (re)bind like the simulator's. */
    var obdLiveJob: Job? = null

    var pushToTalkStatusLabel: LabelSpec? by mutableStateOf(null)
    var memoryExpanded: Boolean by mutableStateOf(false)
    /** Plan Phase 6: the cockpit destination; COPILOT (the device-proven surface) at launch. */
    var destination: ShellDestination by mutableStateOf(ShellDestination.COPILOT)
    /**
     * Guardian F3a: the System status as SNAPSHOT state, refreshed with every screen refresh and
     * at each bind's start and end — read from plain fields at composition time, a failed bind
     * could leave "connecting…" standing with no way to see it end.
     */
    var systemStatus: UiSystemStatus by mutableStateOf(
        UiSystemStatus(VehicleLink.CONNECTING, dataOrigin = null, model = null, knowledgeSections = null),
    )
    var analyticsExpanded: Boolean by mutableStateOf(false)

    /** Sprint 21 (ADR-037): every scope starts REVOKED; the driver's grants survive recreation. */
    val memoryPersistence = MemoryPersistenceSettings()

    /** ADR-166: the result now on screen. It stays until the next turn, so a redraw for another reason keeps it. */
    var lastResult: com.aurocopilot.tooling.CommandResult? = null

    var pending: PendingConfirmation? = null
    var pendingLanguage: Language? = null
    var voicePendingToolName: String? = null
    var voicePendingArgumentsSummary: String? = null
    var voicePendingLanguage: Language? = null

    var turnPhase by mutableStateOf(UiTurnPhase.IDLE)
    var partialTokenCount by mutableIntStateOf(0) // primitive-backed: ticks once per decoded token
    var turnFailure by mutableStateOf<UiTurnFailure?>(null)
    var memoryError: UiMemoryError? = null

    @Volatile
    var pushToTalkPressHeld: Boolean = false

    /** ADR-105: Voice (the default) or Text, read from the driver's stored choice at bind. */
    var conversationMode: com.aurocopilot.ui.ConversationMode by mutableStateOf(com.aurocopilot.ui.ConversationMode.DEFAULT)

    /**
     * ADR-105: where the running hands-free conversation is; null when none runs. Written from the
     * capture thread too (listening -> thinking), which snapshot state allows.
     */
    var handsFreePhase: com.aurocopilot.ui.HandsFreePhase? by mutableStateOf(null)

    /** ADR-105: the driver tapped Stop; read by the loop between steps. */
    @Volatile
    var handsFreeStopRequested: Boolean = false

    /** The screen is finishing for good: stop the turns, the collectors and the simulator, then
     *  release CarService (plan I-07) — the only place the graph is closed. */
    override fun onCleared() {
        scope.cancel()
        // Off the main thread (guardian, Phase 2 D3): closing the in-process model engine waits for
        // an inference in flight, which can be a whole decode — never a wait on the UI thread.
        graph?.let { closing -> Thread({ closing.close() }, "graph-close").start() }
        graph = null
        conversationSession = null
    }
}

/**
 * Plan Phase 1: an Activity property whose storage is a [ShellSession] field. The session is
 * resolved on every access (never captured at construction, when no ViewModelStore exists yet),
 * so the Activity's existing code reads and writes retained state without being rewritten.
 */
internal class RetainedProperty<T>(
    private val session: () -> ShellSession,
    private val field: KMutableProperty1<ShellSession, T>,
) : ReadWriteProperty<Any?, T> {
    override fun getValue(thisRef: Any?, property: KProperty<*>): T = field.get(session())
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = field.set(session(), value)
}

/**
 * Plan Phase 6: one visible exchange — utterance, reply, and the corpus sections the reply quoted
 * (empty for every non-knowledge reply). Kept together so a citation can never drift onto another
 * turn's reply.
 */
internal data class ShellTurn(
    val utterance: String,
    val response: TurnResponse,
    val sources: List<String> = emptyList(),
    /** ADR-104: the on-device model wrote the reply from [sources]. */
    val generated: Boolean = false,
)

/** What a background graph construction hands back to the main thread. */
internal data class ShellBindResult(
    val graph: AuroCopilotGraph?,
    val memoryError: UiMemoryError?,
    val simulator: com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter?,
    /** ADR-100: the head unit's OBD-II live adapter, whose loop the bind starts. */
    val obdLive: com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter? = null,
)

/**
 * Plan Phase 1 (guardian B2, second pass): runs a blocking construction on [context] to
 * completion and hands its result back ONLY to a caller that still wants it.
 *
 * `withContext` across a dispatcher switch has a prompt-cancellation guarantee: a caller cancelled
 * while the block ran never receives the result — it gets a `CancellationException` instead, and
 * the result is silently dropped. For a graph that holds an open CarService connection, "dropped"
 * is a leak. So the result is captured INSIDE the block and [close]d on the cancellation path, and
 * also when [isCurrent] says a newer bind superseded this one. Returns null in both cases.
 */
internal suspend fun <R : Any> constructUnlessSuperseded(
    context: kotlin.coroutines.CoroutineContext,
    build: () -> R,
    close: (R) -> Unit,
    isCurrent: () -> Boolean,
): R? {
    var built: R? = null
    try {
        val result = kotlinx.coroutines.withContext(context + kotlinx.coroutines.NonCancellable) {
            build().also { built = it }
        }
        if (!isCurrent()) {
            close(result)
            return null
        }
        return result
    } catch (e: kotlinx.coroutines.CancellationException) {
        built?.let(close)
        throw e
    }
}
