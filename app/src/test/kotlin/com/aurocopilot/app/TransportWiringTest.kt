package com.aurocopilot.app

import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.app.engine.LocalAsrServerInference
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.domain.Language
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.InteractionResult
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * P13/P14 (ADR-060, ADR-061): the transport seams end-to-end through the composition root.
 *
 * This is the test class the wiring rung exists to make possible. Before it, the SLM's
 * device-capable transport had **no production caller** (rung 27's attempt bound the
 * `java.net.http` JVM transport instead) and the ASR port had **no real implementation at
 * all**. Here a real transport is selected the way a configured build selects it — through
 * the closed enum and a base URL — and driven through the graph, against scripted local
 * servers. No engine and no model are needed: what is under test is the WIRING, and whether
 * an unreachable engine fails closed or quietly reads a script.
 */
class TransportWiringTest {

    // ---------------------------------------------------------------- servers

    private fun serveChat(status: Int, body: String): Pair<String, AutoCloseable> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(LlamaServerInference.CHAT_COMPLETIONS_PATH) { exchange ->
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else bytes.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return "http://127.0.0.1:${server.address.port}" to AutoCloseable { server.stop(0) }
    }

    private fun serveAsr(status: Int, body: String): Pair<String, AutoCloseable> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(LocalAsrServerInference.TRANSCRIPTIONS_PATH) { exchange ->
            exchange.requestBody.readBytes() // drain, so the client's write completes
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else bytes.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return "http://127.0.0.1:${server.address.port}" to AutoCloseable { server.stop(0) }
    }

    private fun okChatBody(content: String): String =
        """{"choices":[{"message":{"role":"assistant","content":${LlamaServerInference.jsonString(content)}}}]}"""

    /** Fixture-shaped audio: high-byte text, which the fixture decodes and the WAV path ignores. */
    private fun speech(text: String): List<AudioChunk> {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return listOf(AudioChunk(bytes))
    }

    // -------------------------------------------------------------------- SLM

    @Test
    fun `the device transport reached through the seam answers a turn`() {
        val envelope = DemoSlmScripts.standard().getValue("set the temperature to 24")
        val (baseUrl, server) = serveChat(200, okChatBody(envelope))
        server.use {
            val graph = AuroCopilotGraph(
                modelScript = DemoSlmScripts.standard(),
                deterministicCommands = false, // ADR-127: the model transport is what this proves
                // Exactly what a build with the device transport configured produces.
                slmBinding = SlmBinding.LLAMA_SERVER_DEVICE,
                slmBaseUrl = baseUrl,
            )
            assertIs<OnDeviceSlmProvider>(graph.model, "the enum selection binds the real provider")

            val session = graph.textTurns.openSession()
            val outcome = graph.textTurns.process(session, "set the temperature to 24", Language.EN)

            assertTrue(
                graph.auditLog.events().none { it.type == SecurityEventType.MODEL_FAILURE },
                "an envelope that arrived and decoded must leave no model-failure audit event",
            )
            // The strongest available proof that the model's envelope reached the frozen
            // chain: a verified SET, not merely a reply string.
            assertIs<CommandResult.Verified>(
                outcome.result,
                "the device transport's envelope drove the chain to a verified command: ${outcome.response.text}",
            )
        }
    }

    @Test
    fun `an unreachable model endpoint fails closed instead of falling back to the script`() {
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            deterministicCommands = false, // ADR-127: a model failure is what this proves
            slmBinding = SlmBinding.LLAMA_SERVER_DEVICE,
            // Port 1 is reserved and never listening: a deterministic refusal.
            slmBaseUrl = "http://127.0.0.1:1",
        )
        val session = graph.textTurns.openSession()
        val outcome = graph.textTurns.process(session, "set the temperature to 24", Language.EN)

        assertTrue(
            graph.auditLog.events().any { it.type == SecurityEventType.MODEL_FAILURE },
            "a dead engine is a stated MODEL_FAILURE — never a silent scripted success",
        )
        assertTrue(
            outcome.result !is CommandResult.Verified,
            "no verified command without a model that answered: ${outcome.response.text}",
        )
    }

    // -------------------------------------------------------------------- ASR

    @Test
    fun `the real ASR transport reached through the seam transcribes a spoken turn`() = runBlocking {
        val (asrUrl, server) = serveAsr(200, """{"text":"set the temperature to 24"}""")
        server.use {
            val graph = AuroCopilotGraph(
                modelScript = DemoSlmScripts.standard(),
                asrBinding = AsrBinding.LOCAL_SERVER,
                asrServerBaseUrl = asrUrl,
            )

            val result = graph.voiceSession.interaction(speech("spoken audio, not text"))
            val speaking = assertIs<InteractionResult.Speaking>(result)
            assertEquals("set the temperature to 24", speaking.transcript.text, "the transcript came from the engine")
            assertNull(graph.voiceSession.lastAsrFailure)
        }
    }

    @Test
    fun `an unreachable ASR engine is STATED and never falls back to the fixture`() = runBlocking {
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            asrBinding = AsrBinding.LOCAL_SERVER,
            asrServerBaseUrl = "http://127.0.0.1:1",
        )

        // The fixture would have decoded this audio's high bytes as text and produced a
        // Speaking turn. That is exactly the outcome this asserts does NOT happen: a broken
        // engine must not present as a working one.
        val result = graph.voiceSession.interaction(speech("set the temperature to 24"))

        assertEquals(InteractionResult.NoSpeech, result)
        assertEquals("AsrProviderException", graph.voiceSession.lastAsrFailure)
        assertEquals(
            com.aurocopilot.voice.VoiceSessionState.IDLE,
            graph.voiceSession.currentState,
            "the session must stay usable after a dead engine",
        )
    }

    @Test
    fun `the default rung keeps the fixture and states no failure`() = runBlocking {
        val graph = AuroCopilotGraph(modelScript = DemoSlmScripts.standard())

        val result = graph.voiceSession.interaction(speech("set the temperature to 24"))
        val speaking = assertIs<InteractionResult.Speaking>(result)
        assertEquals("set the temperature to 24", speaking.transcript.text)
        assertNull(graph.voiceSession.lastAsrFailure)
    }
}
