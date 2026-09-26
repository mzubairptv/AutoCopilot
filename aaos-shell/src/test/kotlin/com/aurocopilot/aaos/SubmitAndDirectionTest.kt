package com.aurocopilot.aaos

import androidx.compose.ui.text.style.TextDirection
import com.aurocopilot.aaos.ui.theme.TurnDirection
import com.aurocopilot.ui.UiTurnPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P5 (ADR-055): the input-polish rules, as pure functions — the rung-22 discipline.
 *
 * The rules pinned here:
 *  1. **A turn in flight disables submit** — the executor's single-flight discipline means
 *     a second press queues behind work the driver cannot see, so the control states that
 *     by going inert rather than by accepting a turn it will not run now.
 *  2. **The AUTO reply path (MIXED) resolves direction from the CONTENT** — the style the
 *     composable merges is exactly the one that declares `TextDirection.Content`, and the
 *     explicit paths carry no style override (one source of truth for direction: the
 *     CompositionLocal [TurnReply] already provides).
 */
class SubmitAndDirectionTest {

    @Test
    fun `submit is enabled when idle and disabled while a turn is in flight`() {
        assertTrue(submitEnabledFor(UiTurnPhase.IDLE))
        assertTrue(submitEnabledFor(UiTurnPhase.FAILED), "a stated failure must not lock the input")
        assertFalse(submitEnabledFor(UiTurnPhase.IN_FLIGHT))
    }

    @Test
    fun `the AUTO path declares content direction and the explicit paths do not`() {
        // The AUTO path is `direction == null` — what [TurnReply] passes when no override exists.
        assertEquals(TextDirection.Content, replyTextStyle(null).textDirection)
        assertEquals(
            TextDirection.Unspecified,
            replyTextStyle(TurnDirection.LTR).textDirection,
            "an explicit-LTR reply takes its direction from the CompositionLocal, not the style",
        )
        assertEquals(
            TextDirection.Unspecified,
            replyTextStyle(TurnDirection.RTL).textDirection,
            "an explicit-RTL reply takes its direction from the CompositionLocal, not the style",
        )
    }
}
