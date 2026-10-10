package com.aurocopilot.aaos

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Plan Phase 1 (guardian B2, second pass): a graph built for a bind that nobody wants any more is
 * CLOSED — whether the bind was cancelled while it ran (a superseding bind cancels it; onCleared
 * cancels the scope) or superseded without being cancelled. The first draft's "close it after
 * withContext" branch could never run: across a dispatcher switch a cancelled caller never
 * receives the result.
 */
class ConstructUnlessSupersededTest {

    private class Built {
        val closes = AtomicInteger()
    }

    @Test
    fun `a construction cancelled mid-flight is closed, not dropped`() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val built = Built()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            constructUnlessSuperseded(
                context = Dispatchers.Default,
                build = {
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    built
                },
                close = { it.closes.incrementAndGet() },
                isCurrent = { true },
            )
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancel()
        release.countDown()
        val outcome = runCatching { job.await() }
        assertTrue(outcome.isFailure, "a cancelled bind must not hand its result back")
        assertEquals(1, built.closes.get(), "the graph it built must be closed exactly once")
    }

    @Test
    fun `a superseded construction is closed and yields nothing`() = runBlocking {
        val built = Built()
        val result = constructUnlessSuperseded(
            context = Dispatchers.Default,
            build = { built },
            close = { it.closes.incrementAndGet() },
            isCurrent = { false },
        )
        assertNull(result)
        assertEquals(1, built.closes.get())
    }

    @Test
    fun `a current construction is handed back untouched`() = runBlocking {
        val built = Built()
        val result = constructUnlessSuperseded(
            context = Dispatchers.Default,
            build = { built },
            close = { it.closes.incrementAndGet() },
            isCurrent = { true },
        )
        assertSame(built, result)
        assertEquals(0, built.closes.get())
    }
}
