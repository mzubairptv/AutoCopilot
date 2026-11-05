package com.aurocopilot.agent.mcp

import com.aurocopilot.agent.conversation.CommandTurnOutcome
import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.agent.routing.ToolDescriptors
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ParameterSpec
import com.aurocopilot.domain.ParameterType
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.ToolRegistry
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One `tools/call`, decoded: the tool, its still-untrusted arguments, and the driver's own words. */
data class McpToolRequest(
    val toolName: String,
    val arguments: Map<String, Value>,
    val utterance: String,
    val language: Language?,
)

/**
 * ADR-129: the catalog as a Model Context Protocol server: `initialize`, `ping`, `tools/list`, `tools/call`,
 * JSON-RPC 2.0, handshake revisions up to 2025-11-25. This class is one message in, one message out. It
 * opens no socket and starts no process, so reaching it takes code already inside this process (MCP allows
 * a custom transport). `McpStdioMain` adds the standard stdio transport for local development.
 *
 * ## Hand-written, not the official SDK
 *
 * `io.modelcontextprotocol:kotlin-sdk` targets JVM, Native, JS and Wasm and does not list Android, and it
 * is built on Ktor. `ModuleBoundaryTest` keeps network-capable libraries out of `:agent`. The handful of
 * messages needed here fit in kotlinx.serialization, already on this module's classpath. Same choice as
 * `tools/mcp/aaos_eval_mcp.py`.
 *
 * ## What a client cannot do
 *
 * [invoke] is bound to `CommandTurnProcessor.invokeTool`, the same route a decoded intent takes:
 *  - a sentence is required (`_meta`, [META_UTTERANCE]) because write grounding reads it, and a call with
 *    none could never be grounded. There is no default. The client asserts this text, so it is NOT proof the
 *    driver said it: a forged sentence can satisfy grounding. The confirmation below is the real gate;
 *  - every write is confirmed first, as a spoken one is. The result says so, and the correlation id stays
 *    off the wire: only the host's [onPendingConfirmation] gets it, for the driver's own yes or no through
 *    `processConfirmation`. No tool, argument or method on this server can answer a confirmation;
 *  - success wording comes from the responder, which grants it only to a verified result.
 */
class LocalMcpServer(
    private val registry: ToolRegistry,
    private val invoke: (McpToolRequest) -> CommandTurnOutcome,
    private val onPendingConfirmation: (PendingConfirmation) -> Unit = {},
) {

    private val json = Json { encodeDefaults = true }

    private var initialized = false

    /** Handles one JSON-RPC message. Returns the response, or null for a notification. Never throws. */
    fun handle(message: String): String? {
        val root = try {
            json.parseToJsonElement(message)
        } catch (_: SerializationException) {
            return error(JsonNull, PARSE_ERROR, "Parse error")
        }
        // JSON-RPC batching was removed from MCP in revision 2025-06-18.
        val request = root as? JsonObject ?: return error(JsonNull, INVALID_REQUEST, "Expected one JSON-RPC object")
        val id = request["id"]
        val method = (request["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val validVersion = (request["jsonrpc"] as? JsonPrimitive)?.content == "2.0"
        if (!validVersion || method == null) return error(id ?: JsonNull, INVALID_REQUEST, "Invalid JSON-RPC request")

        // A notification has no id and gets no response, whatever it says.
        if (id == null) return null
        val validId = id is JsonPrimitive && id !is JsonNull && (id.isString || id.doubleOrNull?.isFinite() == true)
        if (!validId) return error(JsonNull, INVALID_REQUEST, "Request id must be a string or number")

        val params = when (val raw = request["params"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> raw
            else -> return error(id, INVALID_PARAMS, "params must be an object")
        }
        return try {
            when (method) {
                "initialize" -> initialize(id, params)
                "ping" -> result(id, JsonObject(emptyMap()))
                "tools/list" -> afterInitialize(id) { listTools(id, params) }
                "tools/call" -> afterInitialize(id) { callTool(id, params) }
                else -> error(id, METHOD_NOT_FOUND, "Method not found: $method")
            }
        } catch (_: RuntimeException) {
            // Internal detail never crosses this boundary (Part 21).
            error(id, INTERNAL_ERROR, "Internal error")
        }
    }

    private fun initialize(id: JsonElement, params: JsonObject): String {
        if (initialized) return error(id, INVALID_REQUEST, "Already initialized")
        val requested = (params["protocolVersion"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return error(id, INVALID_PARAMS, "protocolVersion is required")
        initialized = true
        return result(
            id,
            buildJsonObject {
                // Lifecycle: the same version if supported, otherwise the latest this server supports.
                put("protocolVersion", if (requested in SUPPORTED_VERSIONS) requested else SUPPORTED_VERSIONS.first())
                putJsonObject("capabilities") {
                    putJsonObject("tools") { put("listChanged", false) }
                }
                putJsonObject("serverInfo") {
                    put("name", SERVER_NAME)
                    put("version", SERVER_VERSION)
                }
                put(
                    "instructions",
                    "Every tools/call must carry the sentence it acts on in _meta[\"$META_UTTERANCE\"]. " +
                        "Writes are never executed by a call: they wait for the driver's confirmation.",
                )
            },
        )
    }

    private fun afterInitialize(id: JsonElement, body: () -> String): String =
        if (initialized) body() else error(id, INVALID_REQUEST, "Not initialized")

    private fun listTools(id: JsonElement, params: JsonObject): String {
        // One page, always: no cursor was ever issued, so any cursor is invalid.
        if (params["cursor"] != null) return error(id, INVALID_PARAMS, "Invalid cursor")
        return result(
            id,
            buildJsonObject {
                put("tools", buildJsonArray { registry.all.forEach { add(describe(it)) } })
            },
        )
    }

    /** One catalog entry as an MCP tool. Read from the registry, so it cannot drift from what L5 enforces. */
    private fun describe(tool: Tool): JsonObject = buildJsonObject {
        put("name", tool.name)
        ToolDescriptors.of(tool.name)?.let { put("description", it.description) }
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                for ((name, spec) in tool.schema.parameters) put(name, parameterSchema(spec))
            }
            putJsonArray("required") {
                tool.schema.parameters.filterValues { it.required }.keys.forEach { add(it) }
            }
            put("additionalProperties", false)
        }
        val readOnly = tool.execution == ExecutionSemantics.GET_PROPERTY
        putJsonObject("annotations") {
            put("readOnlyHint", readOnly)
            // A comfort setting is not destructive: the driver can see it and set it back.
            put("destructiveHint", false)
            put("idempotentHint", true)
            put("openWorldHint", false)
        }
    }

    private fun parameterSchema(spec: ParameterSpec): JsonObject = buildJsonObject {
        when (spec.type) {
            ParameterType.NUMBER -> {
                put("type", "number")
                spec.min?.let { put("minimum", it) }
                spec.max?.let { put("maximum", it) }
            }
            ParameterType.BOOLEAN -> put("type", "boolean")
            ParameterType.STRING -> put("type", "string")
            ParameterType.ENUM -> {
                put("type", "string")
                putJsonArray("enum") { spec.enumValues.orEmpty().forEach { add(it) } }
            }
        }
    }

    private fun callTool(id: JsonElement, params: JsonObject): String {
        val name = (params["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return error(id, INVALID_PARAMS, "name is required")
        if (!registry.isKnown(name)) return error(id, INVALID_PARAMS, "Unknown tool: $name")
        val rawArguments = when (val raw = params["arguments"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> raw
            else -> return error(id, INVALID_PARAMS, "arguments must be an object")
        }
        val meta = params["_meta"] as? JsonObject
        val utterance = (meta?.get(META_UTTERANCE) as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.isNotBlank() }
            ?: return error(id, INVALID_PARAMS, "_meta[\"$META_UTTERANCE\"] is required: a call acts on the driver's words")
        val language = when (val raw = meta?.get(META_LANGUAGE)) {
            null -> null
            else -> try {
                Language.fromWire((raw as? JsonPrimitive)?.content.orEmpty())
            } catch (_: IllegalArgumentException) {
                return error(id, INVALID_PARAMS, "Unknown language") // closed enum (spec §0)
            }
        }
        val arguments = LinkedHashMap<String, Value>()
        for ((key, element) in rawArguments) {
            arguments[key] = toValue(element) ?: return result(
                id,
                failure(McpCallStatus.NOT_EXECUTED, "Argument '$key' must be a single value"),
            )
        }
        val outcome = try {
            invoke(McpToolRequest(name, arguments, utterance, language))
        } catch (_: RuntimeException) {
            return result(id, failure(McpCallStatus.FAILED, "The tool call could not be completed"))
        }
        outcome.pendingConfirmation?.let(onPendingConfirmation)
        return result(id, toolResult(name, outcome))
    }

    /**
     * Strict, unlike the model's decoder: the JSON string "22" stays a string, so L5 refuses it as a
     * wrong type rather than reading it as a number. Arrays and objects have no [Value]: null here.
     */
    private fun toValue(element: JsonElement): Value? = when (element) {
        is JsonNull -> Value.NullValue
        is JsonPrimitive -> when {
            element.isString -> Value.StringValue(element.content)
            element.booleanOrNull != null -> Value.BooleanValue(element.booleanOrNull!!)
            // JSON has no NaN or infinity, though a lenient reader may produce them ("1e999" does).
            element.doubleOrNull?.isFinite() == true -> Value.NumberValue(element.doubleOrNull!!)
            else -> null
        }
        else -> null
    }

    private fun toolResult(name: String, outcome: CommandTurnOutcome): JsonObject {
        val status = statusOf(outcome)
        return buildJsonObject {
            putJsonArray("content") {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", outcome.response.text)
                    },
                )
            }
            putJsonObject("structuredContent") {
                put("status", status.name)
                put("tool", name)
                put("language", outcome.response.language.name)
                outcome.routing?.finding?.let { put("finding", it.name) }
                when (val done = outcome.result) {
                    is CommandResult.ReadResult -> put("observed", toJson(done.observed))
                    is CommandResult.Verified -> {
                        put("observed", done.record.observedValue?.let { toJson(it) } ?: JsonNull)
                        put("verification", done.record.state.name)
                        // ADR-133: the state holds, but a client must be able to tell that nothing moved.
                        put("alreadyAtTarget", done.alreadyAtTarget)
                    }
                    is CommandResult.ExecutedUnverified -> {
                        put("observed", done.record.observedValue?.let { toJson(it) } ?: JsonNull)
                        // ADR-133: CLOSE_MATCH is not success, and a client must be able to tell it from a miss.
                        put("verification", done.record.state.name)
                    }
                    else -> Unit
                }
                outcome.groupRead?.let { members ->
                    put(
                        "readings",
                        JsonArray(
                            members.map { member ->
                                buildJsonObject {
                                    put("capability", member.capabilityId)
                                    put("value", member.observed?.let { toJson(it) } ?: JsonNull)
                                }
                            },
                        ),
                    )
                }
            }
            put("isError", status.isError)
        }
    }

    private fun statusOf(outcome: CommandTurnOutcome): McpCallStatus = when (outcome.result) {
        is CommandResult.Verified -> McpCallStatus.VERIFIED
        is CommandResult.ReadResult -> McpCallStatus.READ
        is CommandResult.ConfirmationRequired -> McpCallStatus.CONFIRMATION_REQUIRED
        is CommandResult.ExecutedUnverified -> McpCallStatus.UNVERIFIED
        is CommandResult.Denied -> McpCallStatus.DENIED
        is CommandResult.Refused -> McpCallStatus.REFUSED
        null -> when {
            outcome.groupRead == null -> McpCallStatus.NOT_EXECUTED
            // Every member denied or refused: nothing was read, so this is no success.
            outcome.groupRead.none { it.observed != null } -> McpCallStatus.DENIED
            else -> McpCallStatus.READ
        }
    }

    private fun failure(status: McpCallStatus, text: String): JsonObject = buildJsonObject {
        putJsonArray("content") {
            add(
                buildJsonObject {
                    put("type", "text")
                    put("text", text)
                },
            )
        }
        putJsonObject("structuredContent") { put("status", status.name) }
        put("isError", true)
    }

    private fun toJson(value: Value): JsonElement = when (value) {
        is Value.StringValue -> JsonPrimitive(value.v)
        is Value.NumberValue -> JsonPrimitive(value.v)
        is Value.BooleanValue -> JsonPrimitive(value.v)
        Value.NullValue -> JsonNull
    }

    private fun result(id: JsonElement, result: JsonObject): String =
        json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("result", result)
            },
        )

    private fun error(id: JsonElement, code: Int, message: String): String =
        json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                putJsonObject("error") {
                    put("code", code)
                    put("message", message)
                }
            },
        )

    companion object {
        /** Handshake revisions, newest first. 2026-07-28 negotiates differently and is not implemented. */
        val SUPPORTED_VERSIONS: List<String> = listOf("2025-11-25", "2025-06-18", "2025-03-26")

        const val SERVER_NAME: String = "aurocopilot-vehicle"
        const val SERVER_VERSION: String = "1"

        /** Required on every `tools/call`: the driver's own sentence. */
        const val META_UTTERANCE: String = "com.aurocopilot/utterance"

        /** Optional: the register to reply in (EN, UR_SCRIPT, ROMAN_UR, MIXED). Read from the words otherwise. */
        const val META_LANGUAGE: String = "com.aurocopilot/language"

        const val PARSE_ERROR: Int = -32700
        const val INVALID_REQUEST: Int = -32600
        const val METHOD_NOT_FOUND: Int = -32601
        const val INVALID_PARAMS: Int = -32602
        const val INTERNAL_ERROR: Int = -32603
    }
}

/**
 * How one call ended. Closed. Only VERIFIED says the car reports what was asked, and a client must read
 * `alreadyAtTarget` to know whether the write moved it (ADR-133). CONFIRMATION_REQUIRED says nothing has
 * changed yet. Everything that did not do what was asked is an MCP tool error.
 */
enum class McpCallStatus(val isError: Boolean) {
    VERIFIED(false),
    READ(false),
    CONFIRMATION_REQUIRED(false),
    UNVERIFIED(true),
    DENIED(true),
    REFUSED(true),
    NOT_EXECUTED(true),
    FAILED(true),
}
