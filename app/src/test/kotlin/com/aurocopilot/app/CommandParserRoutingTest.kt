package com.aurocopilot.app

import com.aurocopilot.agent.command.CommandPatternParser
import com.aurocopilot.agent.conversation.TurnDecider
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.app.eval.ChatEvalSet
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.tooling.CommandResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-F1 step 2 (ADR-127), through the real composition root: a claimed command is decided by rules with
 * no model call and runs the SAME chain a decoded one does; a declined turn makes exactly one model call.
 * The model here counts its calls and, where it is asked, always answers wrongly, so a test can pass only
 * if the parser decided.
 */
class CommandParserRoutingTest {

    private val wrongRead = """{"intent":"get_vehicle_state","requestedTool":"get_vehicle_state",""" +
        """"target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{}}"""

    private var modelCalls = 0

    private fun graph(reply: String = wrongRead) = AuroCopilotGraph(
        slmOverride = OnDeviceLlmInference { _ -> modelCalls++; reply },
        modelScript = emptyMap(),
    )

    private fun fan(g: AuroCopilotGraph) = g.adapter.getProperty("HVAC_FAN_CONTROL")

    @Test
    fun `the measured model miss is decided by the parser, typed, verified, with no model call`() {
        val g = graph()
        val outcome = g.textTurns.process(g.textTurns.openSession(), "پنکھے کی رفتار تین کر دے", Language.UR_SCRIPT)
        assertIs<CommandResult.Verified>(outcome.result, outcome.response.text)
        assertEquals(Value.NumberValue(3.0), fan(g))
        assertEquals("set_fan_speed", outcome.toolName)
        assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy)
        assertEquals(Language.UR_SCRIPT, outcome.response.language)
        assertEquals(0, modelCalls)
    }

    /** Guardian B1: the shell's text path passes no language, and the model path would have read it. */
    @Test
    fun `with no language supplied the reply and the intent follow the words`() {
        for ((said, register) in listOf(
            "AC band kar do" to Language.ROMAN_UR,
            "AC 22 pe kar do" to Language.ROMAN_UR,
            "pankhe ki speed 5 kar do" to Language.ROMAN_UR,
            "volume 30 kar do" to Language.ROMAN_UR,
            "اے سی بند کر دو" to Language.UR_SCRIPT,
            "فین 3 کر دو" to Language.UR_SCRIPT,
            "set the temperature to 24" to Language.EN,
            "fan 3" to Language.EN,
            // Re-audit: the normalizer erases all of these to digits and English words.
            "فین سپیڈ تین" to Language.UR_SCRIPT,
            "فن سپیٹ تین" to Language.UR_SCRIPT,
            "فین سپیڈ 3" to Language.UR_SCRIPT,
            "fan teen" to Language.ROMAN_UR,
            "volume das" to Language.ROMAN_UR,
            "AC bees" to Language.ROMAN_UR,
            "temperature bais" to Language.ROMAN_UR,
            "fan three" to Language.EN,
        )) {
            val g = graph()
            val outcome = g.textTurns.process(g.textTurns.openSession(), said)
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, said)
            assertEquals(register, outcome.response.language, "$said: ${outcome.response.text}")
            val turn = g.conversationManager.turn(outcome.turnId)
            assertNotNull(turn, said)
            assertNotNull(turn.intentId, "$said: the proposal is attached to its turn")
            assertNotNull(turn.completedAt, "$said: and the turn is finished")
        }
        assertEquals(0, modelCalls)
    }

    @Test
    fun `each tool in three registers is decided by the parser`() {
        for ((said, language) in listOf(
            "set the temperature to 24" to Language.EN,
            "temperature 24 pe set kar do" to Language.ROMAN_UR,
            "درجہ حرارت 24 کر دو" to Language.UR_SCRIPT,
            "volume 30 kar do" to Language.ROMAN_UR,
            "AC band kar do" to Language.ROMAN_UR,
            "اے سی بند کر دو" to Language.UR_SCRIPT,
        )) {
            val g = graph()
            val outcome = g.textTurns.process(g.textTurns.openSession(), said, language)
            assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy, said)
            assertIs<CommandResult.Verified>(outcome.result, "$said: ${outcome.response.text}")
        }
        assertEquals(0, modelCalls)
    }

    @Test
    fun `a spoken claim still asks first, naming the value, and changes nothing until yes`() {
        val g = graph()
        val before = fan(g)
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, "fan speed 3 kar do", confidence = 0.95f, language = Language.ROMAN_UR)
        assertEquals(TurnDecider.RULE_PARSER, asked.decidedBy)
        assertIs<CommandResult.ConfirmationRequired>(asked.result, asked.response.text)
        assertTrue("3" in asked.response.text, asked.response.text)
        assertEquals(before, fan(g))
        val answered = g.voiceTurns.processConfirmation(session, "haan", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.ROMAN_UR)
        assertIs<CommandResult.Verified>(answered.result, answered.response.text)
        assertEquals(TurnDecider.CONFIRMATION, answered.decidedBy, "no model ran for the yes")
        assertEquals(Value.NumberValue(3.0), fan(g))
        assertEquals(0, modelCalls)
    }

    /** ACR-F1 Validation names this exact sentence: the one the model is measured to misread. */
    @Test
    fun `the measured miss, spoken in Urdu, asks and runs on haan with no model call`() {
        val g = graph()
        val session = g.voiceTurns.openSession()
        val asked = g.voiceTurns.process(session, "پنکھے کی رفتار تین کر دے", confidence = 0.95f, language = Language.UR_SCRIPT)
        assertEquals(TurnDecider.RULE_PARSER, asked.decidedBy)
        val answered = g.voiceTurns.processConfirmation(session, "haan", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.UR_SCRIPT)
        assertIs<CommandResult.Verified>(answered.result, answered.response.text)
        assertEquals(Value.NumberValue(3.0), fan(g))
        assertEquals(0, modelCalls)
    }

    /** Guardian B2 through the real graph: nothing here may run as a typed fan 3. */
    @Test
    fun `a sentence with two numbers in it never runs as one, on either path`() {
        val three = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
            """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":3.0}}"""
        val g = graph(three)
        val before = fan(g)
        for (said in listOf(
            "fan do teen kar do", "پنکھا دو تین کر دو", "fan do, teen", "fan teen, do", "fan 3. do", "فین 3، دو", "fan ,3", "fan .\u200B3",
        )) {
            val outcome = g.textTurns.process(g.textTurns.openSession(), said, Language.ROMAN_UR)
            assertNull(outcome.result, "$said: ${outcome.response.text}")
            assertEquals(before, fan(g), said)
        }
        assertEquals(8, modelCalls, "declined by the parser, refused by the validator")
    }

    @Test
    fun `the repeat loop is closed - the number said is the number set, whatever the model would decode`() {
        val five = """{"intent":"set_fan_speed","requestedTool":"set_fan_speed",""" +
            """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":5.0}}"""
        val g = graph(five)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "fan 3", Language.EN)
        assertIs<CommandResult.Verified>(outcome.result, outcome.response.text)
        assertEquals(Value.NumberValue(3.0), fan(g))
        assertEquals(0, modelCalls)
    }

    @Test
    fun `an out-of-range claim is refused by the same validator, and nothing moves`() {
        val g = graph()
        val before = fan(g)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "fan 9 kar do", Language.ROMAN_UR)
        assertNull(outcome.result, outcome.response.text)
        assertEquals(before, fan(g))
        assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy)
        assertEquals(0, modelCalls)
    }

    @Test
    fun `a declined turn reaches the model exactly once, and its decider says so`() {
        val g = graph()
        // ACR-R1: "fan thora tez kar do" is now the relative leg's; "shabash" is on no table.
        for (said in listOf("fan thora tez kar do shabash", "fan 3 aur temperature 22", "what is the outside temperature")) {
            val before = modelCalls
            val outcome = g.textTurns.process(g.textTurns.openSession(), said, Language.EN)
            assertEquals(before + 1, modelCalls, said)
            assertEquals(TurnDecider.MODEL, outcome.decidedBy, said)
        }
    }

    @Test
    fun `routes ahead of the parser keep their turns, and say who decided`() {
        val g = AuroCopilotGraph(
            slmOverride = OnDeviceLlmInference { _ -> modelCalls++; wrongRead },
            modelScript = emptyMap(),
            enableAnalytics = true,
        )
        val analytics = g.textTurns.process(g.textTurns.openSession(), "what was my average speed on the last trip", Language.EN)
        assertNotNull(analytics.analytics)
        assertEquals(TurnDecider.ANALYTICS, analytics.decidedBy)
        assertEquals(0, modelCalls)
    }

    /** The offline goal, and a real behaviour change: closed commands no longer need a model to be up. */
    @Test
    fun `with the model unreachable a claimed command still runs verified, and a declined one states the failure`() {
        val g = AuroCopilotGraph(
            modelScript = emptyMap(),
            slmBinding = SlmBinding.LLAMA_SERVER_DEVICE,
            slmBaseUrl = "http://127.0.0.1:1",
        )
        val claimed = g.textTurns.process(g.textTurns.openSession(), "fan 3", Language.EN)
        assertIs<CommandResult.Verified>(claimed.result, claimed.response.text)
        assertEquals(Value.NumberValue(3.0), fan(g))
        assertTrue(g.auditLog.events().none { it.type == SecurityEventType.MODEL_FAILURE }, "no model was asked")

        // ACR-R1: a relative command needs no model either: one step from the reading, verified.
        val relative = g.textTurns.process(g.textTurns.openSession(), "fan thora tez kar do", Language.EN)
        assertIs<CommandResult.Verified>(relative.result, relative.response.text)
        assertEquals(Value.NumberValue(4.0), fan(g))
        assertTrue(g.auditLog.events().none { it.type == SecurityEventType.MODEL_FAILURE }, "no model was asked")

        val declined = g.textTurns.process(g.textTurns.openSession(), "fan thora tez kar do shabash", Language.EN)
        assertNull(declined.result, declined.response.text)
        assertTrue(g.auditLog.events().any { it.type == SecurityEventType.MODEL_FAILURE }, "this one needed it")
    }

    /** The chat gate measures the chat leg: a row the parser claimed would run a command instead. */
    @Test
    fun `the parser claims no chat eval question`() {
        val parser = CommandPatternParser()
        val normalizer = TextNormalizer()
        val claimed = ChatEvalSet.rows.filter { parser.decide(normalizer.normalize(it.question).text) is CommandPatternParser.Decision.Claim }
        assertTrue(claimed.isEmpty(), claimed.joinToString { it.id })
    }

    @Test
    fun `with the parser switched off the model decides every command`() {
        val g = AuroCopilotGraph(
            slmOverride = OnDeviceLlmInference { _ -> modelCalls++; wrongRead },
            modelScript = emptyMap(),
            deterministicCommands = false,
        )
        val outcome = g.textTurns.process(g.textTurns.openSession(), "fan 3", Language.EN)
        assertEquals(1, modelCalls)
        assertEquals(TurnDecider.MODEL, outcome.decidedBy)
    }
}
