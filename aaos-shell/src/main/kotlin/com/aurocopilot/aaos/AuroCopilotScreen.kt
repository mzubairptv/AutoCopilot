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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiScreenState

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
) {
    var input by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {

        // Verification badge of the last command (the L1 "verification result" contract).
        VerificationBadge(state?.lastOutcome)

        // Conversation surface — latest turns, bounded for glanceability.
        LazyColumn(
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

        // Text input this sprint (voice capture on-device is a later rung — ADR-029 D4).
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
    }
}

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
