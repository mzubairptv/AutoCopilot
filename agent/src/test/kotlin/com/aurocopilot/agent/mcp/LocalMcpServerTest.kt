package com.aurocopilot.agent.mcp

import com.aurocopilot.agent.conversation.CommandTurnOutcome
import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.ToolRegistry
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** ADR-129: the protocol surface, with the turn spine stubbed. The chain behind it: `ToolRoutingGraphTest`. */
class LocalMcpServerTest {

    private val calls = ArrayList<McpToolRequest>()
    private val pendings = ArrayList<PendingConfirmation>()
    private var nextOutcome = outcome()

    private fun outcome(pending: PendingConfirmation? = null) = CommandTurnOutcome(
        turnId = UUID.randomUUID(),
        response = TurnResponse("reply", Language.EN, ResponseMode.CONFIRM_RESULT),
        result = null,
        pendingConfirmation = pending,
    )

    private val server = LocalMcpServer(
        registry = ToolRegistry(),
        invoke = { calls += it; nextOutcome },
        onPendingConfirmation = { pendings += it },
    )

    private fun send(message: String): JsonObject = Json.parseToJsonElement(assertNotNull(server.handle(message))).jsonObject

    private fun initialize(version: String = "2025-06-18"): JsonObject =
        send("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"$version","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""")

    private fun call(name: String, arguments: String, meta: String = """"_meta":{"${LocalMcpServer.META_UTTERANCE}":"fan 3"}"""): JsonObject {
        val separator = if (meta.isEmpty()) "" else ","
        return send("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"$name","arguments":$arguments$separator$meta}}""")
    }

    private fun errorCode(response: JsonObject): Int =
        assertNotNull(response["error"], "expected an error: $response").jsonObject.getValue("code").jsonPrimitive.int

    private fun tools(): Map<String, JsonObject> =
        send("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""").getValue("result").jsonObject.getValue("tools").jsonArray
            .associate { it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject }

    @Test
    fun `initialize states tools only and keeps a supported version`() {
        val result = initialize("2025-06-18").getValue("result").jsonObject
        assertEquals("2025-06-18", result.getValue("protocolVersion").jsonPrimitive.content)
        assertEquals(setOf("tools"), result.getValue("capabilities").jsonObject.keys)
        assertEquals(LocalMcpServer.SERVER_NAME, result.getValue("serverInfo").jsonObject.getValue("name").jsonPrimitive.content)
    }

    @Test
    fun `an unsupported version gets the latest this server speaks`() {
        val result = initialize("1999-01-01").getValue("result").jsonObject
        assertEquals(LocalMcpServer.SUPPORTED_VERSIONS.first(), result.getValue("protocolVersion").jsonPrimitive.content)
    }

    @Test
    fun `nothing but ping works before initialize, and initialize works once`() {
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(send("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")))
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(call("get_hvac_state", "{}")))
        assertNotNull(send("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")["result"])
        assertTrue(calls.isEmpty())
        initialize()
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(initialize()))
    }

    @Test
    fun `discovery lists the catalog with the frozen ranges`() {
        initialize()
        val tools = tools()
        assertEquals(ToolRegistry().all.map { it.name }.toSet(), tools.keys)
        for ((tool, parameter, min, max) in listOf(
            Quad("set_hvac_temperature", "temperature", 16.0, 30.0),
            Quad("set_fan_speed", "speed", 0.0, 7.0),
            Quad("set_audio_volume", "level", 0.0, 100.0),
        )) {
            val schema = tools.getValue(tool).getValue("inputSchema").jsonObject
            val spec = schema.getValue("properties").jsonObject.getValue(parameter).jsonObject
            assertEquals("number", spec.getValue("type").jsonPrimitive.content, tool)
            assertEquals(min, spec.getValue("minimum").jsonPrimitive.double, tool)
            assertEquals(max, spec.getValue("maximum").jsonPrimitive.double, tool)
            assertEquals(listOf(parameter), schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }, tool)
            assertFalse(schema.getValue("additionalProperties").jsonPrimitive.boolean, tool)
        }
    }

    @Test
    fun `every tool has a description, and only reads say they are read-only`() {
        initialize()
        for ((name, tool) in tools()) {
            assertTrue(tool.getValue("description").jsonPrimitive.content.isNotBlank(), name)
            assertEquals(
                !name.startsWith("set_"),
                tool.getValue("annotations").jsonObject.getValue("readOnlyHint").jsonPrimitive.boolean,
                name,
            )
        }
    }

    @Test
    fun `the closed analytics kinds and the zones are published as enums`() {
        initialize()
        val tools = tools()
        val kinds = tools.getValue("query_vehicle_analytics").getValue("inputSchema").jsonObject
            .getValue("properties").jsonObject.getValue("kind").jsonObject.getValue("enum").jsonArray
        assertEquals(12, kinds.size)
        val zones = tools.getValue("set_fan_speed").getValue("inputSchema").jsonObject
            .getValue("properties").jsonObject.getValue("zone").jsonObject.getValue("enum").jsonArray
        assertEquals(3, zones.size)
    }

    @Test
    fun `a pagination cursor nobody issued is invalid`() {
        initialize()
        assertEquals(
            LocalMcpServer.INVALID_PARAMS,
            errorCode(send("""{"jsonrpc":"2.0","id":3,"method":"tools/list","params":{"cursor":"x"}}""")),
        )
    }

    @Test
    fun `a call carries its tool, arguments and the driver's words to the chain`() {
        initialize()
        call("set_fan_speed", """{"speed":3}""")
        val request = calls.single()
        assertEquals("set_fan_speed", request.toolName)
        assertEquals(mapOf<String, Value>("speed" to Value.NumberValue(3.0)), request.arguments)
        assertEquals("fan 3", request.utterance)
        assertNull(request.language)
    }

    @Test
    fun `a call with no words of the driver never reaches the chain`() {
        initialize()
        assertEquals(LocalMcpServer.INVALID_PARAMS, errorCode(call("set_fan_speed", """{"speed":3}""", meta = "")))
        assertEquals(
            LocalMcpServer.INVALID_PARAMS,
            errorCode(call("set_fan_speed", """{"speed":3}""", meta = """"_meta":{"${LocalMcpServer.META_UTTERANCE}":"  "}""")),
        )
        assertEquals(
            LocalMcpServer.INVALID_PARAMS,
            errorCode(call("set_fan_speed", """{"speed":3}""", meta = """"_meta":{"${LocalMcpServer.META_UTTERANCE}":3}""")),
        )
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `an unknown tool is a protocol error and reaches nothing`() {
        initialize()
        assertEquals(LocalMcpServer.INVALID_PARAMS, errorCode(call("apply_brakes", "{}")))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `no safety-critical tool is listed or callable`() {
        initialize()
        val tools = tools().keys
        for (name in listOf("apply_brakes", "set_steering", "set_accelerator", "disable_airbag", "unlock_doors")) {
            assertFalse(name in tools, name)
            assertEquals(LocalMcpServer.INVALID_PARAMS, errorCode(call(name, "{}")), name)
        }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `an argument that is no single value is a tool error and reaches nothing`() {
        initialize()
        for (arguments in listOf("""{"speed":[3]}""", """{"speed":{"v":3}}""")) {
            val result = call("set_fan_speed", arguments).getValue("result").jsonObject
            assertTrue(result.getValue("isError").jsonPrimitive.boolean, arguments)
        }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `a value keeps its JSON type, so a string is never read as a number`() {
        initialize()
        call("set_fan_speed", """{"speed":"3"}""")
        assertEquals(Value.StringValue("3"), calls.single().arguments["speed"])
        calls.clear()
        call("set_hvac_power", """{"power":"true"}""")
        assertEquals(Value.StringValue("true"), calls.single().arguments["power"])
        calls.clear()
        call("set_fan_speed", """{"speed":null}""")
        assertEquals(Value.NullValue, calls.single().arguments["speed"])
    }

    /**
     * Guardian B1. Whether the JSON reader accepts a bare NaN or refuses the message, nothing reaches the chain.
     * "1e999" is valid JSON that reads as infinity.
     */
    @Test
    fun `a number that is not finite never reaches the chain`() {
        initialize()
        for (literal in listOf("NaN", "Infinity", "-Infinity", "1e999")) {
            server.handle(
                """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"set_fan_speed",""" +
                    """"arguments":{"speed":$literal},"_meta":{"${LocalMcpServer.META_UTTERANCE}":"fan tez kar do"}}}""",
            )
            assertTrue(calls.isEmpty(), literal)
        }
    }

    @Test
    fun `a boolean is not a request id`() {
        initialize()
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(send("""{"jsonrpc":"2.0","id":true,"method":"ping"}""")))
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(send("""{"jsonrpc":"2.0","id":NaN,"method":"ping"}""")))
    }

    @Test
    fun `a closed language is enforced, and arguments must be an object`() {
        initialize()
        val bad = """"_meta":{"${LocalMcpServer.META_UTTERANCE}":"fan 3","${LocalMcpServer.META_LANGUAGE}":"KLINGON"}"""
        assertEquals(LocalMcpServer.INVALID_PARAMS, errorCode(call("set_fan_speed", "{}", meta = bad)))
        assertEquals(LocalMcpServer.INVALID_PARAMS, errorCode(call("set_fan_speed", "[3]")))
        val good = """"_meta":{"${LocalMcpServer.META_UTTERANCE}":"fan 3","${LocalMcpServer.META_LANGUAGE}":"ROMAN_UR"}"""
        call("set_fan_speed", "{}", meta = good)
        assertEquals(Language.ROMAN_UR, calls.single().language)
    }

    @Test
    fun `a pending write goes to the host, and its correlation id stays off the wire`() {
        initialize()
        val correlation = UUID.randomUUID()
        val pending = PendingConfirmation(correlation, "set_fan_speed", "speed=3.0", Value.NumberValue(3.0))
        nextOutcome = outcome(pending)
        val response = server.handle(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"set_fan_speed","arguments":{"speed":3},"_meta":{"${LocalMcpServer.META_UTTERANCE}":"fan 3"}}}""",
        )
        assertEquals(listOf(pending), pendings)
        assertFalse(assertNotNull(response).contains(correlation.toString()), response)
    }

    @Test
    fun `a failure in the chain says nothing about itself`() {
        val failing = LocalMcpServer(ToolRegistry(), { throw IllegalStateException("secret detail") })
        failing.handle("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
        val response = assertNotNull(
            failing.handle(
                """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_hvac_state","_meta":{"${LocalMcpServer.META_UTTERANCE}":"state"}}}""",
            ),
        )
        assertFalse(response.contains("secret"), response)
        val result = Json.parseToJsonElement(response).jsonObject.getValue("result").jsonObject
        assertTrue(result.getValue("isError").jsonPrimitive.boolean)
    }

    @Test
    fun `malformed traffic gets the JSON-RPC errors, and a notification gets nothing`() {
        assertEquals(LocalMcpServer.PARSE_ERROR, errorCode(send("{not json")))
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(send("""[{"jsonrpc":"2.0","id":1,"method":"ping"}]""")))
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(send("""{"jsonrpc":"1.0","id":1,"method":"ping"}""")))
        assertEquals(LocalMcpServer.INVALID_REQUEST, errorCode(send("""{"jsonrpc":"2.0","id":null,"method":"ping"}""")))
        assertEquals(LocalMcpServer.METHOD_NOT_FOUND, errorCode(send("""{"jsonrpc":"2.0","id":1,"method":"resources/list"}""")))
        assertEquals(LocalMcpServer.INVALID_PARAMS, errorCode(send("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")))
        assertNull(server.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
    }

    /** No `tools/call` can answer a confirmation: there is no such tool or method. */
    @Test
    fun `nothing on the surface can answer a confirmation`() {
        initialize()
        assertFalse(tools().keys.any { it.contains("confirm") })
        assertEquals(
            LocalMcpServer.METHOD_NOT_FOUND,
            errorCode(send("""{"jsonrpc":"2.0","id":1,"method":"confirmations/answer","params":{}}""")),
        )
    }

    private data class Quad(val tool: String, val parameter: String, val min: Double, val max: Double)
}
