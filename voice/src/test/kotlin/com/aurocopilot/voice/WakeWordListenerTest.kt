package com.aurocopilot.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WakeWordListenerTest {

    /** Spots its keyword on the chunk index given, counting only chunks it was actually fed. */
    private class ScriptedEngine(private val spotAt: Set<Int>) : StreamingWakeWordEngine {
        var fed = 0
        var resets = 0
        var closed = false
        override fun accept(samples: FloatArray): String? = if (fed++ in spotAt) "HEY_COPILOT" else null
        override fun reset() { resets++ }
        override fun close() { closed = true }
    }

    private val chunk = AudioChunk(ByteArray(3_200))

    @Test
    fun `a spotted keyword wakes once and resets the engine`() {
        val engine = ScriptedEngine(setOf(2))
        val listener = WakeWordListener(engine, clock = { 0L })
        val wakes = (0 until 4).map { listener.feed(chunk, canListen = true) }
        assertEquals(listOf(false, false, true, false), wakes)
        assertEquals(1, engine.resets)
        assertEquals("HEY_COPILOT", listener.lastKeyword)
    }

    @Test
    fun `nothing is fed while the app is busy, and a pause resets what was heard`() {
        val engine = ScriptedEngine(setOf(0))
        val listener = WakeWordListener(engine, clock = { 0L })
        assertFalse(listener.feed(chunk, canListen = false))
        assertEquals(0, engine.fed, "a turn, a reply or a mic press is never fed to the wake engine")
        listener.feed(AudioChunk(ByteArray(3_200)), canListen = true) // fed 0 -> wakes
        val resetsAfterWake = engine.resets
        listener.feed(chunk, canListen = true)
        listener.feed(chunk, canListen = false)
        assertEquals(resetsAfterWake + 1, engine.resets, "pausing forgets a half-heard phrase")
    }

    @Test
    fun `one phrase wakes the app once - the cooldown ignores the next two seconds`() {
        var now = 0L
        val engine = ScriptedEngine(setOf(0, 1))
        val listener = WakeWordListener(engine, cooldownMs = 2_000, clock = { now })
        assertTrue(listener.feed(chunk, canListen = true))
        now = 1_000
        assertFalse(listener.feed(chunk, canListen = true))
        assertEquals(1, engine.fed, "inside the cooldown the engine is not even fed")
        now = 2_500
        assertTrue(listener.feed(chunk, canListen = true))
    }

    @Test
    fun `audio that is not 16 kHz is refused, never resampled silently`() {
        val listener = WakeWordListener(ScriptedEngine(emptySet()), clock = { 0L })
        assertFailsWith<IllegalArgumentException> { listener.feed(AudioChunk(ByteArray(320), sampleRateHz = 8_000), canListen = true) }
    }

    @Test
    fun `samples convert little-endian, and half a sample is refused`() {
        val floats = WakeWordListener.toFloats(byteArrayOf(0x00, 0x40, 0x00, 0xC0.toByte()))
        assertEquals(listOf(0.5f, -0.5f), floats.toList())
        assertFailsWith<IllegalArgumentException> { WakeWordListener.toFloats(ByteArray(3)) }
    }

    @Test
    fun `closing the listener closes the engine`() {
        val engine = ScriptedEngine(emptySet())
        WakeWordListener(engine).close()
        assertTrue(engine.closed)
    }
}
