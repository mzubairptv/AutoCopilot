package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.demo.DemoUtterances
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.CommandResult
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * ADR-112 (S1): a write that came from VOICE asks before it acts, and the question states the value
 * that was heard — so a misheard "20" for "22" is caught by the driver, not executed. "Yes" runs the
 * full chain (verified); "no" changes nothing. Typed commands are unchanged and execute directly.
 * Driven through the composition root's real voice and text processors.
 */
class SpokenWriteConfirmationTest {

    private val now = Instant.parse("2026-10-28T08:00:00Z")

    private fun graph() = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), clock = { now })

    private fun temperature(g: AuroCopilotGraph) = g.adapter.getProperty("HVAC_TEMPERATURE_CONTROL")

    @Test
    fun `a misheard 20 asks before acting and states the value it heard`() {
        val g = graph()
        val before = temperature(g)
        val session = g.voiceTurns.openSession()

        // The driver said "22"; the recognizer heard "20" — with a confidence well above the gate.
        val asked = g.voiceTurns.process(session, "set the temperature to 20", confidence = 0.95f, language = Language.EN)

        assertIs<CommandResult.ConfirmationRequired>(asked.result)
        assertNotNull(asked.pendingConfirmation)
        assertEquals("Set the temperature to 20? Say yes or no.", asked.response.text)
        assertEquals(before, temperature(g), "nothing executed before the answer")
    }

    @Test
    fun `yes executes the heard value through the full chain`() {
        val g = graph()
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, "set the temperature to 20", confidence = 0.95f, language = Language.EN)

        val answered = g.voiceTurns.processConfirmation(session, "yes", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.EN)

        assertIs<CommandResult.Verified>(answered.result, answered.response.text)
        assertEquals(Value.NumberValue(20.0), temperature(g))
    }

    @Test
    fun `no changes nothing`() {
        val g = graph()
        val before = temperature(g)
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, "set the temperature to 20", confidence = 0.95f, language = Language.EN)

        val answered = g.voiceTurns.processConfirmation(session, "no", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.EN)

        assertNull(answered.result)
        assertEquals("Alright, I cancelled that — nothing was changed.", answered.response.text)
        assertEquals(before, temperature(g))
    }

    @Test
    fun `the prompt is in the driver's register`() {
        val g = graph()
        val roman = g.voiceTurns.process(g.voiceTurns.openSession(), DemoUtterances.RU_SET_TEMP_22, confidence = 0.95f, language = Language.ROMAN_UR)
        assertEquals("Temperature 22 kar doon? Haan ya nahi kahiye.", roman.response.text)
        val urdu = g.voiceTurns.process(g.voiceTurns.openSession(), DemoUtterances.UR_SET_TEMP_22, confidence = 0.95f, language = Language.UR_SCRIPT)
        assertEquals("درجہ حرارت 22 کر دوں؟ ہاں یا نہیں کہیے۔", urdu.response.text)
    }

    @Test
    fun `a typed command still executes directly`() {
        val g = graph()
        val typed = g.textTurns.process(g.textTurns.openSession(), "set the temperature to 20", Language.EN)

        assertIs<CommandResult.Verified>(typed.result, typed.response.text)
        assertNull(typed.pendingConfirmation)
        assertEquals(Value.NumberValue(20.0), temperature(g))
    }

    @Test
    fun `a spoken read is answered without a question`() {
        val g = graph()
        val read = g.voiceTurns.process(g.voiceTurns.openSession(), "what is the hvac state", confidence = 0.95f, language = Language.EN)
        assertNull(read.pendingConfirmation, read.response.text)
    }
}
