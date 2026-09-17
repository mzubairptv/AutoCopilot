package com.aurocopilot.aaos

import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.ui.UiConfirmationPrompt
import com.aurocopilot.ui.UiConversationTurn
import com.aurocopilot.ui.UiMemoryError
import com.aurocopilot.ui.UiReply
import com.aurocopilot.ui.UiScreenState
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Rung 21's remaining half (ADR-037): the LABELS the driver reads.
 *
 * These live outside Compose on purpose — the same reason [verificationBadgeLabel] does — so the
 * wording rules are testable without a UI harness. What they pin:
 *
 *  - The language indicator reports the register the pipeline actually chose (the last reply's),
 *    and says "no turn yet" rather than naming a default before anything has been answered (§29's
 *    priority is request → conversation → fallback, so guessing here would be a claim).
 *  - The confirmation prompt names the TOOL and its arguments. It cannot carry the correlation
 *    token: [UiConfirmationPrompt] has no field for one, which is what makes the accept/deny
 *    buttons an affordance rather than an approval channel (ADR-027's one §13.2 authority).
 *  - The memory error names an exception CLASS, never a message.
 */
class ConfirmationAndLanguageLabelTest {

    private fun state(language: Language?): UiScreenState = UiScreenState(
        conversation = language?.let {
            listOf(
                UiConversationTurn(
                    utterance = "turn on the ac",
                    reply = UiReply(text = "AC on ho gaya", language = it, mode = ResponseMode.CONFIRM_RESULT),
                ),
            )
        } ?: emptyList(),
        lastOutcome = null,
    )

    @Test
    fun `before any turn the indicator says so instead of naming a register`() {
        assertEquals("LANGUAGE — auto (no turn yet)", languageIndicatorLabel(null))
        assertEquals("LANGUAGE — auto (no turn yet)", languageIndicatorLabel(state(language = null)))
    }

    @Test
    fun `the indicator reports the register the last reply was rendered in`() {
        assertEquals("LANGUAGE — English", languageIndicatorLabel(state(Language.EN)))
        assertEquals("LANGUAGE — Roman Urdu", languageIndicatorLabel(state(Language.ROMAN_UR)))
        assertEquals("LANGUAGE — Urdu", languageIndicatorLabel(state(Language.UR_SCRIPT)))
        assertEquals("LANGUAGE — Mixed", languageIndicatorLabel(state(Language.MIXED)))
    }

    @Test
    fun `the confirmation prompt names the tool and its arguments`() {
        val label = confirmationPromptLabel(
            UiConfirmationPrompt(toolName = "set_hvac_temperature", argumentsSummary = "temperature=24.0"),
        )
        assertEquals("Confirm: set_hvac_temperature (temperature=24.0)", label)
    }

    @Test
    fun `the memory read failure names the class and states that persistence is off`() {
        val label = memoryErrorLabel(UiMemoryError(cause = "MemorySnapshotFormatException", recoverable = true))
        assertEquals(
            "Stored memory could not be read (MemorySnapshotFormatException) — persistence is off",
            label,
        )
    }
}
