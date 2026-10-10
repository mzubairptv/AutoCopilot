package com.aurocopilot.vehicleintegration.aaos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** Plan I-20: one live connection per adapter — reused while alive, replaced when not, released on close. */
class ReusableHandleTest {

    private class FakeConnection(val serial: Int) {
        var alive = true
        var released = 0
    }

    private var opened = 0
    private val handles = mutableListOf<FakeConnection>()
    private val handle = ReusableHandle(
        open = { FakeConnection(++opened).also { handles += it } },
        isAlive = { it.alive },
        release = { it.released++ },
    )

    @Test
    fun `a hundred operations share one connection`() {
        val first = handle.get()
        repeat(99) { assertSame(first, handle.get()) }
        assertEquals(1, opened, "the leak this replaces opened one connection per operation")
    }

    @Test
    fun `a dead connection is released and replaced - never returned`() {
        val first = handle.get()
        first.alive = false
        val second = handle.get()
        assertEquals(2, second.serial)
        assertEquals(1, first.released)
    }

    @Test
    fun `a failed open caches nothing - the next operation retries`() {
        var fail = true
        val flaky = ReusableHandle(
            open = { if (fail) error("CarService not up yet") else FakeConnection(1) },
            isAlive = { true },
            release = {},
        )
        assertFailsWith<IllegalStateException> { flaky.get() }
        fail = false
        assertEquals(1, flaky.get().serial)
    }

    @Test
    fun `close releases the live connection exactly once and refuses later use`() {
        val live = handle.get()
        handle.close()
        handle.close()
        assertEquals(1, live.released)
        assertFailsWith<IllegalStateException> { handle.get() }
    }

    @Test
    fun `an isAlive probe that throws counts as dead`() {
        val probe = ReusableHandle(
            open = { FakeConnection(++opened) },
            isAlive = { if (it.serial == 1) error("binder died") else true },
            release = {},
        )
        probe.get()
        assertEquals(2, probe.get().serial)
    }
}
