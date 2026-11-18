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
import kotlin.test.assertNotEquals

/**
 * Rung 21's remaining half (ADR-037), P2 (ADR-049): the LABELS the driver reads.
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
 *
 * P2 moved the assertions from prose to `(id, args)`, which is what lets the same rules hold under
 * Urdu chrome — and let the language indicator drop its nested "the name of the language" string
 * argument, which could never have been translated.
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
        assertEquals(LabelSpec(R.string.shell_language_auto), languageIndicatorLabel(null))
        assertEquals(
            LabelSpec(R.string.shell_language_auto),
            languageIndicatorLabel(state(language = null)),
        )
    }

    @Test
    fun `the indicator reports the register the last reply was rendered in`() {
        assertEquals(R.string.shell_language_en, languageIndicatorLabel(state(Language.EN)).id)
        assertEquals(R.string.shell_language_roman_ur, languageIndicatorLabel(state(Language.ROMAN_UR)).id)
        assertEquals(R.string.shell_language_ur, languageIndicatorLabel(state(Language.UR_SCRIPT)).id)
        assertEquals(R.string.shell_language_mixed, languageIndicatorLabel(state(Language.MIXED)).id)
    }

    /**
     * P2 (ADR-049): the four registers resolve from four DISTINCT resources, and that is the
     * assertion the old prose version could not make. Roman Urdu and Urdu script used to be two
     * strings that happened to differ; a copy-pasted branch pointing both at one resource would
     * now be a test failure rather than a translation someone notices later.
     */
    @Test
    fun `every register resolves from its own resource`() {
        val ids = listOf(Language.EN, Language.ROMAN_UR, Language.UR_SCRIPT, Language.MIXED)
            .map { languageIndicatorLabel(state(it)).id }
        assertEquals(ids.size, ids.distinct().size, "each register needs its own name: $ids")
    }

    @Test
    fun `the confirmation prompt names the tool and its arguments`() {
        val spec = confirmationPromptLabel(
            UiConfirmationPrompt(toolName = "set_hvac_temperature", argumentsSummary = "temperature=24.0"),
        )
        assertEquals(R.string.shell_confirm_prompt, spec.id)
        assertEquals(listOf("set_hvac_temperature", "temperature=24.0"), spec.args)
    }

    /**
     * The prompt carries no token: `UiConfirmationPrompt` has no field for one, and this pins the
     * consequence — whatever the prompt renders is exactly the tool name and the argument summary,
     * so a correlation id could not reach the surface even by accident.
     */
    @Test
    fun `the prompt interpolates nothing beyond the tool and its arguments`() {
        val spec = confirmationPromptLabel(
            UiConfirmationPrompt(toolName = "set_hvac_power", argumentsSummary = "on=true"),
        )
        assertEquals(2, spec.args.size)
        assertNotEquals(
            R.string.shell_confirm_yes,
            spec.id,
            "the prompt is display-only and is not the approval itself",
        )
    }

    @Test
    fun `the memory read failure names the class and states that persistence is off`() {
        val spec = memoryErrorLabel(
            UiMemoryError(cause = "MemorySnapshotFormatException", recoverable = true),
        )
        assertEquals(R.string.shell_memory_read_failed, spec.id)
        // The cause is the exception CLASS name (§22) — never a message, which could carry
        // stored user content.
        assertEquals(listOf("MemorySnapshotFormatException"), spec.args)
    }

    // ------------------------------------------------------------------ ADR-143: the prompt in words

    @Test
    fun `a catalog write is asked about in words, never by its tool id`() {
        fun label(capability: String, target: String? = null, on: Boolean? = null) = confirmationPromptLabel(
            UiConfirmationPrompt("tool", "raw", capability = capability, target = target, switchedOn = on),
        )
        assertEquals(LabelSpec(R.string.shell_confirm_set_temperature, listOf("20 °C")), label("HVAC_TEMPERATURE_CONTROL", "20 °C"))
        assertEquals(LabelSpec(R.string.shell_confirm_set_fan, listOf("3")), label("HVAC_FAN_CONTROL", "3"))
        assertEquals(LabelSpec(R.string.shell_confirm_set_volume, listOf("40")), label("AUDIO_VOLUME_CONTROL", "40"))
        assertEquals(LabelSpec(R.string.shell_confirm_climate_on), label("HVAC_POWER_CONTROL", on = true))
        assertEquals(LabelSpec(R.string.shell_confirm_climate_off), label("HVAC_POWER_CONTROL", on = false))
    }

    @Test
    fun `without a known capability and value the prompt keeps the raw tool and arguments`() {
        // No guessed name: a capability outside the table, or a value-less write, falls back to the raw form.
        assertEquals(R.string.shell_confirm_prompt, confirmationPromptLabel(UiConfirmationPrompt("x", "y", capability = "SEAT_HEAT", target = "2")).id)
        assertEquals(R.string.shell_confirm_prompt, confirmationPromptLabel(UiConfirmationPrompt("set_fan_speed", "speed=3", capability = "HVAC_FAN_CONTROL")).id)
        assertEquals(R.string.shell_confirm_prompt, confirmationPromptLabel(UiConfirmationPrompt("set_hvac_power", "on=true", capability = "HVAC_POWER_CONTROL")).id)
    }
}
