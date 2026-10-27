package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AndroidAudioCapture
import com.aurocopilot.app.engine.PcmCapture
import com.aurocopilot.app.engine.PcmCaptureFactory
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.SpeechEndpointer
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * ADR-105: the `:app` halves of the hands-free conversation — a microphone capture that ends when
 * the driver stops talking, a spoken answer to a spoken confirmation, and the controller waiting for
 * the reply to finish before the loop reopens the microphone.
 */
class HandsFreeVoiceTest {

    /** Scripted reads: each entry is one buffer, loud (speech) or quiet. */
    private class ScriptedCapture(private val script: List<Boolean>) : PcmCapture {
        override val initialized = true
        var reads = 0
        var released = false
        override fun start() {}
        override fun read(target: ShortArray, offset: Int, count: Int): Int {
            if (reads >= script.size) return 0
            val loud = script[reads++]
            for (i in 0 until count) target[offset + i] = if (loud) (if (i % 2 == 0) 8_000 else -8_000).toShort() else 0
            return count
        }
        override fun stop() {}
        override fun release() {
            released = true
        }
    }

    private fun capture(script: List<Boolean>, ended: () -> Unit = {}): Pair<AndroidAudioCapture, ScriptedCapture> {
        val fake = ScriptedCapture(script)
        val provider = AndroidAudioCapture(
            pcm = PcmCaptureFactory { fake },
            chunkSamples = 160,
            maxChunks = 300,
            endpointer = { SpeechEndpointer(minSpeechChunks = 2, trailingSilenceChunks = 3, noSpeechTimeoutChunks = 10, calibrationChunks = 0) },
            onCaptureEnded = ended,
        )
        return provider to fake
    }

    @Test
    fun `a microphone capture ends when the driver stops talking, not at the bound`() {
        var ended = 0
        val (provider, fake) = capture(List(2) { false } + List(5) { true } + List(100) { false }) { ended++ }
        val chunks = provider.capture()
        assertEquals(2 + 5 + 3, chunks.size, "speech + the trailing silence, then stop")
        assertTrue(fake.released)
        assertEquals(1, ended, "the surface is told once that listening stopped")
    }

    @Test
    fun `a capture with no speech ends at the listening window`() {
        val (provider, _) = capture(List(200) { false })
        assertEquals(10, provider.capture().size)
    }

    @Test
    fun `without an endpointer the capture keeps its bound-only behaviour`() {
        val fake = ScriptedCapture(List(50) { false })
        val chunks = AndroidAudioCapture(pcm = PcmCaptureFactory { fake }, chunkSamples = 160, maxChunks = 20).capture()
        assertEquals(20, chunks.size)
    }

    private val clock = { Instant.parse("2026-09-21T00:00:00Z") }

    private fun gatedGraph() = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        clock = clock,
        policyConfiguration = PolicyConfiguration(confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT)),
    )

    private fun silenceChunk() = AudioChunk(ByteArray(32))

    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    @Test
    fun `a spoken yes answers a spoken command's confirmation through the same authority`() = runBlocking {
        val g = gatedGraph()
        val session = g.voiceSession
        session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 24")))
        assertNotNull(session.lastPendingConfirmation, "the spoken command must gate")
        session.awaitSpeechEnd()

        val answer = assertIs<InteractionResult.Speaking>(session.interaction(listOf(silenceChunk(), textChunk("yes"))))

        assertNull(session.lastPendingConfirmation, "the token was consumed")
        assertTrue("24" in answer.reply.text, "the confirmed command re-drove the chain: ${answer.reply.text}")
        assertEquals(com.aurocopilot.domain.Value.NumberValue(24.0), g.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun `a spoken no declines, and nothing changes`() = runBlocking {
        val g = gatedGraph()
        val session = g.voiceSession
        val before = g.adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 24")))
        session.awaitSpeechEnd()

        session.interaction(listOf(silenceChunk(), textChunk("no")))

        assertNull(session.lastPendingConfirmation)
        assertEquals(before, g.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun `the controller waits for the reply, and returns at once when nothing was spoken`() {
        val g = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), clock = clock)
        val controller = g.pushToTalkController()
        controller.awaitReplySpoken() // nothing spoken yet: must not throw or hang
        runBlocking { g.voiceSession.interaction(listOf(silenceChunk(), textChunk("what is the hvac state"))) }
        controller.awaitReplySpoken()
        runBlocking { assertTrue(!g.voiceSession.awaitSpeechEnd().interrupted) }
    }
}
