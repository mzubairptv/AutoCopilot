package com.aurocopilot.app

import com.aurocopilot.app.engine.AndroidPlatformTts
import com.aurocopilot.app.engine.PlatformTtsBinding
import com.aurocopilot.app.engine.TtsEngine
import com.aurocopilot.app.engine.TtsEngineFactory
import com.aurocopilot.app.engine.TtsSynthesisException
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.SpeechOutput
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Rung 25 (ADR-041 D5): platform TTS bound through `synthesizeToFile`, proved on a plain JVM.
 *
 * ## The split this file relies on
 *
 * [AndroidPlatformTts] never names `android.speech`; it talks to [TtsEngine], so all of its
 * behaviour is reachable here: the RIFF/WAVE parsing, every refusal, cancellation, scratch-file
 * cleanup, and the flow the session consumes. [TextToSpeechEngineFactory] is the only class that
 * touches the platform, and it cannot run in a unit test at all — the stubs throw by design. That
 * device proof stays deferred to rung 27 under ADR-036 D3, as the ladder plans.
 *
 * The last test is the capstone: a real `AuroCopilotGraph` with platform TTS opted in, driven
 * through a real voice turn, asserting that what reached the speaker is the PCM from the
 * "engine". That is the whole point of the half — a bound provider that no turn can reach would
 * be the dead-seam defect this rung already fixed once.
 */
class PlatformTtsBindingTest {

    private val turnId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val pcm = byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0)

    private fun speech(language: Language = Language.EN, text: String = "Done.") = SpeechOutput(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        turnId = turnId,
        text = text,
        targetLanguage = language,
    )

    /**
     * A `TtsEngine` that completes synchronously unless asked to hold, so the ordinary tests are
     * deterministic and only the cancellation test has to reason about timing.
     */
    private class FakeTtsEngine(
        private val wav: ByteArray,
        override val initialized: Boolean = true,
        private val languageReason: String? = null,
        private val errorReason: String? = null,
        private val completeSynchronously: Boolean = true,
        // `var`, because the FACTORY overwrites these with the callbacks the flow installs —
        // which is what a platform engine does when its listener is attached. Defaulted so the
        // refusal-path tests (which never complete an utterance) pass nothing.
        var onDone: (String) -> Unit = {},
        var onError: (String, String) -> Unit = { _, _ -> },
    ) : TtsEngine {
        var stopped = false
        var shutdown = false
        var synthesizeRequested = false
        val requestedTexts = mutableListOf<String>()

        private var pending: Pair<String, Path>? = null

        override suspend fun awaitInitialization(): Boolean = initialized

        override fun selectLanguage(languageTag: String): String? = languageReason

        override fun synthesizeToFile(text: String, target: Path, utteranceId: String) {
            synthesizeRequested = true
            requestedTexts += text
            if (errorReason != null) {
                onError(utteranceId, errorReason)
                return
            }
            if (completeSynchronously) {
                Files.write(target, wav)
                onDone(utteranceId)
            } else {
                pending = utteranceId to target
            }
        }

        /** Delivers the platform callback that a real engine sends when synthesis finishes. */
        fun completePending() {
            val (id, target) = pending ?: return
            Files.write(target, wav)
            onDone(id)
        }

        override fun stop() {
            stopped = true
        }

        override fun shutdown() {
            shutdown = true
        }
    }

    /**
     * Wires the flow's callbacks onto the engine, as the platform does when the listener is set.
     *
     * Getting this wrong is how the first draft of this file hung: a factory that returned the
     * engine without attaching anything meant the platform callback never reached
     * `CompletableDeferred`, so `synthesize` waited forever on an utterance that had already
     * finished. That is a real failure mode of the binding, not just of the fake.
     */
    private fun engineFactory(engine: FakeTtsEngine): TtsEngineFactory =
        TtsEngineFactory { done, failed ->
            engine.onDone = done
            engine.onError = failed
            engine
        }

    private fun ttsWith(
        engine: FakeTtsEngine,
        directory: Path = createTempDirectory("aaos-tts"),
        chunkSamples: Int = 2,
    ) = AndroidPlatformTts(engineFactory(engine), directory, chunkSamples) to directory

    // ------------------------------------------------------------ WAV containers

    private fun wav(
        samples: ByteArray = pcm,
        sampleRateHz: Int = 22_050,
        channels: Int = 1,
        bitsPerSample: Int = 16,
        magic: String = "RIFF",
        extraChunk: Boolean = false,
        streamingDataSize: Boolean = false,
        declaredDataSize: Int? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(magic.toByteArray(Charsets.US_ASCII))
        out.write(le32(0)) // the RIFF size field; the parser must not trust it either
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        if (extraChunk) {
            // An ODD-sized chunk before the payload: a parser that ignores the word-alignment
            // pad byte lands one byte off and decodes every following sample wrongly.
            out.write("LIST".toByteArray(Charsets.US_ASCII))
            out.write(le32(3))
            out.write("abc".toByteArray(Charsets.US_ASCII))
            out.write(0)
        }
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        out.write(le32(16))
        out.write(le16(1)) // PCM
        out.write(le16(channels))
        out.write(le32(sampleRateHz))
        out.write(le32(sampleRateHz * channels * bitsPerSample / 8))
        out.write(le16(channels * bitsPerSample / 8))
        out.write(le16(bitsPerSample))
        out.write("data".toByteArray(Charsets.US_ASCII))
        out.write(le32(if (streamingDataSize) -1 else declaredDataSize ?: samples.size))
        out.write(samples)
        return out.toByteArray()
    }

    private fun le16(value: Int) = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    private fun le32(value: Int) =
        le16(value) + le16(value shr 16)

    private fun ByteArrayOutputStream.write(bytes: ByteArray) = write(bytes, 0, bytes.size)

    /**
     * Fixture transport, matching `:voice`'s own tests: one character per 16-bit sample, carried
     * in the HIGH byte so the VAD sees speech-level amplitude. A raw `encodeToByteArray()` is the
     * wrong shape — an odd byte count is not whole samples, and `AudioChunk.samples` refuses it.
     */
    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    @Test
    fun `synthesis is emitted as chunks of PCM at the rate the engine chose`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(sampleRateHz = 22_050), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine, chunkSamples = 2)

        val chunks = tts.synthesize(speech()).toList()

        assertEquals(2, chunks.size, "8 bytes at 2 samples per chunk is two chunks: $chunks")
        assertEquals(22_050, chunks[0].sampleRateHz, "the WAV's rate, not a default")
        assertContentEquals(shortArrayOf(1, 2), chunks[0].samples)
        assertContentEquals(shortArrayOf(3, 4), chunks[1].samples)
        assertEquals(listOf("Done."), engine.requestedTexts, "the reply text is what gets synthesized")
        assertTrue(engine.shutdown, "the engine must be shut down when the flow ends")
    }

    @Test
    fun `an odd-sized chunk before the payload does not shift the decode`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(extraChunk = true), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine)

        val chunks = tts.synthesize(speech()).toList()

        // Without the word-alignment pad the parser reads "data" one byte early and this becomes
        // noise; the assertion is on the VALUES for exactly that reason.
        assertContentEquals(pcm, chunks.flatMap { it.bytes.toList() }.toByteArray())
    }

    @Test
    fun `a streaming data size is read to the end rather than refused`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(streamingDataSize = true), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine)

        val chunks = tts.synthesize(speech()).toList()

        assertContentEquals(pcm, chunks.flatMap { it.bytes.toList() }.toByteArray())
    }

    @Test
    fun `an over-declared data size is clamped to the file, not read past it`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(declaredDataSize = 9_999), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine)

        assertContentEquals(pcm, tts.synthesize(speech()).toList().flatMap { it.bytes.toList() }.toByteArray())
    }

    @Test
    fun `stereo is downmixed to mono rather than refused`() = runBlocking {
        // Frames (100, 200) and (300, 400) average to 150 and 350.
        val stereo = le16(100) + le16(200) + le16(300) + le16(400)
        val engine = FakeTtsEngine(wav = wav(samples = stereo, channels = 2), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine, chunkSamples = 2)

        val chunks = tts.synthesize(speech()).toList()

        assertContentEquals(shortArrayOf(150, 350), chunks.single().samples)
    }

    @Test
    fun `a result that is not a WAVE container is refused by name`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(magic = "OggS"), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine)

        val failure = assertFailsWith<TtsSynthesisException> { tts.synthesize(speech()).toList() }

        assertTrue(failure.message!!.contains("RIFF/WAVE"), failure.message!!)
    }

    @Test
    fun `a container with no data chunk is refused`() = runBlocking {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray())
        out.write(le32(0))
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray())
        out.write(le32(16))
        repeat(16) { out.write(0) }
        val engine = FakeTtsEngine(wav = out.toByteArray(), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine)

        val failure = assertFailsWith<TtsSynthesisException> { tts.synthesize(speech()).toList() }

        assertTrue(failure.message!!.contains("'data'"), failure.message!!)
    }

    @Test
    fun `a non-16-bit container is refused instead of decoded as noise`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(bitsPerSample = 8), onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine)

        val failure = assertFailsWith<TtsSynthesisException> { tts.synthesize(speech()).toList() }

        assertTrue(failure.message!!.contains("8-bit"), failure.message!!)
    }

    // ----------------------------------------------------------------- refusals

    @Test
    fun `a missing voice fails closed, naming the language`() = runBlocking {
        val engine = FakeTtsEngine(
            wav = wav(),
            languageReason = "the device has no voice data for ur-PK",
            onDone = {},
            onError = { _, _ -> },
        )
        val (tts, _) = ttsWith(engine)

        // The session turns this into ttsFailed with the reply text preserved (§30), so the
        // driver reads an Urdu reply rather than hearing Urdu words read by an English voice.
        val failure = assertFailsWith<TtsSynthesisException> { tts.synthesize(speech(Language.ROMAN_UR)).toList() }

        assertTrue(failure.message!!.contains("no voice for ROMAN_UR"), failure.message!!)
        assertFalse(engine.synthesizeRequested, "nothing may be synthesized without a voice for it")
    }

    @Test
    fun `an engine that never initializes fails closed`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(), initialized = false, onDone = {}, onError = { _, _ -> })
        val (tts, _) = ttsWith(engine)

        assertFailsWith<TtsSynthesisException> { tts.synthesize(speech()).toList() }
        assertFalse(engine.synthesizeRequested)
    }

    @Test
    fun `a platform error callback surfaces as a synthesis failure`() = runBlocking {
        val engine = FakeTtsEngine(
            wav = wav(),
            errorReason = "platform error -1",
            onDone = {},
            onError = { _, _ -> },
        )
        val (tts, _) = ttsWith(engine)

        val failure = assertFailsWith<TtsSynthesisException> { tts.synthesize(speech()).toList() }

        assertTrue(failure.message!!.contains("platform error -1"), failure.message!!)
    }

    @Test
    fun `the scratch file is deleted on the success path and on the failure path`() = runBlocking {
        val directory = createTempDirectory("aaos-tts-scratch")
        val good = FakeTtsEngine(wav = wav(), onDone = {}, onError = { _, _ -> })
        ttsWith(good, directory, chunkSamples = 2).first.synthesize(speech()).toList()
        assertTrue(filesIn(directory).isEmpty(), "a synthesized utterance left a file behind: ${filesIn(directory)}")

        val bad = FakeTtsEngine(wav = wav(magic = "OggS"), onDone = {}, onError = { _, _ -> })
        assertFailsWith<TtsSynthesisException> { ttsWith(bad, directory).first.synthesize(speech()).toList() }
        assertTrue(filesIn(directory).isEmpty(), "a FAILED synthesis left a file behind: ${filesIn(directory)}")
    }

    private fun filesIn(directory: Path): List<String> =
        Files.list(directory).use { it.map { p -> p.fileName.toString() }.toList() }

    // ------------------------------------------------------------- cancellation

    @Test
    fun `cancelling a turn stops the engine and abandons its pending utterance`() = runBlocking {
        val engine = FakeTtsEngine(
            wav = wav(),
            completeSynchronously = false,
            onDone = {},
            onError = { _, _ -> },
        )
        val (tts, _) = ttsWith(engine)

        // The CancellationException the flow raises when the platform cancels an utterance is
        // caught HERE and turned into a value: a rolling-up CancellationException would cancel
        // the test's own scope instead, which is how a cancellation test turns into a hang.
        val outcome = CompletableDeferred<String>()
        val job = launch {
            try {
                tts.synthesize(speech()).toList()
                outcome.complete("completed")
            } catch (e: CancellationException) {
                outcome.complete("cancelled")
            }
        }
        while (!engine.synthesizeRequested) delay(1)

        tts.cancel(turnId)
        job.join()

        assertTrue(engine.stopped, "the platform engine must be stopped, not merely abandoned")
        assertEquals("cancelled", outcome.await(), "the flow must abandon the utterance, not finish it")
    }

    @Test
    fun `cancelling a different turn leaves the in-flight utterance alone`() = runBlocking {
        val engine = FakeTtsEngine(
            wav = wav(),
            completeSynchronously = false,
            onDone = {},
            onError = { _, _ -> },
        )
        val (tts, _) = ttsWith(engine)
        val chunks = async { tts.synthesize(speech()).toList() }
        while (!engine.synthesizeRequested) delay(1)

        // Barge-in arrives with the INTERRUPTING turn's id; a stale id must not silence the reply
        // that is currently being spoken.
        tts.cancel(UUID.fromString("22222222-2222-2222-2222-222222222222"))
        assertFalse(engine.stopped)

        engine.completePending()
        assertEquals(2, chunks.await().size, "the undisturbed flow must still complete")
    }

    // --------------------------------------------------- the composition root

    @Test
    fun `a graph with platform TTS opted in speaks the engine's PCM through the session's speaker`() = runBlocking {
        val engine = FakeTtsEngine(wav = wav(sampleRateHz = 22_050), onDone = {}, onError = { _, _ -> })
        val graph = AuroCopilotGraph(
            modelScript = emptyMap(),
            clock = { Instant.parse("2026-09-19T00:00:00Z") },
            platformTts = PlatformTtsBinding(engineFactory(engine), createTempDirectory("aaos-tts-graph")),
        )

        val result = graph.voiceSession.interaction(
            listOf(silenceChunk(), textChunk("set the temperature to 22")),
        )
        val end = graph.voiceSession.awaitSpeechEnd()

        assertTrue(result is InteractionResult.Speaking, "the turn must reach speech")
        assertEquals(1, engine.requestedTexts.size, "platform TTS must have been asked to synthesize the reply")
        // The graph builds the binding at its PRODUCTION chunk size (100 ms), so a fixture WAV
        // this short arrives as a single chunk. Chunk COUNT is pinned by the first test in this
        // file, which drives a binding with a two-sample chunk size; what this test is for is
        // that the engine's PCM reached the session's speaker at all, at the engine's own rate.
        val spoken = graph.speaker.chunks
        assertEquals(1, spoken.size, "the engine's PCM must reach the speaker: $spoken")
        assertEquals(22_050, spoken[0].sampleRateHz)
        assertContentEquals(shortArrayOf(1, 2, 3, 4), spoken[0].samples)
        // The session's own bookkeeping agrees: a successful synthesis is not a TTS failure, so
        // §15.5's "audio may not have played" caveat must not appear on this reply.
        assertFalse(end.ttsFailed, "the platform binding succeeded, so the turn is not a TTS failure")
        assertFalse(end.interrupted)
    }

    @Test
    fun `the default rung keeps the fixture TTS and loads no Android TTS class`() = runBlocking {
        val graph = AuroCopilotGraph(
            modelScript = emptyMap(),
            clock = { Instant.parse("2026-09-19T00:00:00Z") },
        )

        val result = graph.voiceSession.interaction(
            listOf(silenceChunk(), textChunk("set the temperature to 22")),
        )
        val end = graph.voiceSession.awaitSpeechEnd()

        assertTrue(result is InteractionResult.Speaking)
        assertFalse(end.ttsFailed, "the fixture TTS path must be unaffected by the platform binding")
        // Running here at all is the second half of the claim: this test's classpath has no
        // android.speech, so a leaked opt-in would be a hard failure rather than a silent pass.
        assertTrue(graph.speaker.chunks.isNotEmpty(), "the fixture engine still speaks")
    }
}
