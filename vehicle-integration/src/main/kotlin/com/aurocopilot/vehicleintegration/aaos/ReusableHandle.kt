package com.aurocopilot.vehicleintegration.aaos

/**
 * Plan I-20: one live platform handle, reused while it is alive and replaced only when it is not.
 *
 * The adapter's contract has always been "the CarService connection is resolved per operation —
 * never a cached STALE handle" (ADR-062 D2). It was implemented as "a NEW connection per operation":
 * `Car.createCar` on every read, write, subscription and telemetry sample, and `disconnect()`
 * nowhere — an unbounded set of service connections per session. This keeps the contract (a handle
 * that is no longer alive is never returned; the next operation reconnects) without the leak, and
 * gives the owner one [close] that releases it.
 *
 * Generic over the handle so the policy is JVM-testable: `android.car.Car` cannot be constructed
 * off an AAOS image, so the tests drive a fake handle through the same three functions.
 */
internal class ReusableHandle<H : Any>(
    private val open: () -> H,
    private val isAlive: (H) -> Boolean,
    private val release: (H) -> Unit,
) : AutoCloseable {

    private var current: H? = null
    private var closed = false

    /**
     * The live handle — the cached one when [isAlive] still says so, otherwise a fresh [open]. A
     * dead handle is released before it is replaced. Throws whatever [open] throws (the caller
     * maps it to its structured error); a failed open caches nothing, so the next call retries.
     */
    @Synchronized
    fun get(): H {
        check(!closed) { "ReusableHandle: used after close()" }
        current?.let { handle ->
            if (runCatching { isAlive(handle) }.getOrDefault(false)) return handle
            runCatching { release(handle) }
            current = null
        }
        return open().also { current = it }
    }

    /** Releases the handle, if any; every later [get] fails rather than silently reconnecting. */
    @Synchronized
    override fun close() {
        closed = true
        current?.let { runCatching { release(it) } }
        current = null
    }
}
