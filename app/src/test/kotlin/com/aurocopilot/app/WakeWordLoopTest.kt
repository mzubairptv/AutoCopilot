package com.aurocopilot.app

import com.aurocopilot.app.engine.PcmCapture
import com.aurocopilot.app.engine.PcmCaptureFactory
import com.aurocopilot.app.engine.WakeWordLoop
import com.aurocopilot.voice.StreamingWakeWordEngine
import com.aurocopilot.voice.WakeWordListener
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** ADR-150: the wake-word microphone loop, driven through the PcmCapture seam (no microphone needed). */
class WakeWordLoopTest {

    private class FakeRecorder(
        override val initialized: Boolean = true,
        private val reads: ArrayDeque<Int> = ArrayDeque(),
        private val fail: RuntimeException? = null,
    ) : PcmCapture {
        val events = mutableListOf<String>()
        override fun start() { events += "start" }
        override fun read(target: ShortArray, offset: Int, count: Int): Int {
            fail?.let { throw it }
            return reads.removeFirstOrNull() ?: count
        }
        override fun stop() { events += "stop" }
        override fun release() { events += "release" }
    }

    private class Engine(private val spotOnFeed: Int) : StreamingWakeWordEngine {
        var fed = 0
        override fun accept(samples: FloatArray): String? = if (++fed == spotOnFeed) "HEY_COPILOT" else null
        override fun reset() = Unit
        override fun close() = Unit
    }

    private fun loop(recorder: FakeRecorder, engine: StreamingWakeWordEngine) =
        WakeWordLoop(PcmCaptureFactory { recorder }, WakeWordListener(engine, clock = { 0L }))

    @Test
    fun `a wake releases the microphone before the voice turn is told`() {
        val recorder = FakeRecorder()
        val outcome = loop(recorder, Engine(spotOnFeed = 3)).run(keepListening = { true }, canListen = { true })
        assertEquals(WakeWordLoop.Outcome.WOKE, outcome)
        assertEquals(listOf("start", "stop", "release"), recorder.events, "released exactly once, before returning")
    }

    @Test
    fun `the moment the app is busy the microphone is released, so the mic button never shares it`() {
        val recorder = FakeRecorder()
        val engine = Engine(spotOnFeed = 99)
        var idle = 4 // one answer before the microphone opens, then one per chunk
        val outcome = loop(recorder, engine).run(keepListening = { true }, canListen = { idle-- > 0 })
        assertEquals(WakeWordLoop.Outcome.STOPPED, outcome)
        assertEquals(3, engine.fed, "fed only while idle, never after")
        assertEquals(listOf("start", "stop", "release"), recorder.events)
    }

    @Test
    fun `a busy app never opens the wake microphone at all`() {
        var opened = false
        val outcome = WakeWordLoop(PcmCaptureFactory { opened = true; FakeRecorder() }, WakeWordListener(Engine(1), clock = { 0L }))
            .run(keepListening = { true }, canListen = { false })
        assertEquals(WakeWordLoop.Outcome.STOPPED, outcome)
        assertEquals(false, opened, "a press that is already capturing never shares the microphone")
    }

    @Test
    fun `a microphone that cannot open is a stated failure, and is released`() {
        val recorder = FakeRecorder(initialized = false)
        val outcome = loop(recorder, Engine(1)).run({ true }, { true })
        assertIs<WakeWordLoop.Outcome.Failed>(outcome)
        assertEquals(listOf("release"), recorder.events)
    }

    @Test
    fun `a read error ends listening as a failure, not as silence`() {
        val recorder = FakeRecorder(reads = ArrayDeque(listOf(-3)))
        val outcome = loop(recorder, Engine(1)).run({ true }, { true })
        assertIs<WakeWordLoop.Outcome.Failed>(outcome)
        assertTrue("-3" in outcome.reason)
        assertEquals(listOf("start", "stop", "release"), recorder.events)
    }

    @Test
    fun `an exception inside the capture is caught, stated and the recorder released`() {
        val recorder = FakeRecorder(fail = IllegalStateException("boom"))
        val outcome = loop(recorder, Engine(1)).run({ true }, { true })
        assertIs<WakeWordLoop.Outcome.Failed>(outcome)
        assertEquals(listOf("start", "stop", "release"), recorder.events)
    }
}
