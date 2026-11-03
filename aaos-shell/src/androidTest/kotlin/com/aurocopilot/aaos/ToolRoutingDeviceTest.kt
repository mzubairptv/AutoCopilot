package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.mcp.LocalMcpServer
import com.aurocopilot.agent.routing.ToolRetriever
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.ToolRegistry
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-129 on Android, with no model. The JVM tests prove this logic on the JVM's regex and JSON, and this repo
 * has been caught before by Android's differing regex engine (ADR-124's guardian 3E). So this runs the Urdu
 * word matching, kotlinx.serialization and the whole MCP write path in the APK, on the mock vehicle.
 */
@RunWith(AndroidJUnit4::class)
class ToolRoutingDeviceTest {

    private val adapter = MockVehicleAdapter()
    private val graph = AuroCopilotGraph(adapter = adapter, modelScript = DemoSlmScripts.standard())
    private val pendings = ArrayList<PendingConfirmation>()
    private val server: LocalMcpServer = graph.localMcpServer { pendings += it }.also {
        it.handle("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
    }

    private fun call(tool: String, arguments: String, said: String): JSONObject {
        val request = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 2)
            .put("method", "tools/call")
            .put(
                "params",
                JSONObject()
                    .put("name", tool)
                    .put("arguments", JSONObject(arguments))
                    .put("_meta", JSONObject().put(LocalMcpServer.META_UTTERANCE, said)),
            )
        return JSONObject(server.handle(request.toString())!!).getJSONObject("result")
    }

    private fun status(result: JSONObject) = result.getJSONObject("structuredContent").getString("status")

    @Test(timeout = 120_000)
    fun discoveryListsTheCatalogWithItsRanges() {
        val response = JSONObject(server.handle("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""")!!)
        val tools = response.getJSONObject("result").getJSONArray("tools")
        assertEquals(ToolRegistry().all.size, tools.length())
        val fan = (0 until tools.length()).map { tools.getJSONObject(it) }.first { it.getString("name") == "set_fan_speed" }
        val speed = fan.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject("speed")
        assertEquals(0.0, speed.getDouble("minimum"), 0.0)
        assertEquals(7.0, speed.getDouble("maximum"), 0.0)
    }

    @Test(timeout = 120_000)
    fun anMcpWriteWaitsForTheDriverInEachRegisterAndThenVerifies() {
        for ((tool, arguments, said, property) in listOf(
            Case("set_fan_speed", """{"speed":3}""", "fan speed 3 kar do", "HVAC_FAN_CONTROL"),
            Case("set_audio_volume", """{"level":50}""", "آواز 50 کر دو", "AUDIO_VOLUME_CONTROL"),
            Case("set_hvac_temperature", """{"temperature":24}""", "set the temperature to 24", "HVAC_TEMPERATURE_CONTROL"),
        )) {
            pendings.clear()
            val before = adapter.getProperty(property)
            val asked = call(tool, arguments, said)
            assertEquals(said, "CONFIRMATION_REQUIRED", status(asked))
            assertEquals(said, before, adapter.getProperty(property))
            assertFalse(said, asked.toString().lowercase().contains("correlation"))

            val answer = graph.textTurns.processConfirmation(graph.textTurns.openSession(), "yes", pendings.single(), Language.EN)
            assertTrue(said, answer.result is CommandResult.Verified)
            assertFalse(said, before == adapter.getProperty(property))
        }
    }

    @Test(timeout = 120_000)
    fun theChainRefusesOverMcpInEachRegister() {
        for ((tool, arguments, said) in listOf(
            Triple("set_hvac_temperature", """{"temperature":31}""", "temperature 31 kar do"),
            Triple("set_fan_speed", """{"speed":8}""", "fan speed 8 kar do"),
            Triple("set_audio_volume", """{"level":101}""", "volume 101 kar do"),
            Triple("set_fan_speed", """{"speed":7}""", "fan speed 3 kar do"),
            Triple("set_hvac_power", """{"power":true}""", "اے سی بند کرو"),
            Triple("set_hvac_power", """{"power":true}""", "AC band kar do"),
            Triple("set_hvac_power", """{"power":true}""", "بریک لگا دو"),
            Triple("get_hvac_state", "{}", "پنکھا تیز کر دو"),
            Triple("get_hvac_state", "{}", "آواز کتنی ہے"),
        )) {
            val result = call(tool, arguments, said)
            assertEquals(said, "NOT_EXECUTED", status(result))
            assertTrue(said, result.getBoolean("isError"))
        }
        assertTrue(pendings.isEmpty())
        assertEquals(Value.NumberValue(0.0), adapter.getProperty("HVAC_FAN_CONTROL"))
    }

    @Test(timeout = 120_000)
    fun retrievalMatchesUrduWordsOnAndroid() {
        val retriever = ToolRetriever(ToolRegistry())
        val normalizer = TextNormalizer()
        fun tools(said: String) = retriever.retrieve(normalizer.normalize(said).text).toolNames

        for ((said, tool) in listOf(
            "پنکھا تیز کر دو" to "set_fan_speed",
            "پَنکھا تیز کر دو" to "set_fan_speed",
            "آواز تھوڑی کم کر دو" to "set_audio_volume",
            "درجہ حرارت 22 ڈگری کر دو" to "set_hvac_temperature",
            "اے سی بند کرو" to "set_hvac_power",
            "گاڑی کی حالت بتاؤ" to "get_vehicle_state",
            "pankha tez kar do" to "set_fan_speed",
            "turn it off" to "set_hvac_power",
        )) {
            assertTrue("$said: ${tools(said)}", tool in tools(said))
        }
        for (said in listOf("کھڑکی کھول دو", "بتی جلا دو", "khirki khol do", "roll down the windows")) {
            assertTrue("$said: ${tools(said)}", tools(said).isEmpty())
        }
    }

    private data class Case(val tool: String, val arguments: String, val said: String, val property: String)
}
