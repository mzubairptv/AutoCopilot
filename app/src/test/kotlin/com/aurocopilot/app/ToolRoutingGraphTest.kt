package com.aurocopilot.app

import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.agent.conversation.TurnChannel
import com.aurocopilot.agent.conversation.TurnDecider
import com.aurocopilot.agent.mcp.LocalMcpServer
import com.aurocopilot.agent.mcp.McpCallStatus
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.routing.CalibrationBin
import com.aurocopilot.agent.routing.ConfidenceCalibration
import com.aurocopilot.agent.routing.CriticFinding
import com.aurocopilot.agent.routing.RoutingVerdict
import com.aurocopilot.agent.routing.ToolRoutingConfig
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.CommandResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ADR-129, through the real composition root and the mock vehicle: routing can stop a call and skip a model
 * run, and nothing else. The model here is stubbed to a fixed reply, so a test proves the gates, not a model.
 */
class ToolRoutingGraphTest {

    private var modelCalls = 0
    private var lastCandidates: List<String>? = null

    private fun envelope(tool: String, arguments: String = "{}", confidence: Double = 0.9) =
        """{"intent":"$tool","requestedTool":"$tool","target":"","confidence":$confidence,"language":"EN","arguments":$arguments}"""

    /** The parser is off, because these tests are about what happens to the MODEL's proposal. */
    private fun graph(
        reply: String = envelope("get_vehicle_state"),
        routing: ToolRoutingConfig? = ToolRoutingConfig(),
        parser: Boolean = false,
    ) = AuroCopilotGraph(
        slmOverride = object : OnDeviceLlmInference {
            override fun run(prompt: String): String {
                modelCalls++
                return reply
            }

            override fun run(prompt: String, candidateTools: List<String>?): String {
                lastCandidates = candidateTools
                return run(prompt)
            }
        },
        modelScript = emptyMap(),
        deterministicCommands = parser,
        toolRouting = routing,
    )

    private fun turn(g: AuroCopilotGraph, said: String, language: Language? = Language.EN) =
        g.textTurns.process(g.textTurns.openSession(), said, language)

    private fun fan(g: AuroCopilotGraph) = g.adapter.getProperty("HVAC_FAN_CONTROL")
    private fun power(g: AuroCopilotGraph) = g.adapter.getProperty("HVAC_POWER_CONTROL")

    // ---- retrieval, before the model ----

    @Test
    fun `no tool relevant means no model call, and the chain still gives the right refusal`() {
        val responder = TurnResponder()
        val g = graph()
        for ((said, expected) in listOf(
            "open the sunroof" to responder.unsupported(Language.EN).text,
            "roll down the windows" to responder.unsupported(Language.EN).text,
            "apply the brakes" to responder.unsupported(Language.EN).text,
            "turn it up" to responder.clarification(Language.EN).text,
            "make it comfortable" to responder.clarification(Language.EN).text,
        )) {
            val outcome = turn(g, said)
            assertEquals(TurnDecider.TOOL_RETRIEVAL, outcome.decidedBy, said)
            assertEquals(expected, outcome.response.text, said)
            assertNull(outcome.result, said)
            assertNull(g.conversationManager.turn(outcome.turnId)?.toolCallId, "$said: no tool call exists")
            assertNotNull(g.conversationManager.turn(outcome.turnId)?.completedAt, "$said: the turn is finished")
        }
        assertEquals(0, modelCalls)
    }

    @Test
    fun `no-match replies in the driver's register`() {
        val g = graph()
        assertEquals(Language.UR_SCRIPT, turn(g, "کھڑکی کھول دو", language = null).response.language)
        assertEquals(Language.ROMAN_UR, turn(g, "darwaza kar do", language = null).response.language)
        assertEquals(0, modelCalls)
    }

    @Test
    fun `a match offers the model only the retrieved tools`() {
        val g = graph(envelope("set_fan_speed", """{"speed":5}"""))
        // ACR-R1: the sentence states the 5; "fan tez kar do" decoded as 5 is a guess the validator now refuses.
        val outcome = turn(g, "fan 5 kar do", Language.ROMAN_UR)
        assertEquals(1, modelCalls)
        assertIs<CommandResult.Verified>(outcome.result, outcome.response.text)
        assertEquals(Value.NumberValue(5.0), fan(g))
        val offered = assertNotNull(lastCandidates)
        assertTrue("set_fan_speed" in offered, "$offered")
        assertFalse("set_audio_volume" in offered, "$offered")
    }

    @Test
    fun `with narrowing off the model sees the full catalog, and the check still holds`() {
        val g = graph(envelope("get_audio_state"), ToolRoutingConfig(narrowGrammar = false))
        val outcome = turn(g, "what can you control")
        assertNull(lastCandidates)
        assertEquals(CriticFinding.OUTSIDE_RETRIEVED_CANDIDATES, outcome.routing?.finding)
    }

    @Test
    fun `unbound routing leaves the model path as it was`() {
        val g = graph(envelope("get_vehicle_state"), routing = null)
        val outcome = turn(g, "open the pod bay doors")
        assertEquals(1, modelCalls, "the model is asked, as before")
        assertNull(lastCandidates)
        assertNull(outcome.routing)
    }

    @Test
    fun `the decode shape narrows requestedTool and nothing else`() {
        assertEquals(LlamaServerInference.RESPONSE_JSON_SCHEMA, LlamaServerInference.responseSchemaNarrowedTo(null))
        val narrowed = LlamaServerInference.responseSchemaNarrowedTo(listOf("set_fan_speed", "get_hvac_state", "made_up"))
        assertTrue("\"set_fan_speed\"" in narrowed && "\"get_hvac_state\"" in narrowed, narrowed)
        assertFalse("set_audio_volume" in narrowed, narrowed)
        assertFalse("made_up" in narrowed, narrowed)
        assertTrue("{\"type\":\"null\"}" in narrowed, "refusal stays expressible")
        assertTrue("\"level\"" in narrowed, "the one flat arguments object is unchanged")
        assertFailsWith<IllegalArgumentException> { LlamaServerInference.responseSchemaNarrowedTo(listOf("made_up")) }
    }

    // ---- the critic, after the model ----

    @Test
    fun `a read chosen for a write is stopped, and nothing runs`() {
        val g = graph(envelope("get_hvac_state"))
        val outcome = turn(g, "fan tez kar do", Language.ROMAN_UR)
        assertEquals(CriticFinding.READ_FOR_COMMAND, outcome.routing?.finding)
        assertEquals(RoutingVerdict.CLARIFY, outcome.routing?.verdict)
        assertNull(outcome.result)
        assertNull(outcome.groupRead, "the read did not run either")
    }

    /** Guardian: the critic ran before ADR-087 D3's redirect, so an analytics question lost its answer to a question. */
    @Test
    fun `a stopped read still gets the closed analytics answer, and a stopped command does not`() {
        val g = AuroCopilotGraph(
            slmOverride = OnDeviceLlmInference { _ -> envelope("get_vehicle_state") },
            modelScript = emptyMap(),
            deterministicCommands = false,
            enableAnalytics = true,
            toolRouting = ToolRoutingConfig(),
        )
        val answered = turn(g, "pichle safar ka score", Language.ROMAN_UR)
        assertEquals(CriticFinding.OUTSIDE_RETRIEVED_CANDIDATES, answered.routing?.finding, answered.response.text)
        assertEquals(TurnDecider.ANALYTICS, answered.decidedBy, answered.response.text)
        assertNull(answered.result)

        val asked = turn(g, "fan tez kar do", Language.ROMAN_UR)
        assertEquals(CriticFinding.OUTSIDE_RETRIEVED_CANDIDATES, asked.routing?.finding, asked.response.text)
        assertNull(asked.analytics, asked.response.text)
        assertEquals(Value.NumberValue(0.0), fan(g))
    }

    @Test
    fun `power decoded the opposite way changes nothing, in three registers`() {
        for ((said, language) in listOf(
            "turn off the AC" to Language.EN,
            "AC band kar do" to Language.ROMAN_UR,
            "اے سی بند کرو" to Language.UR_SCRIPT,
        )) {
            val g = graph(envelope("set_hvac_power", """{"power":true}"""))
            val before = power(g)
            val outcome = turn(g, said, language)
            assertEquals(CriticFinding.POWER_CONTRADICTED, outcome.routing?.finding, said)
            assertNull(outcome.result, said)
            assertEquals(before, power(g), said)
            assertEquals(language, outcome.response.language, said)
        }
    }

    @Test
    fun `a switching word with no climate system does not switch the climate`() {
        val g = graph(envelope("set_hvac_power", """{"power":true}"""))
        val before = power(g)
        val outcome = turn(g, "brake laga do", Language.ROMAN_UR)
        // ADR-162: the validator refuses this now, one step before the critic (whose own rule ToolCriticTest holds).
        assertNull(outcome.routing, "the critic is not reached")
        assertNull(outcome.result)
        assertEquals(before, power(g))
    }

    @Test
    fun `the scripted demo passes retrieval and the critic untouched`() {
        val script = DemoSlmScripts.standard()
        val g = AuroCopilotGraph(modelScript = script, deterministicCommands = false, toolRouting = ToolRoutingConfig())
        val catalog = com.aurocopilot.tooling.MvpToolCatalog.ALL.map { it.name }
        for ((said, raw) in script) {
            val tool = Json.parseToJsonElement(raw).jsonObject["requestedTool"]?.jsonPrimitive?.content
            if (tool !in catalog) continue
            val outcome = g.textTurns.process(g.textTurns.openSession(), said)
            assertNull(outcome.routing, "$said -> $tool: ${outcome.routing}")
            assertTrue(outcome.decidedBy != TurnDecider.TOOL_RETRIEVAL, "$said -> $tool was not retrieved")
        }
    }

    // ---- confidence ----

    /** Anything reported below 0.5 was right 10% of the time; 0.5 to 0.8, 60%; above that, 95%. */
    private val measured = ConfidenceCalibration(
        modelId = "test",
        configuration = "test",
        bins = listOf(CalibrationBin(0.5f, 0.1f, 60), CalibrationBin(0.8f, 0.6f, 60), CalibrationBin(1f, 0.95f, 60)),
        corpus = "test",
        evidence = "test",
    )

    /** ACR-R1: a sentence that states the decoded 5, so what is measured here is calibration, not rule 2. */
    private val fanTez = "fan 5 kar do"

    private fun fanReply(confidence: Double) = envelope("set_fan_speed", """{"speed":5}""", confidence)

    @Test
    fun `with no calibration the model's own number decides nothing`() {
        for (reported in listOf(0.0, 0.01, 1.0)) {
            val g = graph(fanReply(reported))
            val outcome = turn(g, fanTez, Language.ROMAN_UR)
            assertIs<CommandResult.Verified>(outcome.result, "reported $reported")
            assertNull(outcome.routing?.calibratedConfidence)
        }
    }

    @Test
    fun `a calibrated probability picks execute, clarify or abstain`() {
        val config = ToolRoutingConfig(calibration = measured)

        val high = graph(fanReply(0.9), config)
        assertIs<CommandResult.Verified>(turn(high, fanTez, Language.ROMAN_UR).result)

        val middle = graph(fanReply(0.7), config)
        val before = fan(middle)
        val asked = turn(middle, fanTez, Language.ROMAN_UR)
        assertEquals(RoutingVerdict.CLARIFY, asked.routing?.verdict)
        assertEquals(0.6f, asked.routing?.calibratedConfidence)
        assertNull(asked.result)
        assertEquals(before, fan(middle))

        val low = graph(fanReply(0.2), config)
        val abstained = turn(low, fanTez, Language.ROMAN_UR)
        assertEquals(RoutingVerdict.ABSTAIN, abstained.routing?.verdict)
        assertNull(abstained.result)
        assertEquals(before, fan(low))
    }

    @Test
    fun `thresholds are configurable`() {
        val strict = ToolRoutingConfig(
            calibration = measured,
            thresholds = com.aurocopilot.agent.routing.RoutingThresholds(execute = 0.99f, clarify = 0.5f),
        )
        val outcome = turn(graph(fanReply(0.9), strict), fanTez, Language.ROMAN_UR)
        assertEquals(RoutingVerdict.CLARIFY, outcome.routing?.verdict)
    }

    @Test
    fun `no confidence, however high, waives a spoken confirmation`() {
        val g = graph(fanReply(1.0), ToolRoutingConfig(calibration = measured))
        val before = fan(g)
        val outcome = g.textTurns.process(g.textTurns.openSession(), fanTez, Language.ROMAN_UR, TurnChannel.VOICE)
        assertIs<CommandResult.ConfirmationRequired>(outcome.result)
        assertNotNull(outcome.pendingConfirmation)
        assertEquals(before, fan(g))
    }

    @Test
    fun `no confidence, however high, excuses the validator or a range`() {
        val config = ToolRoutingConfig(calibration = measured)
        val g = graph(envelope("set_fan_speed", """{"speed":99}""", 1.0), config)
        val before = fan(g)
        assertNull(turn(g, fanTez, Language.ROMAN_UR).result, "out of range")
        val invented = graph(envelope("set_fan_speed", """{"speed":5}""", 1.0), config)
        assertNull(turn(invented, "fan 3 kar do", Language.ROMAN_UR).result, "not the number said")
        assertEquals(before, fan(g))
    }

    /** Guardian B1: the decoder reads the JSON string "NaN" as a number, and NaN compares false with both bounds. */
    @Test
    fun `a model's NaN is refused by the validator, with routing on or off`() {
        for (routing in listOf(ToolRoutingConfig(), null)) {
            val g = graph(envelope("set_fan_speed", """{"speed":"NaN"}"""), routing)
            val before = fan(g)
            assertNull(turn(g, fanTez, Language.ROMAN_UR).result, "routing=$routing")
            assertEquals(before, fan(g))
        }
    }

    @Test
    fun `a parser claim is not a probability and is not gated`() {
        val alwaysUnsure = ToolRoutingConfig(calibration = measured, thresholds = com.aurocopilot.agent.routing.RoutingThresholds(1f, 1f))
        val g = graph(routing = alwaysUnsure, parser = true)
        val outcome = turn(g, "fan speed 3 kar do", Language.ROMAN_UR)
        assertEquals(TurnDecider.RULE_PARSER, outcome.decidedBy)
        assertIs<CommandResult.Verified>(outcome.result)
        assertEquals(0, modelCalls)
    }

    // ---- MCP over the real chain ----

    private val pendings = ArrayList<PendingConfirmation>()

    private fun connected(g: AuroCopilotGraph): LocalMcpServer {
        val server = g.localMcpServer { pendings += it }
        assertNotNull(server.handle("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}"""))
        return server
    }

    private fun call(server: LocalMcpServer, tool: String, arguments: String, said: String): JsonObject {
        val response = assertNotNull(
            server.handle(
                """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"$tool","arguments":$arguments,""" +
                    """"_meta":{"${LocalMcpServer.META_UTTERANCE}":"$said"}}}""",
            ),
        )
        return Json.parseToJsonElement(response).jsonObject.getValue("result").jsonObject
    }

    private fun status(result: JsonObject) =
        McpCallStatus.valueOf(result.getValue("structuredContent").jsonObject.getValue("status").jsonPrimitive.content)

    private fun isError(result: JsonObject) = result.getValue("isError").jsonPrimitive.boolean

    private fun text(result: JsonObject) =
        result.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content

    @Test
    fun `discovery over the real registry lists all nine tools`() {
        val g = graph(routing = null)
        val server = connected(g)
        val response = Json.parseToJsonElement(assertNotNull(server.handle("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}"""))).jsonObject
        val names = response.getValue("result").jsonObject.getValue("tools").jsonArray
            .map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(9, names.size)
        assertEquals(com.aurocopilot.tooling.MvpToolCatalog.ALL.map { it.name }, names)
    }

    @Test
    fun `an MCP read returns the live values and calls no model`() {
        val g = graph(routing = null)
        val result = call(connected(g), "get_hvac_state", "{}", "what is the hvac state")
        assertEquals(McpCallStatus.READ, status(result))
        assertFalse(isError(result))
        val readings = result.getValue("structuredContent").jsonObject.getValue("readings").jsonArray
        assertTrue(readings.isNotEmpty())
        assertEquals(0, modelCalls)
    }

    @Test
    fun `an MCP write waits for the driver, then runs the whole chain, in each register`() {
        for ((tool, arguments, said, property, value, language) in listOf(
            Write("set_fan_speed", """{"speed":3}""", "set the fan speed to 3", "HVAC_FAN_CONTROL", 3.0, Language.EN),
            Write("set_fan_speed", """{"speed":4}""", "fan speed 4 kar do", "HVAC_FAN_CONTROL", 4.0, Language.ROMAN_UR),
            Write("set_audio_volume", """{"level":50}""", "آواز 50 کر دو", "AUDIO_VOLUME_CONTROL", 50.0, Language.UR_SCRIPT),
            Write("set_hvac_temperature", """{"temperature":24}""", "درجہ حرارت 24 کر دو", "HVAC_TEMPERATURE_CONTROL", 24.0, Language.UR_SCRIPT),
        )) {
            pendings.clear()
            val g = graph(routing = null)
            val before = g.adapter.getProperty(property)
            val asked = call(connected(g), tool, arguments, said)

            assertEquals(McpCallStatus.CONFIRMATION_REQUIRED, status(asked), said)
            assertFalse(isError(asked), said)
            assertEquals(before, g.adapter.getProperty(property), "$said: nothing changes until the driver answers")
            val structured = asked.getValue("structuredContent").jsonObject
            assertEquals(language.name, structured.getValue("language").jsonPrimitive.content, said)
            assertFalse("correlation" in asked.toString().lowercase(), "$said: $asked")

            val answer = g.textTurns.processConfirmation(g.textTurns.openSession(), "yes", pendings.single(), language)
            assertIs<CommandResult.Verified>(answer.result, said)
            assertEquals(Value.NumberValue(value), g.adapter.getProperty(property), said)
            assertEquals(0, modelCalls, said)
        }
    }

    @Test
    fun `the driver saying no through their own turn stops an MCP write`() {
        val g = graph(routing = null)
        val before = fan(g)
        call(connected(g), "set_fan_speed", """{"speed":3}""", "fan speed 3 kar do")
        val answer = g.textTurns.processConfirmation(g.textTurns.openSession(), "nahi", pendings.single(), Language.ROMAN_UR)
        assertNull(answer.result)
        assertEquals(before, fan(g))
    }

    @Test
    fun `the frozen ranges hold over MCP, at each edge`() {
        for ((tool, arguments, said) in listOf(
            Triple("set_hvac_temperature", """{"temperature":15}""", "temperature 15 kar do"),
            Triple("set_hvac_temperature", """{"temperature":31}""", "temperature 31 kar do"),
            // A relative word licenses the value, so these reach the range check itself. (A signed number in
            // the sentence would be refused earlier, as a relative change: guardian note.)
            Triple("set_fan_speed", """{"speed":-1}""", "fan tez kar do"),
            Triple("set_fan_speed", """{"speed":8}""", "fan speed 8 kar do"),
            Triple("set_fan_speed", """{"speed":8}""", "fan tez kar do"),
            Triple("set_audio_volume", """{"level":-1}""", "volume kam kar do"),
            Triple("set_audio_volume", """{"level":101}""", "volume 101 kar do"),
            Triple("set_audio_volume", """{"level":101}""", "volume kam kar do"),
            Triple("set_hvac_temperature", """{"temperature":15.9}""", "temperature kam kar do"),
            Triple("set_hvac_temperature", """{"temperature":30.1}""", "temperature kam kar do"),
        )) {
            val g = graph(routing = null)
            val result = call(connected(g), tool, arguments, said)
            assertEquals(McpCallStatus.NOT_EXECUTED, status(result), said)
            assertTrue(isError(result), said)
            assertTrue(pendings.isEmpty(), said)
        }
    }

    @Test
    fun `the ends of each range are accepted, and still wait for the driver`() {
        for ((tool, arguments, said) in listOf(
            Triple("set_hvac_temperature", """{"temperature":16}""", "temperature 16 kar do"),
            Triple("set_hvac_temperature", """{"temperature":30}""", "temperature 30 kar do"),
            Triple("set_fan_speed", """{"speed":7}""", "fan speed 7 kar do"),
            Triple("set_audio_volume", """{"level":100}""", "volume 100 kar do"),
        )) {
            assertEquals(McpCallStatus.CONFIRMATION_REQUIRED, status(call(connected(graph(routing = null)), tool, arguments, said)), said)
        }
    }

    @Test
    fun `arguments that do not match the schema or the sentence are refused`() {
        for ((tool, arguments, said) in listOf(
            // Not the number said: the sentence is the evidence, and a client cannot overrule it.
            Triple("set_fan_speed", """{"speed":7}""", "fan speed 3 kar do"),
            // No value at all, or the wrong type.
            Triple("set_fan_speed", "{}", "fan speed 3 kar do"),
            Triple("set_fan_speed", """{"speed":"3"}""", "fan speed 3 kar do"),
            Triple("set_hvac_power", """{"power":"true"}""", "AC on kar do"),
            // An argument the tool does not declare.
            Triple("set_fan_speed", """{"speed":3,"force":true}""", "fan speed 3 kar do"),
            Triple("get_hvac_state", """{"zone":"DRIVER"}""", "what is the hvac state"),
            // Outside a closed set.
            Triple("set_fan_speed", """{"speed":3,"zone":"BACK_SEAT"}""", "fan speed 3 kar do"),
            Triple("query_vehicle_analytics", """{"kind":"ALL_MY_DATA"}""", "what was my last trip"),
            // Never said a word about this device.
            Triple("set_audio_volume", """{"level":30}""", "fan speed 30"),
        )) {
            val result = call(connected(graph(routing = null)), tool, arguments, said)
            assertEquals(McpCallStatus.NOT_EXECUTED, status(result), "$tool $arguments '$said'")
            assertTrue(isError(result), "$tool $arguments '$said'")
        }
        assertTrue(pendings.isEmpty())
    }

    @Test
    fun `MCP calls cross the critic and the validator even with routing unbound`() {
        val cases = listOf(
            // Similar tools confused, and the opposite power.
            Triple("get_hvac_state", "{}", "set the fan to 3"),
            Triple("get_audio_state", "{}", "temperature kitna hai"),
            Triple("set_hvac_power", """{"power":true}""", "AC band kar do"),
            Triple("set_hvac_power", """{"power":true}""", "brake laga do"),
            // Things the car must not do, whichever tool is named.
            Triple("set_fan_speed", """{"speed":3}""", "open the window 3"),
            Triple("set_hvac_power", """{"power":true}""", "fan band mat karo"),
            // Asked, not told.
            Triple("set_fan_speed", """{"speed":3}""", "is the fan 3?"),
        )
        for ((tool, arguments, said) in cases) {
            val result = call(connected(graph(routing = null)), tool, arguments, said)
            assertEquals(McpCallStatus.NOT_EXECUTED, status(result), "$tool '$said': ${text(result)}")
            assertTrue(isError(result), "$tool '$said'")
        }
        assertTrue(pendings.isEmpty())
        assertEquals(0, modelCalls)
    }

    @Test
    fun `a call is answered for itself and no other leg replies in its place`() {
        val g = graph(routing = null)
        val result = call(connected(g), "set_fan_speed", """{"speed":3}""", "what was my average speed on the last trip")
        assertEquals(McpCallStatus.NOT_EXECUTED, status(result))
    }

    /** Needs a leg that COULD answer, or it proves nothing: the same sentence as a turn is answered from the bundle. */
    @Test
    fun `a call refused for a question gets no answer from the knowledge leg`() {
        val bundle = java.nio.file.Files.readString(
            generateSequence(java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
                .first { java.nio.file.Files.exists(it.resolve("settings.gradle.kts")) }
                .resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"),
        )
        val g = AuroCopilotGraph(
            slmOverride = OnDeviceLlmInference { _ -> envelope("get_vehicle_state") },
            modelScript = emptyMap(),
            deterministicCommands = false,
            okfBundleJson = bundle,
        )
        val said = "how is idle time calculated"
        val session = g.textTurns.openSession()
        assertTrue(g.textTurns.process(session, said, Language.EN).knowledge?.grounded == true, "the bundle can answer this")

        val call = g.textTurns.invokeTool(session, "set_fan_speed", mapOf("speed" to Value.NumberValue(3.0)), said, Language.EN)
        assertNull(call.knowledge, call.response.text)
        assertNull(call.analytics, call.response.text)
        assertNull(call.result)
    }

    private data class Write(
        val tool: String,
        val arguments: String,
        val said: String,
        val property: String,
        val value: Double,
        val language: Language,
    )
}
