package com.aurocopilot.app

import com.aurocopilot.agent.conversation.TurnDecider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.domain.Language
import com.aurocopilot.tooling.CommandResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * ADR-123: analytics QUESTIONS are answered by the real closed matcher before the intent model, and a
 * command never is. The model here counts its calls and, like gemma on set 5, answers every analytics
 * question with a state read — the case ADR-087 D3's post-model redirect covered at the cost of a decode.
 */
class AnalyticsPreRouteTest {

    private val stateRead = """{"intent":"get_vehicle_state","requestedTool":"get_vehicle_state",""" +
        """"target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{}}"""

    private val fanThree = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
        """"target":"HVAC","confidence":0.9,"language":"UR_SCRIPT","arguments":{"speed":3.0}}"""

    private var modelCalls = 0

    private fun graph(parser: Boolean = true, reply: (String) -> String) = AuroCopilotGraph(
        deterministicCommands = parser,
        slmOverride = OnDeviceLlmInference { prompt -> modelCalls++; reply(prompt) },
        modelScript = emptyMap(),
        enableAnalytics = true,
    )

    @Test
    fun `the two measured analytics questions are answered without a model decode`() {
        val g = graph { stateRead }
        listOf(
            "what was my average speed on the last trip" to Language.EN,
            "pichle safar ka average speed kya tha" to Language.ROMAN_UR,
        ).forEach { (question, language) ->
            val outcome = g.textTurns.process(g.textTurns.openSession(), question, language)
            assertEquals("AVERAGE_SPEED", assertNotNull(outcome.analytics, question).queryKind, question)
            assertNull(outcome.result, "$question: an analytics answer runs no command")
            assertNull(outcome.groupRead, "$question: and no state read")
        }
        assertEquals(0, modelCalls, "neither question may wait on the model")
    }

    @Test
    fun `an Urdu fan command whose words the matcher would read as speed still reaches the model`() {
        // "رفتار" is a CURRENT_SPEED keyword and the matcher's control guard has no "کر دے": without the
        // shape gate this command would be answered with the car's speed.
        val g = graph(parser = false) { fanThree } // ADR-127: the shape gate is what this proves
        val outcome = g.textTurns.process(g.textTurns.openSession(), "پنکھے کی رفتار تین کر دے", Language.UR_SCRIPT)
        assertNull(outcome.analytics, outcome.response.text)
        assertIs<CommandResult.Verified>(outcome.result, outcome.response.text)
        assertEquals(1, modelCalls)
    }

    /**
     * Guardian B1: commands that carry neither a digit nor a listed verb form. Each one, through the
     * real matcher, used to be answered with the car's CURRENT_SPEED instead of reaching the model.
     */
    @Test
    fun `fan commands without a digit or a listed verb still reach the model`() {
        val g = graph { fanThree }
        for (
            said in listOf(
                "پنکھے کی اسپیڈ بڑھائیں",
                // Guardian re-audit: no control word from any list, yet a fan command.
                "hawa ki raftar halki rakhein", "فن کی رفتار ہلکی رکھیں", "gaari thandi rakho",
                // Guardian third pass: polite requests whose target no noun list names.
                "کیا آپ ہوا کی اسپیڈ کم کر سکتے ہیں", "kya aap hava ki raftar kam kar sakte hain",
            )
        ) {
            val before = modelCalls
            val outcome = g.textTurns.process(g.textTurns.openSession(), said, Language.UR_SCRIPT)
            assertNull(outcome.analytics, "$said: ${outcome.response.text}")
            assertEquals(before + 1, modelCalls, "$said must reach the model")
        }
        // ACR-R1: relative commands on the relative leg's tables are decided before the model, never by analytics.
        for (said in listOf("پنکھے کی رفتار بڑھائیں", "pankhe ki raftar barha dein")) {
            val before = modelCalls
            val outcome = g.textTurns.process(g.textTurns.openSession(), said, Language.UR_SCRIPT)
            assertNull(outcome.analytics, "$said: ${outcome.response.text}")
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, said)
            assertEquals(before, modelCalls, said)
        }
    }

    /**
     * ADR-125, through the real graph on the TYPED path, which has no confirmation. CI run 41288205277,
     * mix-cmd-fan at 15 dB: the model invented speed 0 for "فن سپیٹ ٹین کر دو". The turn now asks for
     * clarification, and the fan does not move.
     */
    @Test
    fun `a model-invented fan speed is refused on the typed path and nothing changes`() {
        val invented = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
            """"target":"HVAC","confidence":0.9,"language":"UR_SCRIPT","arguments":{"speed":5.0}}"""
        val g = graph { invented }
        val before = g.adapter.getProperty("HVAC_FAN_CONTROL")
        val outcome = g.textTurns.process(g.textTurns.openSession(), "فن سپیٹ ٹین کر دو", Language.UR_SCRIPT)
        assertNull(outcome.result, outcome.response.text)
        // The clarification itself, so a decode failure on the way could not pass this test.
        assertEquals(com.aurocopilot.domain.ResponseMode.ASK_CLARIFICATION, outcome.response.mode, outcome.response.text)
        // ADR-126: it asks for the number, in the driver's register, not "please be clearer".
        assertEquals("پنکھا کس نمبر پر کروں؟ ایسے کہیے: fan speed 3 کر دو۔", outcome.response.text)
        assertEquals(before, g.adapter.getProperty("HVAC_FAN_CONTROL"))
        assertEquals(1, modelCalls)
    }

    /** ADR-126 through the real graph, typed: nothing moves, whatever the model decodes. */
    @Test
    fun `a model that reads a negation, a question or a different number as a write changes nothing`() {
        val off = """{"intent":"set_hvac_power","requestedTool":"set_hvac_power",""" +
            """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"power":false}}"""
        val five = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
            """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":5.0}}"""
        val g = graph(parser = false) { prompt -> if ("fan 3" in prompt) five else off } // ADR-127: the validator is what this proves
        val power = g.adapter.getProperty("HVAC_POWER_CONTROL")
        val fan = g.adapter.getProperty("HVAC_FAN_CONTROL")
        for (said in listOf("AC band mat karo", "اے سی بند مت کرو", "is the ac off?", "fan 3")) {
            val outcome = g.textTurns.process(g.textTurns.openSession(), said, Language.EN)
            assertNull(outcome.result, "$said: ${outcome.response.text}")
            assertEquals(power, g.adapter.getProperty("HVAC_POWER_CONTROL"), said)
            assertEquals(fan, g.adapter.getProperty("HVAC_FAN_CONTROL"), said)
        }
        val negated = g.textTurns.process(g.textTurns.openSession(), "AC band mat karo", Language.EN)
        assertEquals("I didn't change anything. To make a change, say it like \"fan speed 3\".", negated.response.text)
        val asked = g.textTurns.process(g.textTurns.openSession(), "fan 3", Language.EN)
        assertEquals("What number should the fan be? Say it like \"fan speed 3\".", asked.response.text)
    }

    @Test
    fun `speed up the fan is a command, not a speed question`() {
        val fan = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
            """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":4.0}}"""
        val g = graph { fan }
        val outcome = g.textTurns.process(g.textTurns.openSession(), "speed up the fan", Language.EN)
        assertNull(outcome.analytics, outcome.response.text)
        // ACR-R1: the relative leg decides it (one fan step from the reading), before the model.
        assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, outcome.response.text)
        assertEquals("set_fan_speed", outcome.toolName)
        assertEquals(0, modelCalls)
    }
}
