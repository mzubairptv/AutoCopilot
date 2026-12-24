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

    /** ADR-127 (guardian F2): the rest of this file is parser-decided, so the model's own decode is proved here. */
    @Test
    fun `a spoken write the MODEL decoded still asks first`() {
        val g = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), clock = { now }, deterministicCommands = false)
        val before = temperature(g)
        val asked = g.voiceTurns.process(g.voiceTurns.openSession(), "set the temperature to 20", confidence = 0.95f, language = Language.EN)
        assertEquals(com.aurocopilot.agent.conversation.TurnDecider.MODEL, asked.decidedBy)
        assertNotNull(asked.pendingConfirmation, asked.response.text)
        assertEquals(before, temperature(g))
    }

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

    // ---- ACR-S1 (ADR-117): only a CALIBRATED confidence at or above its measured gate waives ----

    @Test
    fun `an uncalibrated 0_99 still asks`() {
        val g = graph()
        val asked = g.voiceTurns.process(g.voiceTurns.openSession(), "set the temperature to 20", confidence = 0.99f, language = Language.EN)
        assertIs<CommandResult.ConfirmationRequired>(asked.result)
    }

    @Test
    fun `a calibrated confidence at or above its gate executes directly`() {
        val g = graph()
        val direct = g.voiceTurns.process(
            g.voiceTurns.openSession(), "set the temperature to 20",
            confidence = 0.97f, language = Language.EN, calibratedWriteGate = 0.95f,
        )
        assertIs<CommandResult.Verified>(direct.result, direct.response.text)
        assertNull(direct.pendingConfirmation)
        assertEquals(Value.NumberValue(20.0), temperature(g))
    }

    @Test
    fun `a calibrated confidence below its gate asks`() {
        val g = graph()
        val before = temperature(g)
        val asked = g.voiceTurns.process(
            g.voiceTurns.openSession(), "set the temperature to 20",
            confidence = 0.90f, language = Language.EN, calibratedWriteGate = 0.95f,
        )
        assertIs<CommandResult.ConfirmationRequired>(asked.result)
        assertEquals(before, temperature(g))
    }

    @Test
    fun `no reported confidence asks, and is not a repeat request`() {
        val g = graph()
        val asked = g.voiceTurns.process(g.voiceTurns.openSession(), "set the temperature to 20", confidence = null, language = Language.EN)
        // Heard (not "say that again"), so the turn runs — and a write still confirms.
        assertIs<CommandResult.ConfirmationRequired>(asked.result, asked.response.text)
        assertEquals("Set the temperature to 20? Say yes or no.", asked.response.text)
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

    // ---- ADR-155: a spoken "jee" alone asks again (whisper has heard "jee nahin" as "jee") ----

    @Test
    fun `a spoken jee alone asks again, changes nothing, and keeps the question open`() {
        val g = graph()
        val before = temperature(g)
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, DemoUtterances.UR_SET_TEMP_22, confidence = 0.95f, language = Language.UR_SCRIPT)
        val pending = assertNotNull(asked.pendingConfirmation, asked.response.text)

        val again = g.voiceTurns.processConfirmation(session, "جی۔", confidence = 0.95f, pending = pending, language = Language.UR_SCRIPT)

        assertNull(again.result)
        assertEquals("صرف \"جی\" سنائی دیا۔ ابھی کچھ نہیں بدلا۔ \"جی ہاں\" یا \"نہیں\" کہیے۔", again.response.text)
        assertEquals(pending, again.pendingConfirmation, "the same question stays open")
        assertEquals(before, temperature(g), "nothing executed on a bare jee")

        val answered = g.voiceTurns.processConfirmation(session, "جی ہاں", confidence = 0.95f, pending = again.pendingConfirmation!!, language = Language.UR_SCRIPT)
        assertIs<CommandResult.Verified>(answered.result, answered.response.text)
        assertEquals(Value.NumberValue(22.0), temperature(g))
    }

    @Test
    fun `a spoken ji in Roman Urdu or English asks again in that register`() {
        val g = graph()
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, DemoUtterances.RU_SET_TEMP_22, confidence = 0.95f, language = Language.ROMAN_UR)
        val roman = g.voiceTurns.processConfirmation(session, "Ji.", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.ROMAN_UR)
        assertEquals("Sirf \"ji\" sunai diya. Abhi kuch nahi badla. \"Ji haan\" ya \"nahin\" kahiye.", roman.response.text)
        val english = g.voiceTurns.processConfirmation(session, "ji", confidence = 0.95f, pending = roman.pendingConfirmation!!, language = Language.EN)
        assertEquals("I only heard \"jee\". Nothing has changed yet. Please say \"yes\" or \"no\".", english.response.text)
        assertNull(english.result)
    }

    @Test
    fun `a spoken jee nahin still cancels`() {
        val g = graph()
        val before = temperature(g)
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, DemoUtterances.UR_SET_TEMP_22, confidence = 0.95f, language = Language.UR_SCRIPT)
        val answered = g.voiceTurns.processConfirmation(session, "جی نہیں", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.UR_SCRIPT)
        assertNull(answered.result)
        assertNull(answered.pendingConfirmation)
        assertEquals(before, temperature(g))
    }

    @Test
    fun `a typed jee still confirms, because nothing was misheard`() {
        val g = graph()
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, DemoUtterances.UR_SET_TEMP_22, confidence = 0.95f, language = Language.UR_SCRIPT)
        val typed = g.textTurns.processConfirmation(session, "جی", asked.pendingConfirmation!!, Language.UR_SCRIPT)
        assertIs<CommandResult.Verified>(typed.result, typed.response.text)
        assertEquals(Value.NumberValue(22.0), temperature(g))
    }
}
