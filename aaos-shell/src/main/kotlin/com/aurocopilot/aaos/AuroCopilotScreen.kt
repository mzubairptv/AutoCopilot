package com.aurocopilot.aaos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiConfirmationPrompt
import com.aurocopilot.ui.UiMemoryError
import com.aurocopilot.ui.UiMemoryScope
import com.aurocopilot.ui.UiMemoryWriteFailure
import com.aurocopilot.ui.UiScreenState
import com.aurocopilot.ui.UiPushToTalkOutcome

/**
 * Sprint 16 (ADR-029 D4): the Compose-for-Automotive shell — deliberately THIN. AAOS
 * constraints honored: glanceable cards, large touch target (~76dp button height),
 * minimal text, and the driver-facing content is the conversation plus the verification
 * result of the last command — nothing else (voice-first agent, not a chatbot).
 */
@Composable
fun AuroCopilotScreen(
    state: UiScreenState?,
    onSend: (String) -> Unit,
    onPushToTalk: () -> Unit,
    pushToTalkStatusLabel: String?,
    onTogglePersistence: (MemoryStoreId, Boolean) -> Unit,
    onClearConversation: () -> Unit,
    onConfirm: () -> Unit,
    onDeny: () -> Unit,
    onResetMemory: () -> Unit,
) {
    var input by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {

        // Verification badge of the last command (the L1 "verification result" contract).
        VerificationBadge(state?.lastOutcome)

        // Response-language indicator: which register the car is answering in, derived from the
        // last reply because the pipeline picks the register per turn.
        Text(
            languageIndicatorLabel(state),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        // Error surface (ADR-037): a memory problem is STATED, never swallowed.
        MemoryErrorSurface(
            error = state?.memoryError,
            writeFailure = state?.memoryWriteFailure,
            onResetMemory = onResetMemory,
        )

        // §13.2 affordance (ADR-037): present only while a confirmation is actually pending, so a
        // button can never appear for a command the chain did not gate.
        state?.confirmation?.let { prompt ->
            ConfirmationControls(prompt = prompt, onConfirm = onConfirm, onDeny = onDeny)
        }

        // Conversation surface — latest turns, bounded for glanceability.
        //
        // Rung 27 (ADR-046 D2): the device proof MEASURED this list at ZERO height on the
        // 792dp automotive screen — the fixed chrome below it (input row + the settings card)
        // consumed every pixel the `weight(1f)` had to hand out, so the newest turn was not
        // even composed. Two changes come from that finding: the settings card was made
        // compact (see [MemoryControlSection]) and the list now anchors on the NEWEST turn,
        // because a driver looking for a fraction of a second must see the reply that just
        // happened, not the top of the oldest card.
        val listState = rememberLazyListState()
        LaunchedEffect(state?.conversation?.size) {
            val newest = (state?.conversation?.size ?: 0) - 1
            // scrollToItem, not animateScrollToItem: the anchor must be DETERMINISTIC for
            // the rung-27 proof (no animation left in flight when the assertion reads the
            // tree), and a driver looking for a moment does not need a glide to read.
            if (newest >= 0) listState.scrollToItem(newest)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state?.conversation ?: emptyList()) { turn ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("» " + turn.utterance, style = MaterialTheme.typography.titleMedium)
                        Text(
                            turn.reply.text,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }

        // Push-to-talk (ADR-045): the mic control beside the text input. The status label is
        // stated, never swallowed — "no microphone bound" and "no speech detected" are
        // different driver-facing facts and must not collapse into silence.
        pushToTalkStatusLabel?.let { label ->
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }

        // Text input this sprint (voice capture on-device is a later rung — ADR-029 D4).
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onPushToTalk,
                modifier = Modifier.heightIn(min = 76.dp),
            ) {
                Text("Mic")
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                label = { Text("Ask the car…") },
                singleLine = true,
            )
            Button(
                onClick = {
                    if (input.isNotBlank()) {
                        onSend(input.trim())
                        input = ""
                    }
                },
                modifier = Modifier.padding(top = 4.dp).heightIn(min = 76.dp),
            ) {
                Text("Send")
            }
        }

        MemoryControlSection(
            scopes = state?.memoryPersistence ?: emptyList(),
            storedTurns = state?.storedTurns ?: 0,
            writeFailure = state?.memoryWriteFailure,
            onToggle = onTogglePersistence,
            onClear = onClearConversation,
        )
    }
}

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
private fun MemoryControlSection(
    scopes: List<UiMemoryScope>,
    storedTurns: Int,
    writeFailure: UiMemoryWriteFailure?,
    onToggle: (MemoryStoreId, Boolean) -> Unit,
    onClear: () -> Unit,
) {
    if (scopes.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            // Rung 27 (ADR-046 D2): the title and Clear share a row, and the switches below
            // share ONE row — not three stacked rows. The stacked form alone measured ~230px
            // of this 620px screen in the device proof and left the conversation list with
            // zero height. The 76dp targets stay: the change is layout, not touch size.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Memory persistence — what this car may record",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onClear,
                    modifier = Modifier.heightIn(min = 76.dp),
                ) {
                    Text("Clear stored memory")
                }
            }
            Text(
                "Stored turns: " + storedTurns,
                style = MaterialTheme.typography.bodySmall,
            )
            // A failed store write does not fail the turn (the command already ran and its
            // verification is the success authority), so it must be visible here instead —
            // otherwise "the count stopped going up" is the only hint that recording broke.
            writeFailure?.let { failure ->
                Text(
                    "Last turn was not stored (" + failure.speaker + ", " + failure.cause + ").",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                scopes.forEach { scope ->
                    Column(modifier = Modifier.weight(1f)) {
                        Text(scope.label, style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = scope.allowed,
                            onCheckedChange = { allowed -> onToggle(scope.store, allowed) },
                        )
                    }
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
) {
    if (error == null && writeFailure == null) return
    Card(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            error?.let { failure ->
                Text(
                    memoryErrorLabel(failure),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                if (failure.recoverable) {
                    Button(
                        onClick = onResetMemory,
                        modifier = Modifier.padding(top = 8.dp).heightIn(min = 76.dp),
                    ) {
                        Text("Erase stored memory and restart")
                    }
                }
            }
            writeFailure?.let { failure ->
                Text(
                    "Not saved: " + failure.speaker.lowercase() + " turn (" + failure.cause + ")",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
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
    Card(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                confirmationPromptLabel(prompt),
                style = MaterialTheme.typography.titleSmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f).heightIn(min = 76.dp),
                ) {
                    Text("Yes")
                }
                Button(
                    onClick = onDeny,
                    modifier = Modifier.weight(1f).heightIn(min = 76.dp),
                ) {
                    Text("No")
                }
            }
        }
    }
}

/**
 * The response-language indicator's LABEL, as a pure function — outside Compose so it is
 * unit-testable without a UI harness, like [verificationBadgeLabel].
 *
 * Before the first turn there is nothing to report, and it says exactly that instead of naming a
 * register the pipeline has not chosen yet (§29: the request's register first, then the
 * conversation's, then the fallback).
 */
internal fun languageIndicatorLabel(state: UiScreenState?): String {
    val language = state?.conversation?.lastOrNull()?.reply?.language
        ?: return "LANGUAGE — auto (no turn yet)"
    return "LANGUAGE — " + when (language) {
        Language.EN -> "English"
        Language.ROMAN_UR -> "Roman Urdu"
        Language.UR_SCRIPT -> "Urdu"
        Language.MIXED -> "Mixed"
    }
}

/**
 * The push-to-talk status label, as a pure function — outside Compose so it is unit-testable
 * without a UI harness, like [verificationBadgeLabel].
 *
 * The rule this exists to pin: an error is STATED, "no speech" is STATED as a normal outcome
 * (not an error), and a voiced reply renders NO status line — the reply itself is the visible
 * outcome, and a stale failure must never outlive the success that followed it.
 */
internal fun pushToTalkStatusLabel(outcome: UiPushToTalkOutcome?): String? = when {
    outcome == null -> null
    outcome.errorLabel != null -> "MIC — " + outcome.errorLabel
    outcome.reply != null -> null
    else -> "MIC — no speech detected"
}

/** What the driver is being asked to confirm — the tool and its arguments, never the token. */
internal fun confirmationPromptLabel(prompt: UiConfirmationPrompt): String =
    "Confirm: " + prompt.toolName + " (" + prompt.argumentsSummary + ")"

/** The read-failure wording. The cause is an exception CLASS name, never a message (§22). */
internal fun memoryErrorLabel(error: UiMemoryError): String =
    "Stored memory could not be read (" + error.cause + ") — persistence is off"

/**
 * The verification badge's LABEL, as a pure function — deliberately outside Compose so the
 * ADR-017 / spec §8 caveat rule is unit-testable without a UI harness (see
 * `VerificationBadgeLabelTest`).
 *
 * The rule this exists to pin: `UiCommandOutcome.verified` is `claimed`, which
 * `licensesSuccessClaim` makes true for `MATCHED` **and** `CLOSE_MATCH`
 * (`VerificationEngine.kt:98-99`). Using `verified` as an unqualified-success test is
 * therefore a footgun — it rendered a close match as plain "VERIFIED" on this very surface
 * before the Sprint 16 guardian audit caught it. Only `MATCHED` may wear unqualified success
 * wording; `CLOSE_MATCH` carries the Phase 0.3 §15.5 caveat.
 */
internal fun verificationBadgeLabel(outcome: UiCommandOutcome?): String = when (outcome) {
    null -> "no command yet"
    is UiCommandOutcome.VerifiedOutcome -> when (outcome.state) {
        // ADR-017 / spec §8: only MATCHED licenses unqualified success wording.
        VerificationState.MATCHED ->
            "VERIFIED — target " + outcome.target +
                (outcome.observed?.let { " · observed " + it } ?: "")
        // Phase 0.3 §15.5: CLOSE_MATCH licenses a claim but MUST be worded as a caveat.
        // The badge is the label the driver actually reads, so the caveat lives here too.
        VerificationState.CLOSE_MATCH ->
            "CLOSE MATCH — requested " + outcome.target +
                (outcome.observed?.let { " · observed " + it } ?: "") +
                " (close, not exact)"
        else -> "MISMATCH/FAILED — " + outcome.state
    }
    UiCommandOutcome.UnverifiedOutcome -> "UNVERIFIED"
    UiCommandOutcome.DeniedOutcome -> "DENIED"
    UiCommandOutcome.ConfirmationOutcome -> "CONFIRMATION REQUIRED"
    UiCommandOutcome.RefusedOutcome -> "REFUSED"
    is UiCommandOutcome.ReadOutcome -> "READ — " + outcome.observed
}

@Composable
private fun VerificationBadge(outcome: UiCommandOutcome?) {
    val label = verificationBadgeLabel(outcome)
    val color = when {
        outcome == null -> MaterialTheme.colorScheme.outline
        // A caveat is not a failure, but it must not wear the success colour either.
        outcome is UiCommandOutcome.VerifiedOutcome &&
            outcome.state == VerificationState.CLOSE_MATCH -> MaterialTheme.colorScheme.tertiary
        outcome.verified -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = color,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}
