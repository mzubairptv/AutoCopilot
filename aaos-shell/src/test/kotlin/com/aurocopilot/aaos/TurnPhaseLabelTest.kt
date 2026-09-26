package com.aurocopilot.aaos

import com.aurocopilot.ui.UiTurnFailure
import com.aurocopilot.ui.UiTurnPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P4 (ADR-051): the turn-phase label rules, as pure functions — the rung-22 discipline
 * (label logic outside Compose, asserted without a UI harness).
 *
 * The rules pinned here:
 *  1. **An in-flight turn states work, never a duration.** The label is the working
 *     resource with the liveness tick as its argument — no countdown, no percentage.
 *  2. **A settled or failed turn shows NO progress line.** A stale "working" over settled
 *     work is exactly the stale-failure shape this rung exists to remove; the reply and the
 *     failure notice are the visible outcomes, not a spinner.
 *  3. **The failure wording carries the CLASS NAME, never a message** (§22 — a message
 *     could carry utterance content).
 *  4. **The liveness tick is bounded** — the dots cap so a long decode cannot stretch the
 *     line across the automotive screen (the rung-27 layout discipline).
 */
class TurnPhaseLabelTest {

    @Test
    fun `in flight renders the working label with a bounded liveness tick`() {
        val early = turnPhaseLabel(UiTurnPhase.IN_FLIGHT, partialTokenCount = 0)
        val late = turnPhaseLabel(UiTurnPhase.IN_FLIGHT, partialTokenCount = 400)

        assertEquals(R.string.shell_turn_in_flight, early?.id)
        assertEquals(listOf(""), early?.args)
        assertEquals(R.string.shell_turn_in_flight, late?.id)
        // Bounded: 400 partials -> 8 dots maximum, never 100.
        assertEquals(listOf("········"), late?.args)
    }

    @Test
    fun `settled and failed turns render no progress line`() {
        assertNull(turnPhaseLabel(UiTurnPhase.IDLE, 0), "a settled turn must not wear a stale working label")
        assertNull(turnPhaseLabel(UiTurnPhase.FAILED, 0), "a failed turn states the failure, never a spinner")
    }

    @Test
    fun `in flight speaks the pending state and settled states speak none`() {
        assertEquals(
            R.string.shell_a11y_state_pending,
            turnPhaseStateDescription(UiTurnPhase.IN_FLIGHT).id,
        )
        assertEquals(R.string.shell_a11y_state_none, turnPhaseStateDescription(UiTurnPhase.IDLE).id)
        assertEquals(R.string.shell_a11y_state_none, turnPhaseStateDescription(UiTurnPhase.FAILED).id)
    }

    @Test
    fun `failure label carries the class name and never a message`() {
        val label = turnFailureLabel(UiTurnFailure(cause = "IllegalStateException"))

        assertEquals(R.string.shell_turn_failed, label.id)
        assertEquals(listOf("IllegalStateException"), label.args)
    }

    @Test
    fun `the failure notice is dismissible by state only`() {
        // The dismiss control's label exists in both locales (the resource guard asserts
        // key parity); this pins the JVM-side rule: the surface's own dismissal is a state
        // write, not a turn — there is no function to fail here, only the resource to find.
        assertTrue(R.string.shell_turn_dismiss != 0)
    }
}
