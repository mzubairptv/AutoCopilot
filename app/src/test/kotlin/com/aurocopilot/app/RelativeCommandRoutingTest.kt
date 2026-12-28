package com.aurocopilot.app

import com.aurocopilot.agent.conversation.TurnDecider
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-R1, through the real composition root: a relative command moves the setting one step from the vehicle's own
 * reading, with no model call, through the same chain an absolute one runs. The model here counts its calls and, where
 * it is asked, always answers with a guessed value, so a test can pass only if the relative leg decided.
 * Mock start values: volume 20, fan 0, temperature 22.
 */
class RelativeCommandRoutingTest {

    private var modelCalls = 0

    /** What the base Granite did on calibration (CI run 50830966815): a guessed absolute volume. */
    private val guessedVolume = """{"intent":"set_audio_volume","requestedTool":"set_audio_volume",""" +
        """"target":"AUDIO","confidence":0.9,"language":"ROMAN_UR","arguments":{"level":50}}"""

    private fun graph(adapter: VehicleAdapter = MockVehicleAdapter(), deterministicCommands: Boolean = true) = AuroCopilotGraph(
        adapter = adapter,
        slmOverride = OnDeviceLlmInference { _ -> modelCalls++; guessedVolume },
        modelScript = emptyMap(),
        deterministicCommands = deterministicCommands,
    )

    private fun AuroCopilotGraph.volume() = adapter.getProperty("AUDIO_VOLUME_CONTROL")
    private fun AuroCopilotGraph.fan() = adapter.getProperty("HVAC_FAN_CONTROL")
    private fun AuroCopilotGraph.temperature() = adapter.getProperty("HVAC_TEMPERATURE_CONTROL")

    private fun AuroCopilotGraph.typed(said: String) = textTurns.process(textTurns.openSession(), said)

    @Test
    fun `a typed relative command runs at once, one step from the reading, verified, with no model call`() {
        val g = graph()
        val quieter = g.typed("awaz thori kam kar do")
        assertIs<CommandResult.Verified>(quieter.result, quieter.response.text)
        assertEquals(Value.NumberValue(10.0), g.volume())
        assertEquals("set_audio_volume", quieter.toolName)
        assertEquals(TurnDecider.RULE_PARSER, quieter.decidedBy)
        assertEquals(Language.ROMAN_UR, quieter.response.language)

        val louder = g.typed("make the music louder")
        assertIs<CommandResult.Verified>(louder.result, louder.response.text)
        assertEquals(Value.NumberValue(20.0), g.volume(), "a second step starts from the new reading")

        assertIs<CommandResult.Verified>(g.typed("pankha tez kar do").result)
        assertEquals(Value.NumberValue(1.0), g.fan())
        val cooler = g.typed("AC thoda thanda karo")
        assertIs<CommandResult.Verified>(cooler.result, cooler.response.text)
        assertEquals(Value.NumberValue(21.0), g.temperature())
        val warmer = g.typed("ٹمپریچر تھوڑا بڑھا دو")
        assertIs<CommandResult.Verified>(warmer.result, warmer.response.text)
        assertEquals(Value.NumberValue(22.0), g.temperature())
        assertEquals(Language.UR_SCRIPT, warmer.response.language)
        assertEquals(0, modelCalls)
    }

    /** The device test's own rows (RelativeCommandDeviceTest), proven here first, on the JVM. */
    @Test
    fun `the device test's rows pass on the JVM`() {
        val g = graph()
        for ((said, expected) in listOf(
            "awaz thori kam kar do" to { x: AuroCopilotGraph -> x.volume() to 10.0 },
            "make the music louder" to { x: AuroCopilotGraph -> x.volume() to 20.0 },
            "پنکھا تیز کر دو" to { x: AuroCopilotGraph -> x.fan() to 1.0 },
            "اے سی ٹھنڈا کر دو" to { x: AuroCopilotGraph -> x.temperature() to 21.0 },
            "درجہ حرارت بڑھا دو" to { x: AuroCopilotGraph -> x.temperature() to 22.0 },
        )) {
            val outcome = g.typed(said)
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, said)
            assertIs<CommandResult.Verified>(outcome.result, "$said: ${outcome.response.text}")
            val (actual, value) = expected(g)
            assertEquals(Value.NumberValue(value), actual, said)
        }
        val spoken = graph()
        val session = spoken.voiceTurns.openSession()
        val asked = spoken.voiceTurns.process(session, "آواز تھوڑی کم کر دو", confidence = 0.95f, language = Language.UR_SCRIPT)
        assertIs<CommandResult.ConfirmationRequired>(asked.result, asked.response.text)
        assertTrue("10" in asked.response.text, asked.response.text)
        val answered = spoken.voiceTurns.processConfirmation(session, "ہاں", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.UR_SCRIPT)
        assertIs<CommandResult.Verified>(answered.result, answered.response.text)
        assertEquals(Value.NumberValue(10.0), spoken.volume())
        assertEquals(0, modelCalls)
    }

    @Test
    fun `at the end of the range nothing is written and the reply states the limit`() {
        val g = graph()
        assertIs<CommandResult.Verified>(g.typed("fan 7").result)
        val atTop = g.typed("pankha tez kar do")
        assertNull(atTop.result, "nothing ran")
        assertEquals(TurnResponder.AT_LIMIT.getValue("set_fan_speed").getValue(true).getValue(Language.ROMAN_UR).replace("{v}", "7"), atTop.response.text)
        assertEquals(Value.NumberValue(7.0), g.fan())
        assertEquals(TurnDecider.RULE_PARSER, atTop.decidedBy)

        assertIs<CommandResult.Verified>(g.typed("volume 0").result)
        val atBottom = g.typed("turn the volume down")
        assertNull(atBottom.result)
        assertTrue("0" in atBottom.response.text && "lowest" in atBottom.response.text, atBottom.response.text)
        assertEquals(Value.NumberValue(0.0), g.volume())
        assertEquals(0, modelCalls)
    }

    @Test
    fun `a strong word asks for the number, and nothing moves`() {
        val g = graph()
        for (said in listOf("volume bohat kam kar do", "make the music much louder", "آواز بہت کم کر دو")) {
            val outcome = g.typed(said)
            assertNull(outcome.result, said)
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, said)
            assertEquals(TurnResponder.VALUE_QUESTIONS.getValue("set_audio_volume").getValue(outcome.response.language), outcome.response.text, said)
        }
        assertEquals(Value.NumberValue(20.0), g.volume())
        assertEquals(0, modelCalls)
    }

    @Test
    fun `with no usable reading the driver is asked for the number, never the model`() {
        val mock = MockVehicleAdapter()
        val failingRead = object : VehicleAdapter by mock {
            override fun getVehicleState() = throw IllegalStateException("snapshot read failed")
        }
        val g = graph(adapter = failingRead)
        val outcome = g.typed("awaz thori kam kar do")
        assertNull(outcome.result)
        assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy)
        assertEquals(TurnResponder.VALUE_QUESTIONS.getValue("set_audio_volume").getValue(Language.ROMAN_UR), outcome.response.text)
        assertEquals(Value.NumberValue(20.0), mock.getProperty("AUDIO_VOLUME_CONTROL"))
        assertEquals(0, modelCalls)
    }

    @Test
    fun `a spoken relative command asks first, naming the computed number, and changes nothing until yes`() {
        val g = graph()
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, "awaz thori kam kar do", confidence = 0.95f, language = Language.ROMAN_UR)
        assertEquals(TurnDecider.RULE_PARSER, asked.decidedBy)
        assertIs<CommandResult.ConfirmationRequired>(asked.result, asked.response.text)
        assertTrue("10" in asked.response.text, asked.response.text)
        assertEquals(Value.NumberValue(20.0), g.volume())
        val answered = g.voiceTurns.processConfirmation(session, "haan", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.ROMAN_UR)
        assertIs<CommandResult.Verified>(answered.result, answered.response.text)
        assertEquals(Value.NumberValue(10.0), g.volume())
        assertEquals(0, modelCalls)
    }

    @Test
    fun `a relative command the leg declines reaches the model, and its guessed value is refused`() {
        val g = graph()
        // "shabash" is on no table, so the leg declines and the model guesses 50 (CI run 50830966815's base model did).
        val outcome = g.typed("shabash awaz thori kam kar do")
        assertEquals(1, modelCalls)
        assertNull(outcome.result, outcome.response.text)
        assertEquals(TurnResponder.VALUE_QUESTIONS.getValue("set_audio_volume").getValue(outcome.response.language), outcome.response.text)
        assertEquals(Value.NumberValue(20.0), g.volume())
    }

    @Test
    fun `with the rules switched off the model decides, and its guess is still refused`() {
        val g = graph(deterministicCommands = false)
        val outcome = g.typed("awaz thori kam kar do")
        assertEquals(1, modelCalls)
        assertEquals(TurnDecider.MODEL, outcome.decidedBy)
        assertNull(outcome.result)
        assertEquals(Value.NumberValue(20.0), g.volume())
    }
}
