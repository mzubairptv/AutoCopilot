package com.aurocopilot.aaos

import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.ui.HandsFreePhase
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.theme.AuroColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR-166: the horizon's one rule. What is lit, in which order, and that the words are always there. */
class CopilotPresenceTest {

    private fun verified(state: VerificationState, claimed: Boolean, capability: String? = "HVAC_TEMPERATURE_CONTROL") =
        UiCommandOutcome.VerifiedOutcome(state, claimed, "22 °C", "21.5 °C", capability)

    private val matched = verified(VerificationState.MATCHED, claimed = true)
    private val close = verified(VerificationState.CLOSE_MATCH, claimed = false)

    private val outcomes: List<UiCommandOutcome?> = listOf(
        null, matched, close, UiCommandOutcome.UnverifiedOutcome, UiCommandOutcome.ConfirmationOutcome, UiCommandOutcome.RefusedOutcome,
        UiCommandOutcome.ReadOutcome("vehicle-state", "22 °C"), UiCommandOutcome.DeniedOutcome(null),
    ) + DenyReason.entries.map { UiCommandOutcome.DeniedOutcome(it) } + VerificationState.entries.map { verified(it, claimed = it == VerificationState.MATCHED) }

    private fun presence(
        outcome: UiCommandOutcome? = null,
        asking: Boolean = false,
        started: Boolean = true,
        phase: UiTurnPhase = UiTurnPhase.IDLE,
        failed: Boolean = false,
        handsFree: HandsFreePhase? = null,
        mic: LabelSpec? = null,
    ) = copilotPresence(outcome, asking, started, phase, 0, failed, handsFree, mic)

    private fun everyPresence(): List<CopilotPresence> = buildList {
        for (outcome in outcomes) for (asking in listOf(false, true)) for (started in listOf(false, true)) for (phase in UiTurnPhase.entries)
            for (failed in listOf(false, true)) for (handsFree in HandsFreePhase.entries + null) for (mic in listOf(null, LabelSpec(R.string.shell_mic_no_speech)))
                add(presence(outcome, asking, started, phase, failed, handsFree, mic))
    }

    /** Audit A1: "AC 22" is confirmed, then "AC 24" is not heard by the engine. The green "22 °C" must go. */
    @Test
    fun `a failed press clears the last result and a silent one leaves it`() {
        val shown = com.aurocopilot.tooling.CommandResult.ReadResult(java.util.UUID.randomUUID(), com.aurocopilot.domain.Value.NumberValue(22.0))
        fun press(noSpeech: Boolean = false, error: String? = null, newTurn: Boolean = true) =
            com.aurocopilot.ui.UiPushToTalkOutcome(reply = null, utteranceText = null, noSpeech = noSpeech, errorLabel = error, newTurn = newTurn)
        assertEquals(shown, resultAfterSpokenTurn(press(noSpeech = true), shown))
        assertEquals(shown, resultAfterSpokenTurn(press(newTurn = false), shown))
        assertNull(resultAfterSpokenTurn(press(error = com.aurocopilot.ui.UiPushToTalkOutcome.RECOGNITION_FAILED), shown))
        assertNull(resultAfterSpokenTurn(press(error = "IllegalStateException"), shown))
    }

    @Test
    fun `the strip always says something`() {
        everyPresence().forEach { assertTrue(it.activity != null || it.result != null, "$it") }
    }

    @Test
    fun `green needs a claim the car confirmed, and nothing else ever wears it`() {
        for (outcome in outcomes) {
            val shown = presence(outcome)
            val licensed = outcome is UiCommandOutcome.VerifiedOutcome && outcome.claimed && outcome.state == VerificationState.MATCHED
            assertEquals(licensed, shown.light == HorizonLight.VERIFIED, "$outcome")
            assertEquals(licensed, shown.cabinVerified, "$outcome")
        }
        HorizonLight.entries.filter { it != HorizonLight.VERIFIED }.forEach {
            assertFalse(AuroColors.Verified in horizonColors(it).toList(), "$it is green")
        }
    }

    @Test
    fun `a close match is amber and leaves the cabin dark`() {
        val shown = presence(close)
        assertEquals(HorizonLight.CAVEAT, shown.light)
        assertFalse(shown.cabinVerified)
        assertEquals(AuroColors.Caveat, horizonColors(shown.light).first)
    }

    @Test
    fun `only a command inside the cabin lights the cabin`() {
        listOf("HVAC_TEMPERATURE_CONTROL", "HVAC_POWER_CONTROL", "HVAC_FAN_CONTROL", "AUDIO_VOLUME_CONTROL").forEach {
            assertTrue(presence(verified(VerificationState.MATCHED, true, it)).cabinVerified, it)
        }
        listOf(null, "SOMETHING_ELSE").forEach { assertFalse(presence(verified(VerificationState.MATCHED, true, it)).cabinVerified, "$it") }
    }

    @Test
    fun `every command the catalog can write has its part of the car drawn`() {
        val writes = com.aurocopilot.tooling.MvpToolCatalog.ALL.filter { it.name.startsWith("set_") }.mapNotNull { it.capability }
        assertTrue(writes.isNotEmpty())
        writes.forEach { assertTrue(presence(verified(VerificationState.MATCHED, true, it)).cabinVerified, "$it lights nothing") }
    }

    @Test
    fun `a waiting question comes before listening, and listening before the last result`() {
        val asking = presence(UiCommandOutcome.ConfirmationOutcome, asking = true, handsFree = HandsFreePhase.LISTENING)
        assertEquals(HorizonLight.ASKING, asking.light)
        assertEquals(R.string.shell_verify_confirmation, asking.result?.id)
        assertEquals(R.string.shell_voice_listening, asking.activity?.id)

        val listening = presence(matched, handsFree = HandsFreePhase.LISTENING)
        assertEquals(HorizonLight.WORKING, listening.light)
        // The last result stays readable beside it, in its own colour, with the cabin still lit.
        assertEquals(R.string.shell_verify_matched, listening.result?.id)
        assertEquals(HorizonLight.VERIFIED, listening.resultLight)
        assertTrue(listening.cabinVerified)
    }

    @Test
    fun `while a request is worked on, the previous command's result is gone`() {
        val shown = presence(matched, phase = UiTurnPhase.IN_FLIGHT)
        assertEquals(HorizonLight.WORKING, shown.light)
        assertNull(shown.result)
        assertFalse(shown.cabinVerified)
        assertNotNull(shown.activity)
    }

    @Test
    fun `a failure is red only while no newer command has a result`() {
        assertEquals(HorizonLight.FAILED, presence(failed = true).light)
        assertEquals(R.string.shell_presence_failed, presence(failed = true).result?.id)
        // The notice itself stays until dismissed; the strip reports the newer command.
        assertEquals(HorizonLight.VERIFIED, presence(matched, failed = true).light)
    }

    @Test
    fun `no command yet is said only before the first exchange`() {
        assertEquals(R.string.shell_verify_none, presence(started = false).result?.id)
        assertEquals(R.string.shell_presence_no_result, presence(started = true).result?.id)
    }

    @Test
    fun `a number and its unit stay on one line, and in order inside Urdu`() {
        assertEquals("گاڑی نے تصدیق کی: \u206622\u00A0°C\u2069", isolateUnits("گاڑی نے تصدیق کی: 22 °C"))
        assertEquals("\u2066-3.5\u00A0°C\u2069 اور \u2066412\u00A0km\u2069", isolateUnits("-3.5 °C اور 412 km"))
        assertEquals("آواز 40 ہے", isolateUnits("آواز 40 ہے"))
        assertEquals("ہو گیا 24 Cars", isolateUnits("ہو گیا 24 Cars"))
        assertEquals("Confirmed by the car: 22\u00A0°C", isolateUnits("Confirmed by the car: 22 °C"))
    }
}
