package com.aurocopilot.app

import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.SlmProviderException
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.tooling.MvpToolCatalog
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 15 (ADR-028): the llama-server engine adapter — ONE `OnDeviceLlmInference`
 * implementation speaking OpenAI-shaped HTTP to a locally-started llama.cpp server.
 *
 * The transport is tested against a scripted local `com.sun.net.httpserver.HttpServer`
 * (no real model needed): request shape (model, greedy sampling, end_of_turn stop),
 * content extraction, and the fail-closed contract — every failure mode throws, never
 * retries, never falls back (ADR-005: no remote fallback; ADR-028 D2/D3).
 */
class LlamaServerInferenceTest {

    /** Boots a local HTTP server returning [body] with [status]; returns its base URL. */
    private fun serve(status: Int, body: String): Pair<String, AutoCloseable> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else bytes.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val port = server.address.port
        return "http://127.0.0.1:$port" to AutoCloseable { server.stop(0) }
    }

    private fun okBody(content: String): String = """
        {"choices":[{"message":{"role":"assistant","content":${LlamaServerInference.jsonString(content)}}}]}
    """.trimIndent()

    // ---------------------------------------------------------------- happy path

    @Test
    fun `extracts model text from a scripted chat completion`() {
        val raw = """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.9,"language":"EN","arguments":{"temperature":22.0}}"""
        val (baseUrl, server) = serve(200, okBody(raw))
        server.use {
            val engine = LlamaServerInference(baseUrl = baseUrl)
            assertEquals(raw, engine.run("any rendered prompt"))
        }
    }

    @Test
    fun `request is deterministic - greedy sampling end_of_turn stop and the envelope preamble`() {
        var captured: String? = null
        var capturedPath: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            capturedPath = exchange.requestURI.path
            captured = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val bytes = okBody("x").toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val engine = LlamaServerInference(baseUrl = "http://127.0.0.1:${server.address.port}")
            engine.run("RENDERED PROMPT")
        } finally {
            server.stop(0)
        }

        assertEquals("/v1/chat/completions", capturedPath)
        val body = captured!!
        assertContains(body, "\"temperature\":0.0")
        assertContains(body, "\"max_tokens\":256")
        // Sprint 18 (ADR-033): the envelope grammar rides the request (decode-shape
        // optimization, never a correctness mechanism — L5 stays the gate), and the
        // requestedTool branch is the NARROWED one — not the free string form that admitted
        // the four-character string "null" (ADR-031 D4 → ADR-032 D5).
        assertContains(body, "\"json_schema\":")
        assertContains(body, "\"json_schema\":" + LlamaServerInference.RESPONSE_JSON_SCHEMA)
        assertContains(body, "\"requestedTool\":" + LlamaServerInference.REQUESTED_TOOL_SCHEMA)
        assertFalse(body.contains("\"requestedTool\":{\"type\":[\"string\",\"null\"]}"))
        assertContains(body, "\"stream\":false")
        // The user leg carries the rendered prompt verbatim (JSON-escaped).
        assertContains(body, LlamaServerInference.jsonString("RENDERED PROMPT"))
        // The system leg is the fixed envelope preamble.
        assertContains(body, LlamaServerInference.jsonString(LlamaServerInference.ENVELOPE_PREAMBLE))
    }

    // ------------------------------------------------- decode shape (Sprint 18, ADR-033)

    @Test
    fun `the decode shape keeps refusal expressible and drops the free string branch`() {
        val schema = LlamaServerInference.REQUESTED_TOOL_SCHEMA
        // Refusal must stay decodable — the null-literal branch is what carries an honest
        // "no tool" (ADR-032 D5). A narrowing that removed it would force a tool choice where
        // a refusal is correct, which is the one thing this change may not do.
        assertContains(schema, "{\"type\":\"null\"}")
        // …and the string branch is pinned to the catalog, so the string "null" is not in the
        // decodable token space.
        assertContains(schema, "\"type\":\"string\",\"enum\":[")
        assertFalse(schema.contains("\"string\",\"null\""))
    }

    @Test
    fun `grammar iteration 4 closes the arguments object to the catalog's declared names and types`() {
        val schema = kotlinx.serialization.json.Json.parseToJsonElement(LlamaServerInference.RESPONSE_JSON_SCHEMA)
            as kotlinx.serialization.json.JsonObject
        val props = schema["properties"] as kotlinx.serialization.json.JsonObject
        // Everything but `arguments` is iteration 3's envelope: same fields, same order, and no
        // per-tool alternatives (an anyOf draft stalled gemma-2-2b-it — ADR-093).
        assertEquals(
            listOf("intent", "requestedTool", "target", "confidence", "language", "ambiguityState", "responseMode", "arguments"),
            props.keys.toList(),
        )
        assertFalse(LlamaServerInference.RESPONSE_JSON_SCHEMA.contains("anyOf\":[{\"type\":\"object"))
        val arguments = props["arguments"] as kotlinx.serialization.json.JsonObject
        assertEquals("false", arguments["additionalProperties"].toString(), "no invented argument keys")
        val declared = (arguments["properties"] as kotlinx.serialization.json.JsonObject)
        assertEquals(MvpToolCatalog.ALL.flatMap { it.schema.parameters.keys }.toSet(), declared.keys)
        // The two measured failures, as schema facts.
        assertEquals("{\"type\":\"boolean\"}", declared["power"].toString())
        assertFalse(declared.containsKey("current_temperature"))
        assertNull(arguments["required"], "every argument is optional here; which tool needs which is L5's")
    }

    @Test
    fun `the decodable tool names are exactly the frozen catalog, in catalog order`() {
        // Drift guard: the decode shape names the catalog in-prompt-adjacent form, so a catalog
        // change must not silently leave the grammar admitting a tool that no longer exists (or
        // missing one that does). One source of truth is asserted against, not trusted.
        val enumerated = Regex("\\\"enum\\\":\\[(.*?)]")
            .find(LlamaServerInference.REQUESTED_TOOL_SCHEMA)!!
            .groupValues[1]
            .split(",")
            .map { it.trim().trim('"') }
        assertEquals(MvpToolCatalog.ALL.map { it.name }, enumerated)
        // The defect this change removes, stated as a negative: the four-character string
        // "null" is not a member of the decodable set.
        assertFalse(enumerated.contains("null"))
    }

    // ---------------------------------------------------------------- fail-closed

    @Test
    fun `connection refused fails closed - structured AI_ERROR at the provider seam`() {
        // Port 1 on localhost is reserved (no listener possible); a refused connection is
        // deterministic here.
        val engine = LlamaServerInference(baseUrl = "http://127.0.0.1:1")
        val provider = OnDeviceSlmProvider(modelHandle = engine)
        val pack = SlmTestPacks.packFor("set the temperature to 22")

        val thrown = assertFailsWith<SlmProviderException> { provider.generate(pack) }
        assertEquals(ErrorType.AI_ERROR, thrown.error.type)
        assertEquals("L3", thrown.error.layer)
        assertContains(thrown.error.internalDetail, "llama-server unreachable")
    }

    @Test
    fun `a schema the server refuses fails closed - never a silently unconstrained decode`() {
        // Probed live (ADR-033 D1): llama-server answers an unrecognized json_schema with a hard
        // HTTP 400 rather than dropping the grammar and decoding unconstrained. The engine maps
        // any non-2xx onto a throw (→ structured AI_ERROR at the provider seam), so a schema the
        // decoder cannot honour produces NO intent at all — never an ungrammared one.
        val body = """{"error":{"code":400,"message":"Unrecognized schema: ..."}}"""
        val (baseUrl, server) = serve(400, body)
        server.use {
            val engine = LlamaServerInference(baseUrl = baseUrl)
            val thrown = assertFailsWith<IllegalStateException> { engine.run("p") }
            assertContains(thrown.message!!, "HTTP 400")
        }
    }

    @Test
    fun `http error status fails closed`() {
        val (baseUrl, server) = serve(500, """{"error":"boom"}""")
        server.use {
            val engine = LlamaServerInference(baseUrl = baseUrl)
            val thrown = assertFailsWith<IllegalStateException> { engine.run("p") }
            assertContains(thrown.message!!, "HTTP 500")
        }
    }

    @Test
    fun `non-json response fails closed`() {
        val (baseUrl, server) = serve(200, "<html>not json</html>")
        server.use {
            val engine = LlamaServerInference(baseUrl = baseUrl)
            val thrown = assertFailsWith<IllegalStateException> { engine.run("p") }
            assertContains(thrown.message!!, "not a parseable chat completion")
        }
    }

    @Test
    fun `empty content fails closed`() {
        val (baseUrl, server) = serve(200, okBody(""))
        server.use {
            val engine = LlamaServerInference(baseUrl = baseUrl)
            val thrown = assertFailsWith<IllegalStateException> { engine.run("p") }
            assertContains(thrown.message!!, "no choices[0].message.content")
        }
    }
}

/** Minimal ContextPack fixture the engine-level fail-closed test needs (spec §9 shapes). */
private object SlmTestPacks {
    fun packFor(utterance: String): com.aurocopilot.agent.context.ContextPack {
        val turn = com.aurocopilot.agent.conversation.ConversationTurnSummary(
            turnId = java.util.UUID.randomUUID(),
            utteranceSummary = utterance,
            outcome = "COMPLETED",
        )
        return com.aurocopilot.agent.context.ContextPack(
            schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
            turnId = java.util.UUID.randomUUID(),
            coarseDomains = emptyList(),
            conversationContext = com.aurocopilot.agent.context.ConversationContext(
                turns = listOf(turn),
                sessionId = java.util.UUID.randomUUID(),
            ),
            vehicleContext = null,
            userContext = null,
            knowledgeContext = null,
            temporalContext = null,
            drivingContext = null,
            tokenBudget = 2048,
            assembledAt = java.time.Instant.parse("2026-09-12T00:00:00Z"),
        )
    }
}
