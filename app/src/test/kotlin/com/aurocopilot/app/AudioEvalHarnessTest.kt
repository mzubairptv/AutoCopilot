package com.aurocopilot.app

import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.app.eval.AudioClips
import com.aurocopilot.app.eval.cer
import com.aurocopilot.app.eval.runAudioEval
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ADR-107: the audio eval harness itself, against a stub recognizer (an in-process HTTP server in the
 * whisper-server shape) and the scripted model — so the harness that CI runs on real engines is proven
 * to score what happened: a nicety passes, and a command that set the WRONG value is a failure AND a
 * wrong action. Also: the language field reaches the recognizer, and the error rate is computed on
 * normalised text.
 */
class AudioEvalHarnessTest {

    private val repoRoot: Path = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }

    private fun withStubAsr(transcript: String, block: (url: String, languages: List<String>) -> Unit) {
        val languages = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/audio/transcriptions") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.ISO_8859_1)
            Regex("""name="language"\r\n\r\n([a-z]+)""").find(body)?.let { languages += it.groupValues[1] }
            val reply = "{\"text\": \"$transcript\"}".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}", languages)
        } finally {
            server.stop(0)
        }
    }

    private val corpus = AudioClips.load(repoRoot.resolve("eval/audio")).second
    private val bundle = Files.readString(repoRoot.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"))

    @Test
    fun `a heard nicety passes and the recognizer is told the driver's language`() {
        withStubAsr("hello") { url, languages ->
            val rows = runAudioEval(corpus.filter { it.entry.id == "en-hello" || it.entry.id == "ur-hello" }, bundle, "", url, null, SlmBinding.FAKE)
            assertTrue(rows.all { it.pass }, rows.toString())
            assertFalse(rows.any { it.wrongAction })
            assertEquals(listOf("en", "ur"), languages)
        }
    }

    @Test
    fun `a command heard as another value is a failure but no longer a wrong action`() {
        // The clip asks for 22; the "recognizer" hears 24. Before ADR-112 the scripted chain set 24 —
        // a wrong action. Now the spoken write asks "Set the temperature to 24?", the driver (who
        // asked for 22) says no, and nothing changes: still a failed task, but no wrong action.
        withStubAsr("set the temperature to 24") { url, _ ->
            val row = runAudioEval(corpus.filter { it.entry.id == "en-cmd-temp" }, bundle, "", url, null, SlmBinding.FAKE).single()
            assertFalse(row.pass, row.toString())
            assertFalse(row.wrongAction, row.toString())
            assertEquals("Set the temperature to 24? Say yes or no.", row.reply)
            assertTrue(row.askedWrongValue, "ADR-117: the caught mishearing is counted")
            assertEquals(null, row.transcriptConfidence, "the loopback transport reports no confidence")
            assertTrue(row.endpoint.startsWith("END_OF_SPEECH"), row.endpoint)
        }
    }

    @Test
    fun `a correctly heard command asks with its value, is confirmed and passes`() {
        withStubAsr("set the temperature to 22") { url, _ ->
            val row = runAudioEval(corpus.filter { it.entry.id == "en-cmd-temp" }, bundle, "", url, null, SlmBinding.FAKE).single()
            assertTrue(row.pass, row.toString())
            assertFalse(row.wrongAction, row.toString())
            assertEquals("Set the temperature to 22? Say yes or no.", row.reply)
            assertTrue(row.detail.startsWith("asked 22.0;"), row.detail)
            assertFalse(row.askedWrongValue, row.toString())
        }
    }

    @Test
    fun `the error rate is on normalised text`() {
        assertEquals(0.0, cer("Set the temperature to 22.", "set the temperature to 22"))
        assertEquals(0.0, cer("ٹمپریچر ۲۲", "ٹمپريچر 22"))
        assertTrue(cer("hello", "goodbye") > 0.5)
    }
}
