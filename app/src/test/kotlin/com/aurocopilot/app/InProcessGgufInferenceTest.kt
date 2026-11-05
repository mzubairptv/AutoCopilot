package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.InProcessGgufInference
import com.aurocopilot.app.engine.InProcessGgufInference.Availability
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.app.engine.NativeGgufEngine
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandResult
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Plan Phase 2: the in-process engine's contract, proven on the JVM through a fake native seam
 * (the real library only exists in a device build). What is proven: every absence is a stated
 * failure, the decode contract handed to native is the measured transport's, the model loads
 * once, and the composed graph turns a missing model into a MODEL_FAILURE turn — never a crash.
 */
class InProcessGgufInferenceTest {

    private class FakeNative(
        var available: Boolean = true,
        var loadResult: Long = 42L,
        var reply: String? = """{"requestedTool":null}""",
    ) : NativeGgufEngine {
        var loads = 0
        var frees = 0
        var lastSystem: String? = null
        var lastSchema: String? = null
        var lastMaxTokens: Int = -1
        override fun isAvailable() = available
        override fun load(modelPath: String, contextTokens: Int, threads: Int): Long { loads++; return loadResult }
        override fun complete(handle: Long, system: String, user: String, jsonSchema: String, maxTokens: Int): String? {
            lastSystem = system; lastSchema = jsonSchema; lastMaxTokens = maxTokens
            return reply
        }
        override fun free(handle: Long) { frees++ }
    }

    private val modelFile = Files.createTempFile("model", ".gguf")

    @Test
    fun `a missing model file is stated, never a crash`() {
        val engine = InProcessGgufInference(modelFile.resolveSibling("absent.gguf"), native = FakeNative())
        assertEquals(Availability.MODEL_FILE_ABSENT, engine.availability())
        val failure = assertFailsWith<IllegalStateException> { engine.run("prompt") }
        assertTrue("model file absent: absent.gguf" in failure.message.orEmpty(), failure.message)
        assertTrue(modelFile.parent.toString() !in failure.message.orEmpty(), "the private path is never in the message (§22)")
    }

    @Test
    fun `a build without the native library states it`() {
        val engine = InProcessGgufInference(modelFile, native = FakeNative(available = false))
        assertEquals(Availability.NATIVE_ENGINE_ABSENT, engine.availability())
        assertFailsWith<IllegalStateException> { engine.run("prompt") }
    }

    @Test
    fun `a model that will not load fails once and stays failed`() {
        val native = FakeNative(loadResult = 0L)
        val engine = InProcessGgufInference(modelFile, native = native)
        assertFailsWith<IllegalStateException> { engine.run("a") }
        assertFailsWith<IllegalStateException> { engine.run("b") }
        assertEquals(1, native.loads, "a failed load is not retried on every turn")
        assertEquals(Availability.LOAD_FAILED, engine.availability())
    }

    @Test
    fun `native gets the measured transport's decode contract and the model loads once`() {
        val native = FakeNative()
        val engine = InProcessGgufInference(modelFile, native = native)
        assertEquals(Availability.NOT_LOADED, engine.availability())
        engine.run("one")
        engine.run("two")
        assertEquals(1, native.loads)
        assertEquals(Availability.READY, engine.availability())
        assertEquals(LlamaServerInference.ENVELOPE_PREAMBLE, native.lastSystem)
        assertEquals(LlamaServerInference.RESPONSE_JSON_SCHEMA, native.lastSchema)
        assertEquals(LlamaServerInference.DEFAULT_MAX_TOKENS, native.lastMaxTokens)
    }

    @Test
    fun `blank output is a failure, not an empty envelope`() {
        val engine = InProcessGgufInference(modelFile, native = FakeNative(reply = "  "))
        assertFailsWith<IllegalStateException> { engine.run("p") }
    }

    @Test
    fun `close frees the model once and refuses later use`() {
        val native = FakeNative()
        val engine = InProcessGgufInference(modelFile, native = native)
        engine.run("p")
        engine.close()
        engine.close()
        assertEquals(1, native.frees)
        assertEquals(Availability.CLOSED, engine.availability())
        assertFailsWith<IllegalStateException> { engine.run("p") }
    }

    @Test
    fun `the binding requires a model path`() {
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), slmBinding = SlmBinding.IN_PROCESS_GGUF)
        }
    }

    /** ADR-130 D3: the deterministic path does not depend on any model, so swapping or losing one cannot break it. */
    @Test
    fun `a closed command is verified through the parser with no model file and the engine is never loaded`() {
        val graph = AuroCopilotGraph(
            modelScript = emptyMap(),
            slmBinding = SlmBinding.IN_PROCESS_GGUF,
            slmModelDirectory = modelFile.parent.resolve("no-models-here"),
        )
        val outcome = graph.textTurns.process(graph.textTurns.openSession(), "set the temperature to 24")
        assertIs<CommandResult.Verified>(outcome.result, outcome.response.text)
        assertEquals(Availability.MODEL_FILE_ABSENT, graph.inProcessEngine?.availability())
        assertTrue(graph.auditLog.events().none { it.type == SecurityEventType.MODEL_FAILURE })
        graph.close()
    }

    @Test
    fun `a graph whose model is absent states MODEL_FAILURE and keeps working`() {
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            deterministicCommands = false, // ADR-127: a model failure is what this proves
            slmBinding = SlmBinding.IN_PROCESS_GGUF,
            slmModelDirectory = modelFile.parent.resolve("no-models-here"),
        )
        assertNotNull(graph.inProcessEngine)
        val outcome = graph.textTurns.process(graph.textTurns.openSession(), "set the temperature to 22")
        assertNull(outcome.result, "no model, no command")
        assertTrue(graph.auditLog.events().any { it.type == SecurityEventType.MODEL_FAILURE })
        graph.close()
        assertEquals(Availability.CLOSED, graph.inProcessEngine?.availability())
    }
}
