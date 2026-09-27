package com.aurocopilot.app

import com.aurocopilot.app.engine.LocalAsrServerInference
import com.aurocopilot.voice.AudioChunk
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * P14 (ADR-061): the local ASR transport, tested against a scripted local `HttpServer` — no
 * engine, no model, no audio hardware. The same posture as `LlamaServerInferenceTest`: the
 * request SHAPE and the fail-closed contract are what this class owns; whether an engine
 * recognises speech is the benchmark track's question (ADR-058), not this wiring's.
 */
class LocalAsrServerInferenceTest {

    private class Captured {
        var body: ByteArray = ByteArray(0)
        var contentType: String? = null
        var path: String? = null
    }

    /** Boots a local server answering [status]/[body]; records the request it received. */
    private fun serve(status: Int, body: String, captured: Captured? = null): Pair<String, AutoCloseable> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(LocalAsrServerInference.TRANSCRIPTIONS_PATH) { exchange ->
            captured?.let {
                it.path = exchange.requestURI.path
                it.contentType = exchange.requestHeaders.getFirst("Content-Type")
                it.body = exchange.requestBody.readBytes()
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else bytes.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return "http://127.0.0.1:${server.address.port}" to AutoCloseable { server.stop(0) }
    }

    private fun speech(text: String): List<AudioChunk> {
        // 16-bit little-endian PCM, sample rate default: the transport's real input shape.
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2] = ch.code.toByte() }
        return listOf(AudioChunk(bytes))
    }

    @Test
    fun `transcribes through a multipart WAV request and returns the engine text`() {
        val captured = Captured()
        val (baseUrl, server) = serve(200, """{"text":"  set the temperature to 22  "}""", captured)
        server.use {
            val result = LocalAsrServerInference(baseUrl = baseUrl).transcribe(speech("set the temperature to 22"))

            assertEquals("set the temperature to 22", result, "the response text is trimmed, not invented")
            assertEquals(LocalAsrServerInference.TRANSCRIPTIONS_PATH, captured.path)
            assertTrue(captured.contentType!!.startsWith("multipart/form-data; boundary="), captured.contentType!!)

            // The WAVE payload must be a WAV an engine can trust, not raw PCM it has to sniff.
            val body = captured.body.toString(StandardCharsets.ISO_8859_1)
            assertTrue(body.contains("RIFF"), "the payload carries a RIFF header")
            assertTrue(body.contains("WAVE"), "the payload carries a WAVE header")
            assertTrue(body.contains("filename=\"audio.wav\""), "the file part names the artifact")
            assertTrue(body.contains("name=\"model\""), "the model field the endpoint expects is present")
            assertTrue(body.trimEnd().endsWith("--"), "the multipart body is terminated")
        }
    }

    @Test
    fun `an http error fails closed`() {
        val (baseUrl, server) = serve(500, """{"error":"engine exploded"}""")
        server.use {
            val failure = assertFailsWith<IllegalStateException> {
                LocalAsrServerInference(baseUrl = baseUrl).transcribe(speech("hello"))
            }
            assertTrue(failure.message!!.contains("HTTP 500"), failure.message!!)
        }
    }

    @Test
    fun `a non-json response fails closed`() {
        val (baseUrl, server) = serve(200, "<html>not a transcription</html>")
        server.use {
            assertFailsWith<IllegalStateException> {
                LocalAsrServerInference(baseUrl = baseUrl).transcribe(speech("hello"))
            }
        }
    }

    @Test
    fun `a blank transcription fails closed rather than returning nothing`() {
        val (baseUrl, server) = serve(200, """{"text":"   "}""")
        server.use {
            assertFailsWith<IllegalStateException> {
                LocalAsrServerInference(baseUrl = baseUrl).transcribe(speech("hello"))
            }
        }
    }

    @Test
    fun `an unreachable engine fails closed`() {
        // Port 1 is reserved and never listening: a deterministic connection refusal.
        assertFailsWith<IllegalStateException> {
            LocalAsrServerInference(baseUrl = "http://127.0.0.1:1").transcribe(speech("hello"))
        }
    }

    @Test
    fun `an empty capture is refused and a mixed-rate utterance is not guessed at`() {
        val engine = LocalAsrServerInference()
        assertFailsWith<IllegalStateException> { engine.transcribe(emptyList()) }
        assertFailsWith<IllegalStateException> {
            engine.transcribe(listOf(AudioChunk(ByteArray(4), 16_000), AudioChunk(ByteArray(4), 44_100)))
        }
    }

    @Test
    fun `the default endpoint is loopback only`() {
        assertTrue(
            LocalAsrServerInference.DEFAULT_BASE_URL.startsWith("http://127.0.0.1:"),
            "ADR-005: the runtime is fully local — a non-loopback default would be a remote fallback",
        )
    }
}
