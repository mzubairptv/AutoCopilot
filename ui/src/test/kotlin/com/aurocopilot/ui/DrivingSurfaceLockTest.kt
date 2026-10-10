package com.aurocopilot.ui

import com.aurocopilot.domain.UxMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Port-ladder rung 2 (ADR-064): the surface lock is pure, so the whole restriction list is
 * asserted here — exhaustively, per mode, with the fail-closed direction pinned as its own fact.
 *
 * The pattern is the one the plan asked for and P1 established: a pure function asserted
 * exhaustively is stronger than a rendered-tree assertion, because it can state the NEGATIVE
 * ("UNKNOWN is never treated as parked") without depending on an image, a layout, or what a
 * particular CarService grants.
 */
class DrivingSurfaceLockTest {

    @Test
    fun `DRIVING locks the text input and the memory control and keeps voice`() {
        val lock = drivingSurfaceLockFor(UxMode.DRIVING)
        assertFalse(lock.textInput, "typing while moving is the distraction the lock removes")
        assertFalse(lock.memoryControl, "the §20 settings control is not a moving-driver surface")
        assertTrue(lock.pushToTalk, "voice is the driving-appropriate input")
        assertTrue(lock.confirmationControls, "a pending §13.2 question stays answerable")
    }

    @Test
    fun `PARKED offers everything`() {
        val lock = drivingSurfaceLockFor(UxMode.PARKED)
        assertTrue(lock.textInput)
        assertTrue(lock.memoryControl)
        assertTrue(lock.pushToTalk)
        assertTrue(lock.confirmationControls)
    }

    @Test
    fun `UNKNOWN is restricted exactly like DRIVING - never treated as parked`() {
        // The load-bearing assertion of the rung. The port says a gating consumer treats UNKNOWN
        // like DRIVING (spec §12); a mapping that grouped UNKNOWN with PARKED would be the
        // aaos-monitor defect one layer up — absence read as "not driving".
        assertEquals(
            drivingSurfaceLockFor(UxMode.DRIVING),
            drivingSurfaceLockFor(UxMode.UNKNOWN),
            "an unmeasured mode must present as the restrictive one",
        )
        assertFalse(drivingSurfaceLockFor(UxMode.UNKNOWN).textInput)
    }

    @Test
    fun `the lock is never stricter than the modes it locks - voice and confirmations always offered`() {
        // Stated over EVERY member rather than the three named above, so a future mode inherits
        // the guarantee instead of needing this test to be remembered.
        UxMode.entries.forEach { mode ->
            val lock = drivingSurfaceLockFor(mode)
            assertTrue(lock.pushToTalk, "$mode must keep voice: it is the driving-safe input")
            assertTrue(
                lock.confirmationControls,
                "$mode must keep the §13.2 controls: stalling a gated command strands it",
            )
        }
    }

    @Test
    fun `only PARKED unlocks - the mode set is covered with no default arm`() {
        // A new UxMode member fails to COMPILE in the mapping's `when`; this pins the intent in a
        // test as well, so the reason survives even if someone adds an `else`.
        val unlocked = UxMode.entries.filter { drivingSurfaceLockFor(it).textInput }
        assertEquals(listOf(UxMode.PARKED), unlocked, "PARKED is the only mode that unlocks typing")
    }

    @Test
    fun `the cockpit rail is offered only while parked - restrictive modes keep the conversation surface`() {
        // Plan Phase 6 (guardian F1): navigation away from the surface that carries the mic, the
        // §13.2 controls and every stated failure is a parked-only affordance; UNKNOWN fails closed.
        assertTrue(drivingSurfaceLockFor(UxMode.PARKED).navigation)
        assertFalse(drivingSurfaceLockFor(UxMode.DRIVING).navigation)
        assertFalse(drivingSurfaceLockFor(UxMode.UNKNOWN).navigation)
    }
}
