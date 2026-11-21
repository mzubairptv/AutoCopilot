package com.aurocopilot.app

import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.DeviceMemory
import com.aurocopilot.app.engine.InProcessWhisperInference
import com.aurocopilot.app.engine.NativeWhisperEngine
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.analytics.ProfileLanguage
import com.aurocopilot.voice.AudioChunk
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-H6 (ADR-140): the in-process recognizer's contract through a fake native seam, because the real library exists only in a
 * device build. Every absence is a stated failure, never an empty transcript, and the driver's language reaches the engine.
 */
class InProcessWhisperInferenceTest {

    private val mb = 1024L * 1024L

    private class FakeNative(
        private val reply: ByteArray? = "fan speed 3".toByteArray(),
        private val available: Boolean = true,
        private val handleToReturn: Long = 7,
    ) : NativeWhisperEngine {
        var loads = 0
        var lastLanguage: String? = null
        var lastSamples: FloatArray? = null
        var lastAudioContext: Int? = null
        var freed = 0
        override fun isAvailable() = available
        override fun load(modelPath: String): Long { loads++; return handleToReturn }
        override fun transcribe(handle: Long, samples: FloatArray, language: String?, threads: Int, audioContext: Int): ByteArray? {
            lastLanguage = language
            lastSamples = samples
            lastAudioContext = audioContext
            return reply
        }
        override fun free(handle: Long) { freed++ }
    }

    private fun modelFile(): Path = Files.createTempFile("ggml", ".bin").also { Files.write(it, ByteArray(1024)) }

    private val speech = listOf(AudioChunk(byteArrayOf(0, 0, 0, 64)))

    @Test
    fun `it transcribes, loads once, and passes the driver's language`() {
        val native = FakeNative()
        val engine = InProcessWhisperInference(modelFile(), language = { "ur" }, native = native)
        assertEquals("fan speed 3", engine.transcribe(speech))
        engine.transcribe(speech)
        assertEquals(1, native.loads)
        assertEquals("ur", native.lastLanguage)
    }

    @Test
    fun `16-bit little-endian samples become floats in range`() {
        val samples = InProcessWhisperInference.pcm16ToFloat(listOf(AudioChunk(byteArrayOf(0, 0, 0, 64, 0, -128, -1, 127))))
        assertContentEquals(floatArrayOf(0f, 0.5f, -1f, 32767f / 32768f), samples)
    }

    @Test
    fun `a sample split across two chunks is rejoined`() {
        val samples = InProcessWhisperInference.pcm16ToFloat(listOf(AudioChunk(byteArrayOf(0)), AudioChunk(byteArrayOf(64))))
        assertContentEquals(floatArrayOf(0.5f), samples)
    }

    @Test
    fun `half a sample, no audio, or the wrong rate is refused and reaches no engine`() {
        val native = FakeNative()
        val engine = InProcessWhisperInference(modelFile(), native = native)
        assertFailsWith<IllegalStateException> { engine.transcribe(listOf(AudioChunk(byteArrayOf(1, 2, 3)))) }
        assertFailsWith<IllegalStateException> { engine.transcribe(emptyList()) }
        assertFailsWith<IllegalStateException> { engine.transcribe(listOf(AudioChunk(byteArrayOf(0, 0), sampleRateHz = 8_000))) }
        assertFailsWith<IllegalStateException> {
            engine.transcribe(listOf(AudioChunk(byteArrayOf(0, 0)), AudioChunk(byteArrayOf(0, 0), sampleRateHz = 8_000)))
        }
        assertEquals(0, native.loads)
        assertNull(native.lastSamples)
    }

    @Test
    fun `a blank or missing transcript is a failure, never silence`() {
        for (reply in listOf(null, ByteArray(0), "   ".toByteArray())) {
            val engine = InProcessWhisperInference(modelFile(), native = FakeNative(reply = reply))
            assertFailsWith<IllegalStateException> { engine.transcribe(speech) }
        }
    }

    /** Guardian M1: as the server binding does. Noise must never become a turn whose words are the tag. */
    @Test
    fun `non-speech markers are removed, and a transcript of nothing else is a failure`() {
        val mixed = FakeNative(reply = "[MUSIC] fan speed 3 [BLANK_AUDIO]".toByteArray())
        assertEquals("fan speed 3", InProcessWhisperInference(modelFile(), native = mixed).transcribe(speech))
        for (noise in listOf("[BLANK_AUDIO]", " [MUSIC]  [NOISE] ")) {
            val engine = InProcessWhisperInference(modelFile(), native = FakeNative(reply = noise.toByteArray()))
            assertFailsWith<IllegalStateException>(noise) { engine.transcribe(speech) }
        }
        val kept = FakeNative(reply = "fan [on] please".toByteArray())
        assertEquals("fan [on] please", InProcessWhisperInference(modelFile(), native = kept).transcribe(speech))
    }

    /** Guardian M3: a driver set to Urdu is heard in Urdu, whatever the screen language is. */
    @Test
    fun `the selected driver's language wins over the screen language`() {
        val dir = Files.createTempDirectory("whisper-language")
        val g = AuroCopilotGraph(
            modelScript = emptyMap(),
            asrBinding = AsrBinding.IN_PROCESS_WHISPER,
            slmModelDirectory = dir,
            asrLanguage = { Language.EN },
            driverRosterFile = dir.resolve("drivers.json"),
        )
        try {
            assertEquals(Language.EN, g.spokenLanguage(), "no driver yet: the screen language")
            assertNull(assertNotNull(g.driverRoster).add("Ayesha", ProfileLanguage.UR))
            assertEquals(Language.UR_SCRIPT, g.spokenLanguage())
        } finally {
            g.close()
        }
    }

    @Test
    fun `an absent file or library is stated, and a failed load is remembered`() {
        val absent = assertFailsWith<IllegalStateException> {
            InProcessWhisperInference(Files.createTempDirectory("m").resolve("none.bin"), native = FakeNative()).transcribe(speech)
        }
        assertTrue("absent" in absent.message.orEmpty(), absent.message)
        val noLibrary = assertFailsWith<IllegalStateException> {
            InProcessWhisperInference(modelFile(), native = FakeNative(available = false)).transcribe(speech)
        }
        assertTrue("not packaged" in noLibrary.message.orEmpty(), noLibrary.message)

        val native = FakeNative(handleToReturn = 0)
        val engine = InProcessWhisperInference(modelFile(), native = native)
        assertFailsWith<IllegalStateException> { engine.transcribe(speech) }
        assertFailsWith<IllegalStateException> { engine.transcribe(speech) }
        assertEquals(1, native.loads, "a failed load is not retried")
    }

    @Test
    fun `too little memory refuses without loading, and a later turn can still load`() {
        val native = FakeNative()
        var free = 10 * mb
        val engine = InProcessWhisperInference(modelFile(), native = native, memoryProbe = { DeviceMemory(free, 0) })
        val refused = assertFailsWith<IllegalStateException> { engine.transcribe(speech) }
        assertTrue("not enough free memory" in refused.message.orEmpty(), refused.message)
        assertEquals(0, native.loads)
        free = 4000 * mb
        assertEquals("fan speed 3", engine.transcribe(speech))
        assertEquals(1, native.loads)
    }

    @Test
    fun `a probe that cannot answer has not shown the model fits`() {
        val native = FakeNative()
        val engine = InProcessWhisperInference(modelFile(), native = native, memoryProbe = { error("no answer") })
        assertFailsWith<IllegalStateException> { engine.transcribe(speech) }
        assertEquals(0, native.loads)
    }

    @Test
    fun `close frees the model once, and use after close is refused`() {
        val native = FakeNative()
        val engine = InProcessWhisperInference(modelFile(), native = native)
        engine.transcribe(speech)
        engine.close()
        engine.close()
        assertEquals(1, native.freed)
        assertFailsWith<IllegalStateException> { engine.transcribe(speech) }
    }

    /** The real library is absent on the JVM: the binding states it, and nothing crashes. */
    @Test
    fun `the JNI binding reports an absent library as a state`() {
        assertEquals(false, NativeWhisperEngine.Jni.isAvailable())
    }

    // ------------------------------------------------------------------ ADR-147: the encoder window

    @Test
    fun `the encoder window fits the utterance and never cuts it short`() {
        // 2 s = 100 frames: + 64 margin = 164, raised to the 512 floor (below it whisper repeated words).
        assertEquals(512, InProcessWhisperInference.whisperAudioContext(32_000))
        // 9 s = 450 frames + 64 = 514: longer than the speech.
        assertEquals(514, InProcessWhisperInference.whisperAudioContext(144_000))
        // 40 s caps at whisper's full 30 s window.
        assertEquals(1500, InProcessWhisperInference.whisperAudioContext(640_000))
        // A partial frame counts as a frame.
        assertEquals(601 + 64, InProcessWhisperInference.whisperAudioContext(320 * 600 + 1))
        // For every length, the window covers the audio.
        for (samples in listOf(1, 16_000, 160_000, 300_000, 479_999)) {
            val frames = InProcessWhisperInference.whisperAudioContext(samples)
            kotlin.test.assertTrue(frames * InProcessWhisperInference.SAMPLES_PER_FRAME >= samples, "$samples samples")
        }
    }

    @Test
    fun `the engine is handed the window for the captured audio`() {
        val native = FakeNative()
        InProcessWhisperInference(modelFile(), native = native).transcribe(listOf(AudioChunk(ByteArray(2 * 160_000))))
        assertEquals(InProcessWhisperInference.whisperAudioContext(160_000), native.lastAudioContext)
    }
}
