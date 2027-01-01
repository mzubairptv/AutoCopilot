package com.aurocopilot.aaos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.ShellTypography
import com.aurocopilot.aaos.ui.theme.TurnDirection
import com.aurocopilot.aaos.ui.theme.layoutDirectionFor
import com.aurocopilot.aaos.ui.theme.textDirectionFor
import com.aurocopilot.aaos.ui.theme.urduAdjustedLineHeight
import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiConfirmationPrompt
import com.aurocopilot.ui.UiMemoryError
import com.aurocopilot.ui.UiMemoryScope
import com.aurocopilot.ui.UiMemoryWriteFailure
import com.aurocopilot.ui.UiReply
import com.aurocopilot.ui.UiScreenState
import com.aurocopilot.ui.UiTurnFailure
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.UiPushToTalkOutcome
import com.aurocopilot.ui.analytics.AnalyticsDashboard
import com.aurocopilot.ui.analytics.AnalyticsUiState
import com.aurocopilot.ui.drivingSurfaceLockFor

/**
 * P3 (ADR-050): the conversation list's test tag.
 *
 * The layout regression guard asserts this list's rendered HEIGHT, and it must be able to do that
 * when the list is EMPTY — which is the launch state, and the state rung 27 measured at zero
 * height. Matching on text would make the guard unable to measure the very case it exists for.
 */
internal const val CONVERSATION_LIST_TEST_TAG = "conversation-list"

/**
 * P3 (ADR-050): the turn REPLY's test tag.
 *
 * The direction proof asserts a reply node's `layoutDirection`, and matching that node by its TEXT
 * ties the assertion to the reply's wording — which is a function of the outcome family, which is a
 * property of the image's CarService grants. A tag keeps the assertion about how text LAYS OUT,
 * which is what the rung is actually about.
 */
internal const val TURN_REPLY_TEST_TAG = "turn-reply"

/**
 * P3 (ADR-050): the turn UTTERANCE's test tag.
 *
 * Paired with [TURN_REPLY_TEST_TAG]: the utterance node is what a proof asserts when it needs to
 * know "this turn composed", and the reply node is what it asserts when it needs to know "how the
 * answer laid out". Matching either by text is unsafe on this surface — the `» ` prefix resource
 * loses its trailing space to the resource parser, and a substring like "yes" collides with prompt
 * prose. A tag names the node, not its current wording.
 */
internal const val TURN_UTTERANCE_TEST_TAG = "turn-utterance"

/**
 * A3 startup-closure: the `UiMemoryError.cause` value that marks a degraded VEHICLE bind —
 * a CarService handshake that failed inside the bounded retry window — rather than a
 * memory-store condition. The memory-error surface branches on it to state the vehicle
 * failure and offer the reconnect action instead of the memory-erase one; the graph stays
 * unbound and every turn entry no-ops until the rebind succeeds.
 */
internal const val VEHICLE_BIND_FAILURE_CAUSE = "VehicleBindFailed"

/** Tag on the reconnect control (the degraded-bind surface), for the device proofs. */
internal const val VEHICLE_RECONNECT_TEST_TAG = "vehicle-reconnect"

/** Plan Phase 6: the citation line under a knowledge answer. */
internal const val TURN_SOURCES_TEST_TAG = "turn-sources"

/** Plan Phase 5: the simulated-data chip, for the device proof that it renders on a SIMULATED build. */
internal const val SIMULATED_DATA_CHIP_TEST_TAG = "simulated-data-chip"

/** ADR-135: the INFO_ONLY chip's tag — its own, so a proof can tell it from the simulated chip. */
internal const val INFO_ONLY_CHIP_TEST_TAG = "info-only-chip"

/** ADR-145: the §13.2 card's tag; the layout guard waits for the turn to settle around it. */
internal const val CONFIRMATION_CARD_TEST_TAG = "confirmation-card"
private val CONFIRM_ANSWER_MIN_WIDTH = 120.dp

/** ADR-166: the car's answer while driving, read in one glance. */
private val DRIVING_REPLY_SIZE = 28.sp

/** ADR-145: on the words of a request in progress and on the failure row. */
internal const val TURN_PROGRESS_TEST_TAG = "turn-progress"

/**
 * Sprint 16 (ADR-029 D4): the Compose-for-Automotive shell — deliberately THIN. AAOS
 * constraints honored: glanceable cards, large touch target (~76dp button height),
 * minimal text, and the driver-facing content is the conversation plus the verification
 * result of the last command — nothing else (voice-first agent, not a chatbot).
 *
 * P2 (ADR-049): every driver-facing string is now a resource, the surface is bilingual with a
 * runtime toggle, and each turn's text carries its OWN reading direction (an Urdu-script reply
 * renders right-to-left even under English chrome).
 */
@Composable
internal fun AuroCopilotScreen(
    state: UiScreenState?,
    /**
     * Port-ladder rung 2 (ADR-064): the ambient driving mode, observed live from the
     * `VehicleAdapter.drivingStateUpdates` stream (ADR-063). It lives here rather than inside
     * `state` for the ADR-051 D2 reason — `state` is re-mapped at settle points, while the mode
     * can change mid-turn, and a mode plumbed through the mapper would show a stale answer.
     *
     * UNKNOWN is the deliberate default: before the first observation the surface is restrictive.
     */
    drivingMode: UxMode,
    /**
     * Plan Phase 5: the declared vehicle data origin. SIMULATED renders a chip in the badge row,
     * always — never collapsible — so a simulated figure is never read as a measurement.
     */
    dataOrigin: VehicleDataOrigin,
    turnPhase: UiTurnPhase,
    partialTokenCount: Int,
    turnFailure: UiTurnFailure?,
    chromeLanguage: ChromeLanguage,
    onToggleChromeLanguage: () -> Unit,
    memoryExpanded: Boolean,
    onToggleMemoryExpanded: () -> Unit,
    analyticsExpanded: Boolean,
    onToggleAnalyticsExpanded: () -> Unit,
    analyticsUiState: AnalyticsUiState?,
    onSend: (String) -> Unit,
    onPushToTalk: () -> Unit,
    pushToTalkStatusLabel: LabelSpec?,
    /** ADR-105: Voice (default) makes the Mic start a hands-free conversation; Text takes one request. */
    conversationMode: com.aurocopilot.ui.ConversationMode = com.aurocopilot.ui.ConversationMode.DEFAULT,
    /** ADR-105: the running hands-free conversation's phase; null when none runs. */
    handsFreePhase: com.aurocopilot.ui.HandsFreePhase? = null,
    micStatusLabel: LabelSpec?,
    micActionLabel: LabelSpec?,
    onMicPermissionAction: () -> Unit,
    onTogglePersistence: (MemoryStoreId, Boolean) -> Unit,
    onClearConversation: () -> Unit,
    onConfirm: () -> Unit,
    onDeny: () -> Unit,
    onResetMemory: () -> Unit,
    onRetryVehicleBind: () -> Unit,
    onDismissTurnFailure: () -> Unit,
    /**
     * ADR-136 (ACR-H4): INFO_ONLY bench test mode (debug only). [drivingMode] stays the OBSERVED mode and is
     * what the surface reports; only the lock below is computed from [uiGateMode], and the bench banner
     * replaces the driving badge so an opened gate is never presented as a parked car.
     */
    benchMode: Boolean = false,
    /** ADR-150: the offline wake-word card; null when this build has no wake-word engine (the card is not shown). */
    wakeWord: ShellWakeWord? = null,
    onToggleWakeWord: (Boolean) -> Unit = {},
) {
    var input by remember { mutableStateOf("") }

    // P5 (ADR-055): one submit path for the button AND the IME action, and the controls
    // are disabled while a turn is in flight — a second press during a 20-second model
    // leg is not a faster answer, it is a queued turn the driver cannot see (P4's phase
    // is what makes this state knowable).
    val submitEnabled = submitEnabledFor(turnPhase)
    // ADR-105: during a hands-free conversation the Mic is its Stop control, so it stays enabled
    // while a turn is in flight; typing waits until the conversation ends (one turn at a time).
    val conversationRunning = handsFreePhase != null
    val micEnabled = submitEnabled || conversationRunning
    val typingEnabled = submitEnabled && !conversationRunning

    // Port-ladder rung 2 (ADR-064): what this mode offers. The mapping is PURE and lives in `:ui`
    // (`DrivingSurfaceLockTest` asserts the whole table exhaustively), so this surface only has to
    // render it — there is no second place a restriction could be decided.
    // ADR-136: the GATE mode — identical to drivingMode unless bench test mode is on and the mode is UNKNOWN.
    val surfaceLock = drivingSurfaceLockFor(uiGateMode(drivingMode, benchMode))
    fun sendInput() {
        if (input.isNotBlank()) {
            onSend(input.trim())
            input = ""
        }
    }

    // ADR-166: the restrictive view has no rail, so it has the room for words that are read at a glance.
    val driving = !surfaceLock.textInput
    val presence = copilotPresence(
        outcome = state?.lastOutcome,
        confirmationPending = state?.confirmation != null,
        conversationStarted = !state?.conversation.isNullOrEmpty(),
        turnPhase = turnPhase,
        partialTokenCount = partialTokenCount,
        turnFailed = turnFailure != null,
        handsFreePhase = handsFreePhase,
        micStatus = pushToTalkStatusLabel,
    )

    androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= COPILOT_WIDE_MIN_WIDTH
        // ADR-156: the parked-only background clip, behind everything and measured by nothing — the
        // column below is laid out exactly as before. The OBSERVED mode decides, never the bench gate.
        val backdrop = backdropMode(
            drivingMode = drivingMode,
            // A null state is the graph still binding: no decoder beside the startup work.
            launchCardShown = state != null && state.conversation.isEmpty(),
            problemStated = turnFailure != null || micStatusLabel != null || state?.memoryError != null || state?.memoryWriteFailure != null,
            panelOpen = memoryExpanded || analyticsExpanded,
            turnPhase = turnPhase,
            handsFreePhase = handsFreePhase,
            animationsEnabled = deviceAnimationsEnabled(),
            aspect = maxWidth / maxHeight,
        )
        var backdropFrameShown by remember { mutableStateOf(false) }
        CopilotBackdrop(backdrop, backdropFrameShown, onFrameShown = { backdropFrameShown = it })
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = if (wide) 24.dp else 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // The ambient facts, one line of pills: a pill that does not fit moves whole to a second line.
            // The mode badge is never hidden with the lock: it is what says why the typing is gone (ADR-064).
            androidx.compose.foundation.layout.FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // ADR-136: in bench test mode the warning takes the badge's place — the badge would say
                // "text input locked" above an open text field, and nothing may say "parked".
                if (benchMode) BenchModeBanner() else DrivingModeBadge(drivingMode, pill = true)
                if (dataOrigin == VehicleDataOrigin.SIMULATED) SimulatedDataChip(pill = true)
                // ADR-135 (ACR-H3): an INFO_ONLY build has no vehicle data at all.
                if (dataOrigin == VehicleDataOrigin.INFO_ONLY) InfoOnlyChip(pill = true)
                // Which register the car is answering in, from the last reply: the pipeline picks it per turn.
                StatusPill(text = labelText(languageIndicatorLabel(state)), color = MaterialTheme.colorScheme.outline)
            }

            // Error surface (ADR-037): a memory problem is STATED, never swallowed, and keeps its own place.
            MemoryErrorSurface(
                error = state?.memoryError,
                writeFailure = state?.memoryWriteFailure,
                onResetMemory = onResetMemory,
                onRetryVehicleBind = onRetryVehicleBind,
            )

            // The conversation takes whatever the fixed rows leave. Its measured floors are what
            // LayoutRegressionDeviceTest and CopilotScreenHostTest assert (ADR-046 D2: it was once zero).
            val listState = rememberLazyListState()
            LaunchedEffect(state?.conversation?.size) {
                val newest = (state?.conversation?.size ?: 0) - 1
                // scrollToItem, not animateScrollToItem: a driver looking for a moment does not need a glide.
                // Also when the list changes height: a row that appears below it would otherwise cover the newest answer.
                if (newest >= 0) snapshotFlow { listState.layoutInfo.viewportSize.height }.collect { listState.scrollToItem(newest) }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().testTag(CONVERSATION_LIST_TEST_TAG),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // P6 (ADR-056): with restored history the launch card is simply not there.
                if (state?.conversation.isNullOrEmpty()) {
                    // ADR-102: the suggestions submit through the SAME path as typing (onSend), so they
                    // are offered only where typing is.
                    item {
                        FirstRunCard(
                            lines = firstRunLines(dataOrigin),
                            onSuggest = if (suggestionsOffered(surfaceLock, typingEnabled)) onSend else null,
                            overBackdrop = backdrop != BackdropMode.HIDDEN && backdropFrameShown,
                        )
                    }
                }
                items(state?.conversation ?: emptyList()) { turn -> TurnExchange(turn, large = driving) }
            }

            // ADR-150: the offline wake word. It stays on this screen, so it can be turned off while driving.
            wakeWord?.let { wake -> WakeWordRow(wake, onToggleWakeWord) }

            // ADR-166: what the driver is being asked for. One row at most, so the conversation never pays twice; what
            // waits behind it appears when this is answered.
            val confirmation = state?.confirmation
            when {
                // §13.2 (ADR-037): present only while a confirmation is actually pending.
                confirmation != null -> ConfirmationControls(prompt = confirmation, onConfirm = onConfirm, onDeny = onDeny)
                turnFailure != null -> TurnFailureRow(turnFailure, onDismissTurnFailure)
                // P1 (ADR-048): the microphone's permission, whenever it is a problem, with the one action that can change it.
                micStatusLabel != null -> ActionRow(labelText(micStatusLabel), MaterialTheme.colorScheme.error) {
                    micActionLabel?.let { action -> Button(onClick = onMicPermissionAction, modifier = Modifier.heightIn(min = 76.dp)) { Text(labelText(action)) } }
                }
            }

            CopilotHorizon(
                presence = presence,
                outcome = state?.lastOutcome,
                inFlight = turnPhase == UiTurnPhase.IN_FLIGHT,
                large = driving,
                overBackdrop = backdrop != BackdropMode.HIDDEN,
            )

            // P3 (ADR-050): the spoken label is the ACTION, not the visible word.
            val mic = MicControl(
                running = conversationRunning,
                enabled = micEnabled,
                description = labelText(micA11yLabel(conversationMode, conversationRunning)),
                onPress = onPushToTalk,
            )
            val more = MoreControls(
                chromeLanguage = chromeLanguage,
                onToggleChromeLanguage = onToggleChromeLanguage,
                memoryOffered = surfaceLock.memoryControl,
                memoryExpanded = memoryExpanded,
                onToggleMemoryExpanded = onToggleMemoryExpanded,
                // Plan I-15: offered only when there IS a dashboard to open.
                analyticsOffered = analyticsUiState != null,
                analyticsExpanded = analyticsExpanded,
                onToggleAnalyticsExpanded = onToggleAnalyticsExpanded,
            )
            // ADR-064: under the lock the field and its Send control are not rendered at all, rather than disabled.
            if (surfaceLock.textInput) {
                ParkedInputRow(mic, more, words = wide, input = input, onInput = { input = it }, typingEnabled = typingEnabled, onSend = { sendInput() })
            } else {
                DrivingInputRow(mic, more)
            }

            // P3 (ADR-050): rendered only when the driver opened it. A failed write is also stated by
            // [MemoryErrorSurface], so collapsing this card cannot hide a broken store.
            if (memoryExpanded) {
                MemoryControlSection(
                    scopes = state?.memoryPersistence ?: emptyList(),
                    storedTurns = state?.storedTurns ?: 0,
                    writeFailure = state?.memoryWriteFailure,
                    onToggle = onTogglePersistence,
                    onClear = onClearConversation,
                )
            }

            // Sprint 30: the dashboard shares the leftover height with the conversation (two weights) and scrolls
            // inside itself; without the weight it once starved the list to zero.
            if (analyticsExpanded) {
                analyticsUiState?.let { uiState ->
                    AnalyticsDashboard(uiState = uiState, modifier = Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

/** From this width the pane pays 24 dp at its sides and the input row's buttons carry their words. */
internal val COPILOT_WIDE_MIN_WIDTH = 760.dp

/**
 * One exchange. Parked: the driver's words in a bubble on the trailing edge, the car's answer as plain text. [large] is the
 * restrictive view: both on the leading edge, the answer at 28 sp, nothing around it.
 */
@Composable
private fun TurnExchange(turn: com.aurocopilot.ui.UiConversationTurn, large: Boolean) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The tag identifies the utterance without matching its words (ADR-050).
        if (large) {
            Text(
                turn.utterance,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TURN_UTTERANCE_TEST_TAG),
            )
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                androidx.compose.material3.Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                    color = com.aurocopilot.ui.analytics.theme.AuroColors.AccentContainer,
                    modifier = Modifier.fillMaxWidth(0.8f).wrapContentWidth(Alignment.End),
                ) {
                    Text(
                        turn.utterance,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(TURN_UTTERANCE_TEST_TAG),
                    )
                }
            }
        }
        TurnReply(turn.reply, large)
    }
}

/**
 * P2 (ADR-049): one turn's reply, in the direction ITS OWN register requires.
 *
 * The independence is the point: [ChromeLanguage] decides the direction of the interface, and the
 * reply's [Language] decides the direction of the reply. An Urdu-script answer renders RTL under
 * English chrome, because RTL is a property of the text. `MIXED` resolves to no override at all
 * ([layoutDirectionFor] returns null), letting the text declare its own direction rather than
 * guessing at content this layer has not inspected.
 */
@Composable
private fun TurnReply(reply: UiReply, large: Boolean) {
    val direction = layoutDirectionFor(textDirectionFor(reply.language))
    val text: @Composable () -> Unit = {
        Text(
            isolateUnits(reply.text),
            // P5 (ADR-055): the AUTO path (a MIXED reply) declares TextDirection.Content —
            // the paragraph's own first strong character resolves the base direction, and
            // opposite-script runs take the Unicode bidi algorithm. This IMPLEMENTS the
            // decision ADR-049 D4 recorded ("let the text declare its own direction"); the
            // override-to-LTR alternative was its recorded rejection, not its implementation.
            style = MaterialTheme.typography.bodyLarge
                .merge(if (large) TextStyle(fontSize = DRIVING_REPLY_SIZE, lineHeight = DRIVING_REPLY_SIZE * 1.3f) else TextStyle.Default)
                .merge(replyTextStyle(textDirectionFor(reply.language), large)),
            // ADR-143: the car's answer at full contrast, like the driver's own words.
            color = MaterialTheme.colorScheme.onSurface,
            // P3 (ADR-050): a test tag, because the direction proof needs a handle on the REPLY
            // node that does not depend on the reply's WORDING. The wording is a function of the
            // outcome family, and that family is a property of the image's CarService grants — so
            // matching on text made the direction assertion depend on which replies this AVD can
            // produce rather than on how the text lays out. The tag makes it independent.
            modifier = Modifier.testTag(TURN_REPLY_TEST_TAG),
        )
    }
    // Plan Phase 6: where a knowledge answer came from — the corpus sections it quoted, so the
    // driver can tell sourced reference text from anything else. Rendered only when there ARE
    // sources (never a placeholder), in the chrome's direction: the titles are corpus text.
    //
    // ADR-102 (full run 40354123749): the line now HEADS the reply instead of trailing it. The list
    // anchors on the top of the newest turn, and with the taller bubble layout a long knowledge
    // answer pushed a trailing citation below the ~235 dp list on the 1408x792 window
    // (CockpitDeviceTest). At the top it is on screen whenever the turn is, whatever the length.
    if (reply.sources.isNotEmpty()) {
        Text(
            // ADR-104: a model-written answer says so — the sources it was written from, never
            // presented as a quotation.
            sourcesText(if (reply.generated) generatedSourcesLabel(reply.sources) else sourcesLabel(reply.sources)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(bottom = 2.dp).testTag(TURN_SOURCES_TEST_TAG),
        )
    }
    if (direction == null) {
        text()
    } else {
        CompositionLocalProvider(LocalLayoutDirection provides direction) { text() }
    }
}

/** ADR-104: the citation line of a model-written answer — "written on-device from" its sources. */
internal fun generatedSourcesLabel(sources: List<String>): LabelSpec =
    LabelSpec(R.string.shell_reply_sources_generated, sources)

/** Plan Phase 6: the citation line — one or more `Concept › Section` titles, in order. */
internal fun sourcesLabel(sources: List<String>): LabelSpec =
    LabelSpec(R.string.shell_reply_sources, sources)

/**
 * Guardian F5: the separator is a resource (Urdu uses `؛`), so the titles are joined at render time
 * in the chrome's language rather than with a hard-coded English separator.
 */
@Composable
private fun sourcesText(label: LabelSpec): String =
    stringResource(label.id, label.args.joinToString(stringResource(R.string.shell_reply_sources_separator)))

/**
 * Sprint 21 (ADR-037): the Phase 0.5 §20 memory-persistence control.
 *
 * Deliberately compact and at the bottom: the driver-facing content stays the conversation and
 * the last verification result (ADR-029 D4's glanceability rule), and this is a control
 * surface rather than a dashboard. Every switch starts OFF, the count is §20's "view" of what
 * is stored, and Clear is §20's deletion path — available even with persistence revoked,
 * because deletion is never consent-gated ([com.aurocopilot.memory.MemoryPersistenceControl]).
 */
@Composable
internal fun MemoryControlSection(
    scopes: List<UiMemoryScope>,
    storedTurns: Int,
    writeFailure: UiMemoryWriteFailure?,
    onToggle: (MemoryStoreId, Boolean) -> Unit,
    onClear: () -> Unit,
) {
    if (scopes.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    labelText(LabelSpec(R.string.shell_memory_title)),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    labelText(LabelSpec(R.string.shell_memory_stored_turns, listOf(storedTurns.toString()))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // A failed store write does not fail the turn (the command already ran and its
            // verification is the success authority), so it must be visible here instead —
            // otherwise "the count stopped going up" is the only hint that recording broke.
            writeFailure?.let { failure ->
                Text(
                    labelText(LabelSpec(R.string.shell_memory_write_failed, listOf(failure.speaker, failure.cause))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // ADR-166: the switches and Clear share one 76 dp row, so opening this leaves the conversation readable.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                scopes.forEach { scope ->
                    // P3 (ADR-050): a bare `Switch` is announced as an unlabelled toggle; this names its ACTION.
                    val scopeDescription = labelText(scopeA11yLabel(scope.store))
                    // The name and its switch are one target: a switch alone is smaller than 76 dp.
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 76.dp)
                            .toggleable(value = scope.allowed, role = androidx.compose.ui.semantics.Role.Switch) { allowed -> onToggle(scope.store, allowed) }
                            .semantics { contentDescription = scopeDescription },
                    ) {
                        Text(labelText(scopeLabel(scope.store)), style = MaterialTheme.typography.labelMedium)
                        Switch(checked = scope.allowed, onCheckedChange = null)
                    }
                }
                Button(
                    onClick = onClear,
                    colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
                    modifier = Modifier.heightIn(min = 76.dp).widthIn(max = 180.dp),
                ) {
                    Text(labelText(LabelSpec(R.string.shell_memory_clear)), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}

/**
 * The memory error surface (ADR-037): a READ failure that turned persistence off, and a WRITE
 * failure that left one turn unsaved. Stated rather than swallowed, and the read failure offers
 * the one action that fixes it.
 */
@Composable
private fun MemoryErrorSurface(
    error: UiMemoryError?,
    writeFailure: UiMemoryWriteFailure?,
    onResetMemory: () -> Unit,
    onRetryVehicleBind: () -> Unit,
) {
    if (error == null && writeFailure == null) return
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp)) {
            // A3 startup-closure: a failed CarService handshake is not a memory condition. Its recovery is a
            // RECONNECT, never the memory-erase action; the two share a card, never a wording.
            val bindFailure = error?.takeIf { it.cause == VEHICLE_BIND_FAILURE_CAUSE }
            if (error != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        labelText(if (bindFailure != null) LabelSpec(R.string.shell_vehicle_bind_failed, listOf(bindFailure.cause)) else memoryErrorLabel(error)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                    )
                    if (bindFailure != null) {
                        Button(onClick = onRetryVehicleBind, modifier = Modifier.heightIn(min = 76.dp).testTag(VEHICLE_RECONNECT_TEST_TAG)) {
                            Text(labelText(LabelSpec(R.string.shell_vehicle_reconnect)))
                        }
                    } else if (error.recoverable) {
                        Button(onClick = onResetMemory, modifier = Modifier.heightIn(min = 76.dp)) {
                            Text(labelText(LabelSpec(R.string.shell_memory_reset)))
                        }
                    }
                }
            }
            writeFailure?.let { failure ->
                Text(
                    labelText(LabelSpec(R.string.shell_memory_not_saved, listOf(failure.speaker.lowercase(), failure.cause))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * ADR-166: the one row above the horizon: what is wanted, and the buttons that answer it. Its words are never cut short; a
 * long sentence makes the row taller.
 */
@Composable
private fun ActionRow(text: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    androidx.compose.material3.Surface(
        modifier = modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(38.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(start = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = MaterialTheme.typography.titleSmall, color = color, modifier = Modifier.weight(1f))
            actions()
        }
    }
}

/**
 * P4 (ADR-051): a turn that threw outside the chain's closed vocabulary. It stays until the driver dismisses it: a notice
 * that vanishes on the next success is how "the last one failed" becomes "everything is fine".
 */
@Composable
private fun TurnFailureRow(failure: UiTurnFailure, onDismiss: () -> Unit) {
    val description = labelText(LabelSpec(R.string.shell_turn_dismiss))
    ActionRow(labelText(turnFailureLabel(failure)), MaterialTheme.colorScheme.error, Modifier.testTag(TURN_PROGRESS_TEST_TAG)) {
        Button(onClick = onDismiss, modifier = Modifier.heightIn(min = 76.dp).semantics { contentDescription = description }) {
            Text(labelText(LabelSpec(R.string.shell_turn_dismiss_short)))
        }
    }
}

/**
 * The accept/deny affordance for a pending §13.2 confirmation (ADR-037).
 *
 * Deliberately just two large buttons (~76dp, the AAOS touch-target rule) and nothing else: the
 * surface ASKS, and the answer travels the same closed-set classifier a typed or spoken "yes"
 * does — including its replay protection. There is no third action that could authorize anything
 * the classifier would have refused.
 */
@Composable
private fun ConfirmationControls(
    prompt: UiConfirmationPrompt,
    onConfirm: () -> Unit,
    onDeny: () -> Unit,
) {
    // P3 (ADR-050): "Yes"/"No" read in isolation say nothing about what is being answered, so the spoken labels name the
    // consequence, never a stronger one than the visible prompt states.
    val confirmDescription = labelText(LabelSpec(R.string.shell_a11y_confirm))
    val denyDescription = labelText(LabelSpec(R.string.shell_a11y_deny))
    ActionRow(isolateUnits(labelText(confirmationPromptLabel(prompt))), MaterialTheme.colorScheme.onSurface, Modifier.testTag(CONFIRMATION_CARD_TEST_TAG)) {
        Button(onClick = onConfirm, modifier = Modifier.heightIn(min = 76.dp).widthIn(min = CONFIRM_ANSWER_MIN_WIDTH).semantics { contentDescription = confirmDescription }) {
            Text(labelText(LabelSpec(R.string.shell_confirm_yes)))
        }
        androidx.compose.material3.OutlinedButton(
            onClick = onDeny,
            modifier = Modifier.heightIn(min = 76.dp).widthIn(min = CONFIRM_ANSWER_MIN_WIDTH).semantics { contentDescription = denyDescription },
        ) {
            Text(labelText(LabelSpec(R.string.shell_confirm_no)))
        }
    }
}

/**
 * P2 (ADR-049): the §20 scope's driver-facing name, from a resource.
 *
 * The shell deliberately does NOT render `UiMemoryScope.label`. That field is `:ui`'s own English
 * string, correct for the JVM demo host that also implements [com.aurocopilot.ui.UiHost] — but if
 * the shell displayed it, this surface would have exactly one string that bypassed the resource
 * path and stayed English under Urdu chrome. The closed [MemoryStoreId] is what both sides agree
 * on; each renders its own name from it.
 */
internal fun scopeLabel(store: MemoryStoreId): LabelSpec = when (store) {
    MemoryStoreId.CONVERSATION -> LabelSpec(R.string.shell_scope_conversation)
    MemoryStoreId.PREFERENCE -> LabelSpec(R.string.shell_scope_preference)
    MemoryStoreId.VEHICLE_MEMORY -> LabelSpec(R.string.shell_scope_vehicle)
    MemoryStoreId.AGENTIC_CHECKPOINT -> LabelSpec(R.string.shell_scope_agentic)
}

/**
 * P3 (ADR-050): the memory surface's open/close control, as a SPOKEN label.
 *
 * The visible word on the control is a constant noun ("Memory") while this changes with the state,
 * and the split is deliberate: the noun names the surface, which is what a driver scanning the row
 * needs; the action ("show"/"hide") is what a listener needs, and a `contentDescription` is the
 * only place it can be said without the visible label changing under the driver's finger.
 *
 * It is a pure function of the boolean for the usual reason — the JVM can assert both states
 * without a UI harness, and a missing state would be a compile error rather than a silent one.
 */
internal fun memoryToggleA11yLabel(expanded: Boolean): LabelSpec =
    LabelSpec(
        if (expanded) R.string.shell_a11y_memory_hide else R.string.shell_a11y_memory_show,
    )

/**
 * Sprint 30: the analytics dashboard's open/close control, as a SPOKEN label.
 *
 * Same discipline as [memoryToggleA11yLabel] — the visible word is a constant noun ("Analytics")
 * while the spoken label names the action ("show"/"hide").
 */
internal fun analyticsToggleA11yLabel(expanded: Boolean): LabelSpec =
    LabelSpec(
        if (expanded) R.string.shell_a11y_analytics_hide else R.string.shell_a11y_analytics_show,
    )

/**
 * P3 (ADR-050): the §20 switch's spoken label.
 *
 * The switch has a visible name beside it, but nothing ASSOCIATES the two — Compose's `Switch` is
 * a bare toggle, so a screen reader announces an unlabelled switch and the driver has to guess
 * which scope they are about to grant. The spoken text names the ACTION ("allow recording …")
 * rather than repeating the visible noun, because that is what the control does.
 */
internal fun scopeA11yLabel(store: MemoryStoreId): LabelSpec = when (store) {
    MemoryStoreId.CONVERSATION -> LabelSpec(R.string.shell_a11y_scope_conversation)
    MemoryStoreId.PREFERENCE -> LabelSpec(R.string.shell_a11y_scope_preference)
    MemoryStoreId.VEHICLE_MEMORY -> LabelSpec(R.string.shell_a11y_scope_vehicle)
    MemoryStoreId.AGENTIC_CHECKPOINT -> LabelSpec(R.string.shell_a11y_scope_agentic)
}

/**
 * P3 (ADR-050): the verification badge's spoken STATE.
 *
 * A `stateDescription` is announced alongside the visible text, and it exists here because the
 * visible badge is not a verdict on its own: "VERIFIED — target 22.0 · observed 21.5" states two
 * numbers and leaves the listener to work out what they mean. The state description says the
 * verdict in one short phrase.
 *
 * It is deliberately NOT the visible string. The visible label carries the values a driver reads
 * at a glance; this carries only the classification, because a screen reader reading the whole
 * badge twice is worse than reading it once with a verdict attached.
 *
 * The mapping is exhaustive over the same closed outcome vocabulary as [verificationBadgeLabel],
 * and it keeps the ADR-017 distinction in a form a listener can act on: `MATCHED` is "verified",
 * `CLOSE_MATCH` is "close match, not exact" — never the unqualified success phrase.
 */
internal fun verificationStateDescription(outcome: UiCommandOutcome?): LabelSpec = when (outcome) {
    null -> LabelSpec(R.string.shell_a11y_state_none)
    is UiCommandOutcome.VerifiedOutcome -> when (outcome.state) {
        VerificationState.MATCHED -> LabelSpec(R.string.shell_a11y_state_verified)
        VerificationState.CLOSE_MATCH -> LabelSpec(R.string.shell_a11y_state_caveat)
        // The closed enum is spelled out rather than folded into an `else`, because `else` here
        // would tell two different lies at once. A listener told "verification failed" for a
        // PENDING/OBSERVING record is told the outcome is settled when it is not, and TIMEOUT /
        // MISMATCH / STALE are genuinely distinct causes. Naming every value also means a future
        // VerificationState is a compile error here rather than a silent reclassification.
        VerificationState.PENDING,
        VerificationState.OBSERVING,
        -> LabelSpec(R.string.shell_a11y_state_pending)
        VerificationState.TIMEOUT,
        VerificationState.MISMATCH,
        VerificationState.STALE,
        -> LabelSpec(R.string.shell_a11y_state_failed)
        // UNKNOWN is the closed-enum parse's own escape value (spec §0): it is not a result, it
        // is the absence of one, so it must not wear the failure wording either.
        VerificationState.UNKNOWN -> LabelSpec(R.string.shell_a11y_state_unverified)
    }
    UiCommandOutcome.UnverifiedOutcome -> LabelSpec(R.string.shell_a11y_state_unverified)
    // ADR-067: the spoken channel says WHICH denial this is, because the three are three
    // different situations for the listener — one is theirs to fix, one is packaging, and one is
    // "nothing could be determined" (which must never be spoken as if it were a refusal, and
    // never as if it were a grant). The generic phrase is reserved for a refusal that never was
    // a grantability question (capability / validation).
    is UiCommandOutcome.DeniedOutcome -> when (outcome.reason) {
        null -> LabelSpec(R.string.shell_a11y_state_denied)
        DenyReason.PERMISSION_NOT_GRANTED ->
            LabelSpec(R.string.shell_a11y_state_denied_permission_not_granted)
        DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL ->
            LabelSpec(R.string.shell_a11y_state_denied_privileged_install)
        DenyReason.PERMISSION_STATE_UNKNOWN ->
            LabelSpec(R.string.shell_a11y_state_denied_state_unknown)
        // The adapter-side members (ADR-066 D2): facts that are NOT a permission state the
        // driver can flip or the packaging gate they failed — an absent manifest declaration,
        // an image that exposes no such capability, an out-of-range read. Each said as what
        // it is, never as a refusal the driver caused nor as a grant.
        DenyReason.PERMISSION_NOT_DECLARED ->
            LabelSpec(R.string.shell_a11y_state_denied_permission_not_declared)
        DenyReason.CAPABILITY_ABSENT_ON_IMAGE ->
            LabelSpec(R.string.shell_a11y_state_denied_capability_absent)
        DenyReason.VALUE_OUT_OF_RANGE ->
            LabelSpec(R.string.shell_a11y_state_denied_value_out_of_range)
    }
    UiCommandOutcome.ConfirmationOutcome -> LabelSpec(R.string.shell_a11y_state_confirmation)
    UiCommandOutcome.RefusedOutcome -> LabelSpec(R.string.shell_a11y_state_refused)
    is UiCommandOutcome.ReadOutcome -> LabelSpec(R.string.shell_a11y_state_read)
}

/**
 * The response-language indicator's LABEL, as a pure function — outside Compose so it is
 * unit-testable without a UI harness, like [verificationBadgeLabel].
 *
 * Before the first turn there is nothing to report, and it says exactly that instead of naming a
 * register the pipeline has not chosen yet (§29: the request's register first, then the
 * conversation's, then the fallback).
 *
 * P2 (ADR-049): five concrete resources rather than one resource with a language-name argument.
 * A [LabelSpec]'s arguments are plain strings, so "the name of the language" could not itself be
 * a resource — and a name that cannot be translated is the exact defect this rung removes. The
 * `when` is exhaustive, so a new register cannot be added without a name for it.
 */
internal fun languageIndicatorLabel(state: UiScreenState?): LabelSpec {
    val language = state?.conversation?.lastOrNull()?.reply?.language
        ?: return LabelSpec(R.string.shell_language_auto)
    return LabelSpec(
        when (language) {
            Language.EN -> R.string.shell_language_en
            Language.ROMAN_UR -> R.string.shell_language_roman_ur
            Language.UR_SCRIPT -> R.string.shell_language_ur
            Language.MIXED -> R.string.shell_language_mixed
        },
    )
}

/**
 * The push-to-talk status label, as a pure function — outside Compose so it is unit-testable
 * without a UI harness, like [verificationBadgeLabel].
 *
 * The rule this exists to pin: an error is STATED, "no speech" is STATED as a normal outcome
 * (not an error), and a voiced reply renders NO status line — the reply itself is the visible
 * outcome, and a stale failure must never outlive the success that followed it.
 */
internal fun pushToTalkStatusLabel(outcome: UiPushToTalkOutcome?): LabelSpec? {
    if (outcome == null) return null
    // Bound to a local: `errorLabel` is a property of a `:ui` type, and a cross-module property
    // is not smart-castable inside a `when` condition, so `listOf(outcome.errorLabel)` would
    // carry a `String?` into a `List<String>` slot.
    val error = outcome.errorLabel
    return when {
        // ADR-088: the recognizer failure has its own localised line — the engine could not
        // hear the driver, which is not "no speech" and not a raw diagnostic to read out.
        error == UiPushToTalkOutcome.RECOGNITION_FAILED -> LabelSpec(R.string.shell_mic_recognition_failed)
        error != null -> LabelSpec(R.string.shell_mic_error, listOf(error))
        outcome.reply != null -> null
        else -> LabelSpec(R.string.shell_mic_no_speech)
    }
}

/**
 * What the driver is being asked to confirm — never the token. ADR-143: a whole sentence per write
 * capability of the catalog ("Confirm: set the temperature to 20 °C", "Confirm: turn the climate on"), so
 * each language words it in its own order; any other prompt keeps the tool and its raw arguments rather
 * than a guessed name.
 */
internal fun confirmationPromptLabel(prompt: UiConfirmationPrompt): LabelSpec {
    // ADR-145: a value and its unit never break apart across lines ("24" / "°C").
    val target = prompt.target?.replace(' ', ' ')
    return when {
        prompt.capability == "HVAC_POWER_CONTROL" && prompt.switchedOn == true -> LabelSpec(R.string.shell_confirm_climate_on)
        prompt.capability == "HVAC_POWER_CONTROL" && prompt.switchedOn == false -> LabelSpec(R.string.shell_confirm_climate_off)
        target != null && prompt.capability == "HVAC_TEMPERATURE_CONTROL" -> LabelSpec(R.string.shell_confirm_set_temperature, listOf(target))
        target != null && prompt.capability == "HVAC_FAN_CONTROL" -> LabelSpec(R.string.shell_confirm_set_fan, listOf(target))
        target != null && prompt.capability == "AUDIO_VOLUME_CONTROL" -> LabelSpec(R.string.shell_confirm_set_volume, listOf(target))
        else -> LabelSpec(R.string.shell_confirm_prompt, listOf(prompt.toolName, prompt.argumentsSummary))
    }
}

/** The read-failure wording. The cause is an exception CLASS name, never a message (§22). */
internal fun memoryErrorLabel(error: UiMemoryError): LabelSpec =
    LabelSpec(R.string.shell_memory_read_failed, listOf(error.cause))

/**
 * P5 (ADR-055): the reply text style for a turn's direction. Only the AUTO path (MIXED)
 * overrides anything — `TextDirection.Content` lets each paragraph resolve from its own
 * first strong character. LTR and RTL already carry an explicit CompositionLocal direction
 * from [TurnReply]'s provider, so their style stays unspecified rather than double-stating
 * the direction (two sources of truth for one property).
 *
 * B3: the style ALSO carries the Nastaliq line-height adjustment when the reply's register
 * renders Urdu script — the cross case ADR-049 D4 created deliberately (an Urdu reply under
 * ENGLISH chrome): the theme's scale stays Latin (chrome language is EN), but the reply text
 * is Nastaliq and would clip under the Latin line heights. The adjustment is the same one
 * [typographyFor] computes, applied by SETTING the line height — so UR chrome + UR reply
 * still lands on exactly one adjustment, never a doubled one. `isUrduScript` is derived from
 * the TurnDirection the reply already resolved (RTL ⇔ Urdu script), which keeps this function
 * pure over the same inputs it already took.
 */
internal fun replyTextStyle(direction: TurnDirection?, large: Boolean = false): TextStyle {
    val base = TextStyle(textDirection = TextDirection.Unspecified)
    val directed = when (direction) {
        null -> base.copy(textDirection = TextDirection.Content)
        else -> base
    }
    return if (direction == TurnDirection.RTL) {
        directed.copy(lineHeight = urduAdjustedLineHeight(if (large) DRIVING_REPLY_SIZE * 1.3f else ShellTypography.bodyLarge.lineHeight))
    } else {
        directed
    }
}

/**
 * P5 (ADR-055): whether the submit controls accept input. Pure so the JVM can pin the
 * rule: a turn in flight disables submit — not as decoration, but because the executor's
 * single-flight discipline means a second press queues behind work the driver cannot see.
 */
internal fun submitEnabledFor(phase: UiTurnPhase): Boolean = phase != UiTurnPhase.IN_FLIGHT

/**
 * P4 (ADR-051): the in-flight label, as a pure function — outside Compose so the phase
 * rules are unit-testable without a UI harness (the rung-22 discipline).
 *
 * The label never promises a duration: "working" is the only claim the shell can honestly
 * make while the model leg runs. The token count is rendered as a tick (`···` progress
 * dots per partial seen) rather than a number, because a raw count would imply the driver
 * should be able to read progress INTO it — it is liveness, not a percentage.
 */
internal fun turnPhaseLabel(phase: UiTurnPhase, partialTokenCount: Int): LabelSpec? =
    when (phase) {
        UiTurnPhase.IN_FLIGHT -> LabelSpec(
            R.string.shell_turn_in_flight,
            listOf("·".repeat((partialTokenCount / 4).coerceAtMost(8))),
        )
        // A settled or failed turn shows NO progress line: the reply / the failure notice
        // are the visible outcomes, and a stale "working" over settled work is exactly the
        // stale-failure shape this rung exists to remove.
        UiTurnPhase.IDLE -> null
        UiTurnPhase.FAILED -> null
    }

/**
 * P4 (ADR-051): the spoken STATE of the in-flight surface — the visible label names the
 * work, the state description says what a listener needs ("in progress" vs nothing to do).
 */
internal fun turnPhaseStateDescription(phase: UiTurnPhase): LabelSpec =
    when (phase) {
        UiTurnPhase.IN_FLIGHT -> LabelSpec(R.string.shell_a11y_state_pending)
        UiTurnPhase.IDLE -> LabelSpec(R.string.shell_a11y_state_none)
        UiTurnPhase.FAILED -> LabelSpec(R.string.shell_a11y_state_none)
    }

/**
 * P4 (ADR-051): the unexpected-failure wording. The cause is an exception CLASS name,
 * never a message (§22 — a message could carry utterance content).
 */
internal fun turnFailureLabel(failure: UiTurnFailure): LabelSpec =
    LabelSpec(R.string.shell_turn_failed, listOf(failure.cause))

/**
 * The verification badge's LABEL, as a pure function — deliberately outside Compose so the
 * ADR-017 / spec §8 caveat rule is unit-testable without a UI harness (see
 * `VerificationBadgeLabelTest`).
 *
 * The rule this exists to pin: only `MATCHED` may wear success wording. A close match rendered as
 * plain "VERIFIED" on this very surface before the Sprint 16 guardian audit caught it, and since
 * ADR-133 `CLOSE_MATCH` licenses no claim at all: it states both values and claims nothing.
 *
 * P2 (ADR-049): the with/without-observed forms are SEPARATE resources rather than one resource
 * with a conditional suffix, because the suffix (" · observed …") is itself driver-facing text
 * that has to translate as a unit. `args` stays positional — `listOfNotNull(target, observed)`
 * always puts the target first, so the two-argument forms are only ever reached when there are
 * two arguments.
 */
/**
 * Port-ladder rung 2 (ADR-064): the ambient driving-mode badge.
 *
 * One line of chrome, deliberately: rung 27 measured what fixed chrome costs the conversation
 * list (ADR-046 D2) and P3 collapsed the §20 card to buy it back, so a new panel has to justify
 * its height. This one does — it is the only thing on the surface that EXPLAINS the lock, and a
 * driver who presses a missing Send control with no stated reason cannot tell "parked-only" from
 * "broken". The color role follows the verification badge's convention: the restrictive state is
 * the prominent one, the measured-safe state is quiet.
 *
 * The spoken description is a SEPARATE resource from the visible text (ADR-050 D3): the badge
 * renders a state name, while a screen reader needs the consequence.
 */
@Composable
internal fun DrivingModeBadge(mode: UxMode, pill: Boolean = false) {
    val color = when (mode) {
        // Restrictive and measured. Bright, not red: red is a stated failure (ADR-166), and driving is not one.
        UxMode.DRIVING -> MaterialTheme.colorScheme.onSurface
        // Restrictive but UNMEASURED — distinct from DRIVING's colour so "we don't know" never
        // presents as "we know the car is moving", while the lock it implies is identical.
        UxMode.UNKNOWN -> MaterialTheme.colorScheme.tertiary
        UxMode.PARKED -> MaterialTheme.colorScheme.outline
    }
    val stateDescription = labelText(drivingModeStateDescription(mode))
    // ADR-143: the Copilot status row draws it as a pill; the cockpit pages keep the plain line (their
    // measured header heights are not part of this rung).
    if (pill) {
        StatusPill(labelText(drivingModeLabel(mode)), color, Modifier.semantics { this.stateDescription = stateDescription })
        return
    }
    Text(
        labelText(drivingModeLabel(mode)),
        // `labelMedium`, matching the language indicator it shares the row with — and that is a
        // MEASURED choice, not a stylistic one. At `labelLarge` the badge made the shared row
        // ~5dp taller than the line it replaced, which cost every state: the mic-card state fell
        // from 127.86dp to 122.97dp against its 127dp floor (this rung's second device run). The
        // mode is prominent by COLOR (the restrictive role) and by position, so its size can be
        // line-height-neutral instead — a badge may not cost the driver conversation height.
        style = MaterialTheme.typography.labelMedium,
        color = color,
        // No vertical padding of its own: the row that hosts it owns the spacing, which is what
        // keeps the badge's cost at zero lines of new chrome (see the call site).
        modifier = Modifier.semantics { this.stateDescription = stateDescription },
    )
}

/**
 * Plan Phase 5: the simulated-data chip. Same typography as the driving-mode badge it sits beside
 * (line-height neutral — see that badge's measured note), the tertiary role so it never reads as a
 * warning about the car, and a spoken description that states the consequence.
 */
@Composable
internal fun SimulatedDataChip(pill: Boolean = false) {
    val description = labelText(LabelSpec(R.string.shell_a11y_data_simulated))
    if (pill) {
        StatusPill(
            labelText(LabelSpec(R.string.shell_data_simulated)),
            MaterialTheme.colorScheme.tertiary,
            Modifier.testTag(SIMULATED_DATA_CHIP_TEST_TAG).semantics { contentDescription = description },
        )
        return
    }
    Text(
        labelText(LabelSpec(R.string.shell_data_simulated)),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.tertiary,
        modifier = Modifier
            .testTag(SIMULATED_DATA_CHIP_TEST_TAG)
            .semantics { contentDescription = description },
    )
}

/**
 * ADR-136 (ACR-H4): the bench test mode banner — shown IN PLACE of the driving-mode badge whenever bench
 * mode is on, on the conversation surface and on every cockpit page. The error role (it is a warning, not
 * a status), and it states the observed truth too: the driving state is unknown. It is never hidden and
 * never collapsible; it is the only thing that tells a person why typing works on a unit that cannot
 * observe whether the car is moving.
 */
@Composable
internal fun BenchModeBanner() {
    val description = labelText(LabelSpec(R.string.shell_a11y_bench_mode))
    Text(
        labelText(LabelSpec(R.string.shell_bench_mode)),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
        color = MaterialTheme.colorScheme.onError,
        maxLines = 2,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.error, androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .testTag(BENCH_MODE_BANNER_TEST_TAG)
            .semantics { contentDescription = description },
    )
}

/**
 * ADR-135 (ACR-H3): the INFO_ONLY chip — "INFO ONLY · VEHICLE DATA UNAVAILABLE". Built like
 * [SimulatedDataChip] (same typography, same row, never collapsible) so the badge row's measured height
 * is unchanged, with its own resources and test tag: "no vehicle data" must never read as "simulated".
 */
@Composable
internal fun InfoOnlyChip(pill: Boolean = false) {
    val description = labelText(LabelSpec(R.string.shell_a11y_data_info_only))
    if (pill) {
        StatusPill(
            labelText(LabelSpec(R.string.shell_data_info_only)),
            MaterialTheme.colorScheme.tertiary,
            Modifier.testTag(INFO_ONLY_CHIP_TEST_TAG).semantics { contentDescription = description },
        )
        return
    }
    Text(
        labelText(LabelSpec(R.string.shell_data_info_only)),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.tertiary,
        maxLines = 1,
        modifier = Modifier
            .testTag(INFO_ONLY_CHIP_TEST_TAG)
            .semantics { contentDescription = description },
    )
}

/**
 * The badge's visible wording: three modes, three DIFFERENT resources.
 *
 * The distinctness is the same structural rule ADR-017 / ADR-050 D3 apply to the verification
 * caveat, and it is here for the same reason: if UNKNOWN could resolve from PARKED's string, a
 * translation — or a careless edit — would quietly turn an unmeasured mode into a car that says
 * it is parked. Being separate resources makes that impossible to express, not merely unlikely.
 */
internal fun drivingModeLabel(mode: UxMode): LabelSpec = when (mode) {
    UxMode.DRIVING -> LabelSpec(R.string.shell_driving_mode_driving)
    UxMode.PARKED -> LabelSpec(R.string.shell_driving_mode_parked)
    UxMode.UNKNOWN -> LabelSpec(R.string.shell_driving_mode_unknown)
}

/**
 * The badge's SPOKEN description — the consequence, not the state name (ADR-050 D3: a second
 * asserted surface rather than the visible text repeated). Three distinct resources again, so the
 * spoken UNKNOWN cannot resolve from the spoken PARKED.
 */
internal fun drivingModeStateDescription(mode: UxMode): LabelSpec = when (mode) {
    UxMode.DRIVING -> LabelSpec(R.string.shell_a11y_driving_mode_driving)
    UxMode.PARKED -> LabelSpec(R.string.shell_a11y_driving_mode_parked)
    UxMode.UNKNOWN -> LabelSpec(R.string.shell_a11y_driving_mode_unknown)
}

/** The verification badge's words for a command outcome. Only MATCHED reads as plain success; CLOSE_MATCH carries its caveat (spec §8). */
internal fun verificationBadgeLabel(outcome: UiCommandOutcome?): LabelSpec = when (outcome) {
    null -> LabelSpec(R.string.shell_verify_none)
    is UiCommandOutcome.VerifiedOutcome -> when (outcome.state) {
        // ADR-017 / spec §8: only MATCHED licenses unqualified success wording. ADR-113: MATCHED means
        // the car reports what was asked, within tolerance, so ONE value, the car's own — "Confirmed by the
        // car: 22 °C" — and an on/off capability is worded by the chrome language, never true/false.
        VerificationState.MATCHED -> when (outcome.switchedOn) {
            true -> LabelSpec(R.string.shell_verify_matched_on)
            false -> LabelSpec(R.string.shell_verify_matched_off)
            null -> LabelSpec(R.string.shell_verify_matched, listOf(outcome.observed ?: outcome.target))
        }
        // Phase 0.3 §15.5, ADR-133: CLOSE_MATCH is no success. The badge states both values.
        VerificationState.CLOSE_MATCH -> outcome.observed?.let {
            LabelSpec(R.string.shell_verify_close_observed, listOf(outcome.target, it))
        } ?: LabelSpec(R.string.shell_verify_close, listOf(outcome.target))
        // ADR-113: each non-licensing state has its own resource (distinct, never paraphrased into
        // one), instead of the raw enum name in the chrome.
        VerificationState.MISMATCH -> LabelSpec(R.string.shell_verify_failed_mismatch)
        VerificationState.TIMEOUT -> LabelSpec(R.string.shell_verify_failed_timeout)
        VerificationState.STALE -> LabelSpec(R.string.shell_verify_failed_stale)
        VerificationState.PENDING, VerificationState.OBSERVING, VerificationState.UNKNOWN ->
            LabelSpec(R.string.shell_verify_failed)
    }
    UiCommandOutcome.UnverifiedOutcome -> LabelSpec(R.string.shell_verify_unverified)
    // ADR-067: four resources, not one — the three taxonomy members plus the generic refusal.
    // `when (outcome.reason)` is exhaustive over [DenyReason], so a new member is a compile error
    // here rather than a denial that silently wears the wrong (or no) explanation.
    is UiCommandOutcome.DeniedOutcome -> when (outcome.reason) {
        null -> LabelSpec(R.string.shell_verify_denied)
        DenyReason.PERMISSION_NOT_GRANTED -> LabelSpec(R.string.shell_verify_denied_permission_not_granted)
        DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL ->
            LabelSpec(R.string.shell_verify_denied_privileged_install)
        DenyReason.PERMISSION_STATE_UNKNOWN -> LabelSpec(R.string.shell_verify_denied_state_unknown)
        // The adapter-side members (ADR-066 D2): the same three different facts, said on the
        // visible badge channel with the same honesty rules as the spoken channel above.
        DenyReason.PERMISSION_NOT_DECLARED -> LabelSpec(R.string.shell_verify_denied_permission_not_declared)
        DenyReason.CAPABILITY_ABSENT_ON_IMAGE -> LabelSpec(R.string.shell_verify_denied_capability_absent)
        DenyReason.VALUE_OUT_OF_RANGE -> LabelSpec(R.string.shell_verify_denied_value_out_of_range)
    }
    UiCommandOutcome.ConfirmationOutcome -> LabelSpec(R.string.shell_verify_confirmation)
    UiCommandOutcome.RefusedOutcome -> LabelSpec(R.string.shell_verify_refused)
    is UiCommandOutcome.ReadOutcome -> when (outcome.switchedOn) {
        true -> LabelSpec(R.string.shell_verify_read_on)
        false -> LabelSpec(R.string.shell_verify_read_off)
        null -> LabelSpec(R.string.shell_verify_read, listOf(outcome.observed))
    }
}

/**
 * ADR-090 (guardian): the badge's colour as a closed TONE, one per meaning (ADR-049 D5). Before, every
 * outcome that was not success or CLOSE_MATCH fell into the error colour — including a pending
 * confirmation (waiting for the driver's yes) and a plain read (a value, no verdict at all).
 */
internal enum class BadgeTone { NONE, VERIFIED, CAVEAT, FAILURE, NEUTRAL }

/** Exhaustive over the closed outcome vocabulary — a new arm is a compile error here, not a default. */
internal fun verificationBadgeTone(outcome: UiCommandOutcome?): BadgeTone = when (outcome) {
    null -> BadgeTone.NONE
    is UiCommandOutcome.VerifiedOutcome -> when {
        // A caveat is not a failure, but it must not wear the success colour either. ADR-133: checked
        // first, because a CLOSE_MATCH no longer claims anything.
        outcome.state == VerificationState.CLOSE_MATCH -> BadgeTone.CAVEAT
        !outcome.claimed -> BadgeTone.FAILURE
        else -> BadgeTone.VERIFIED
    }
    // Executed but not confirmed, or waiting for the driver: qualified states, neither success nor failure.
    UiCommandOutcome.UnverifiedOutcome, UiCommandOutcome.ConfirmationOutcome -> BadgeTone.CAVEAT
    is UiCommandOutcome.DeniedOutcome, UiCommandOutcome.RefusedOutcome -> BadgeTone.FAILURE
    // A read reports a value; it is no verdict.
    is UiCommandOutcome.ReadOutcome -> BadgeTone.NEUTRAL
}

/**
 * ADR-143: one status fact as a tinted pill — its tone colour as the text and a faint wash of it behind.
 * `labelMedium` with 3 dp of vertical padding, so a row of pills is no taller than the two text lines it
 * replaced; the colour still only follows the closed tone (ADR-049 D5), and the WORDS carry the meaning.
 */
@Composable
internal fun StatusPill(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    strong: Boolean = false,
) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium.let {
            if (strong) it.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) else it
        },
        color = color,
        maxLines = maxLines,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = modifier
            .background(color.copy(alpha = PILL_WASH_ALPHA), androidx.compose.foundation.shape.RoundedCornerShape(PILL_RADIUS))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

private const val PILL_WASH_ALPHA: Float = 0.14f
private val PILL_RADIUS = 10.dp

/**
 * P3 (ADR-050): the launch surface.
 *
 * Before this rung the conversation list was simply blank at launch: a driver saw an empty screen,
 * an input box, and no indication of what the car could do — so the first thing they would try was
 * whatever came to mind, and the tool catalog's boundaries were discovered by being refused.
 *
 * The card names ONLY the eight frozen catalog tools, grouped by domain. It deliberately does not
 * list the domains the catalog lacks (lighting, windows, doors, sunroof, wipers, seat climate):
 * naming them even as "not available" would put a promise on screen that the catalog cannot
 * honour, and the eval already measured that a refusal is what those requests produce.
 *
 * It renders INSIDE the conversation slot rather than as new fixed chrome. That is not a detail —
 * rung 27 measured this list at zero height under fixed chrome (ADR-046 D2), and a launch card
 * added below the input row would have re-created exactly that defect the moment it was needed.
 */
@Composable
private fun FirstRunCard(lines: List<Int>, onSuggest: ((String) -> Unit)?, overBackdrop: Boolean = false) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        // ADR-156: solid as before, except while the background clip is really showing behind it.
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = if (overBackdrop) BACKDROP_CARD_ALPHA else 1f),
        ),
        border = com.aurocopilot.ui.analytics.theme.AuroCardBorder,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(com.aurocopilot.ui.analytics.theme.AuroShape.CardRadius),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CopilotMark()
                // ADR-102: the wordmark wears the decorative brand gradient (no meaning attached).
                Text(
                    labelText(LabelSpec(R.string.shell_brand)),
                    style = MaterialTheme.typography.titleLarge.copy(
                        brush = androidx.compose.ui.graphics.Brush.linearGradient(
                            listOf(com.aurocopilot.ui.analytics.theme.AuroColors.BrandStart, com.aurocopilot.ui.analytics.theme.AuroColors.BrandEnd),
                        ),
                    ),
                )
                Text(
                    labelText(LabelSpec(if (onSuggest != null) R.string.shell_first_run_try else R.string.shell_first_run_title)),
                    style = MaterialTheme.typography.titleMedium,
                    color = quiet,
                )
            }
            // ADR-166: what can be pressed comes first and is never cut by the list's edge; what the car can do follows it.
            if (onSuggest != null) {
                SuggestionChips(onSuggest)
                Text(labelText(LabelSpec(R.string.shell_first_run_title)), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            }
            lines.forEach { id -> Text(labelText(LabelSpec(id)), style = MaterialTheme.typography.bodyMedium, color = quiet) }
        }
    }
}

/**
 * ADR-131: the launch card promises only what this build's vehicle can do. The simulator can do all of
 * it. A PLATFORM build has no audio binding and its climate writes need a provisioned install, so audio
 * is not named and climate says it depends on the car. A head-unit link reads and controls nothing.
 * ADR-114 (U2): every build answers questions, not only commands. Pure, so the JVM tests pin it.
 */
internal fun firstRunLines(origin: VehicleDataOrigin): List<Int> = when (origin) {
    VehicleDataOrigin.SIMULATED -> listOf(
        R.string.shell_first_run_climate,
        R.string.shell_first_run_audio,
        R.string.shell_first_run_vehicle,
        R.string.shell_first_run_ask,
    )
    VehicleDataOrigin.PLATFORM -> listOf(
        R.string.shell_first_run_climate_where_allowed,
        R.string.shell_first_run_vehicle,
        R.string.shell_first_run_ask,
    )
    VehicleDataOrigin.OBD_ADAPTER -> listOf(
        R.string.shell_first_run_vehicle,
        R.string.shell_first_run_ask,
    )
    // ADR-135 (ACR-H3): no vehicle — the card promises no control and no reading, only questions.
    VehicleDataOrigin.INFO_ONLY -> listOf(
        R.string.shell_first_run_info_only,
        R.string.shell_first_run_ask,
    )
}

/**
 * ADR-102: suggestions are TYPED turns, so they are offered exactly where typing is — the mode's lock
 * allows text input (UNKNOWN does not) and no turn is in flight. Pure, so the JVM tests pin it.
 */
internal fun suggestionsOffered(lock: com.aurocopilot.ui.DrivingSurfaceLock, submitEnabled: Boolean): Boolean =
    lock.textInput && submitEnabled

/**
 * ADR-102: the suggestions for the chrome language; each submits its words as a typed turn. ADR-166: only the rows that fit
 * the launch view are shown, so the order is what a narrow window keeps.
 */
internal val SUGGESTIONS: List<Int> = listOf(
    R.string.shell_suggest_1,
    R.string.shell_suggest_2,
    // ADR-114 (U2): an Urdu question, on both cards.
    R.string.shell_suggest_5,
    R.string.shell_suggest_3,
    R.string.shell_suggest_4,
)

/** Two rows of 76 dp chips under the card's title are what the shortest known window (417 dp) shows whole. */
private const val SUGGESTION_ROWS = 2

internal fun suggestionTestTag(index: Int): String = "suggestion-$index"

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SuggestionChips(onSuggest: (String) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxLines = SUGGESTION_ROWS,
    ) {
        SUGGESTIONS.forEachIndexed { index, id ->
            val words = labelText(LabelSpec(id))
            val spoken = labelText(LabelSpec(R.string.shell_a11y_suggestion, listOf(words)))
            androidx.compose.material3.Surface(
                onClick = { onSuggest(words) },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(38.dp),
                color = com.aurocopilot.ui.analytics.theme.AuroColors.SurfaceRaised,
                // The 76 dp floor the rest of this surface keeps.
                modifier = Modifier.heightIn(min = 76.dp).testTag(suggestionTestTag(index)).semantics {
                    contentDescription = spoken
                    role = androidx.compose.ui.semantics.Role.Button
                },
            ) {
                Box(Modifier.padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                    Text(words, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/** ADR-105: the System card's Voice / Text switch, for the proofs. */
internal const val CONVERSATION_MODE_TEST_TAG = "conversation-mode-switch"

/** ADR-102: the copilot's mark on the launch card, decorative. */
@Composable
private fun CopilotMark() {
    Box(
        modifier = Modifier
            .size(36.dp)
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(com.aurocopilot.ui.analytics.theme.AuroColors.BrandStart, com.aurocopilot.ui.analytics.theme.AuroColors.BrandEnd),
                ),
                androidx.compose.foundation.shape.CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(
            com.aurocopilot.ui.analytics.theme.AuroIcons.Copilot,
            contentDescription = null,
            tint = com.aurocopilot.ui.analytics.theme.AuroColors.Background,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** ADR-150: what the wake-word card shows. [status] always states what the microphone is doing. */
internal data class ShellWakeWord(val enabled: Boolean, val status: LabelSpec)

internal const val WAKE_WORD_CARD_TEST_TAG = "wake_word_card"

@Composable
private fun WakeWordRow(wake: ShellWakeWord, onToggle: (Boolean) -> Unit) {
    val description = labelText(LabelSpec(R.string.shell_wake_word_switch_a11y))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, androidx.compose.foundation.shape.RoundedCornerShape(38.dp))
            .toggleable(value = wake.enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onToggle)
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .testTag(WAKE_WORD_CARD_TEST_TAG)
            .semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(labelText(LabelSpec(R.string.shell_wake_word_switch)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(labelText(wake.status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        // The whole row is the target, so the switch itself only shows the state.
        Switch(checked = wake.enabled, onCheckedChange = null)
    }
}
