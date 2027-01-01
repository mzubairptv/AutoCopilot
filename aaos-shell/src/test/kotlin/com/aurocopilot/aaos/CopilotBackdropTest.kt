package com.aurocopilot.aaos

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.aurocopilot.domain.UxMode
import com.aurocopilot.ui.HandsFreePhase
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.theme.auroColorScheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ADR-156: when the launch screen's background clip may show, may move, and how it is cropped. */
class CopilotBackdropTest {

    private fun mode(
        driving: UxMode = UxMode.PARKED,
        launchCard: Boolean = true,
        problem: Boolean = false,
        panel: Boolean = false,
        phase: UiTurnPhase = UiTurnPhase.IDLE,
        handsFree: HandsFreePhase? = null,
        animations: Boolean = true,
        aspect: Float = 1.6f,
    ) = backdropMode(driving, launchCard, problem, panel, phase, handsFree, animations, aspect)

    @Test
    fun `a parked car on the idle launch screen plays the clip`() {
        assertEquals(BackdropMode.PLAYING, mode())
    }

    @Test
    fun `driving and unknown never show it, whatever else is true`() {
        for (driving in UxMode.entries - UxMode.PARKED) {
            for (phase in UiTurnPhase.entries) {
                for (handsFree in HandsFreePhase.entries + null) {
                    assertEquals(BackdropMode.HIDDEN, mode(driving = driving, phase = phase, handsFree = handsFree), "$driving $phase $handsFree")
                }
            }
        }
    }

    @Test
    fun `it is gone behind a conversation, a stated problem or an open panel`() {
        assertEquals(BackdropMode.HIDDEN, mode(launchCard = false))
        assertEquals(BackdropMode.HIDDEN, mode(problem = true))
        assertEquals(BackdropMode.HIDDEN, mode(panel = true))
    }

    @Test
    fun `it holds still while the app listens, thinks or speaks`() {
        assertEquals(BackdropMode.PAUSED, mode(phase = UiTurnPhase.IN_FLIGHT))
        for (phase in HandsFreePhase.entries) assertEquals(BackdropMode.PAUSED, mode(handsFree = phase), "$phase")
    }

    @Test
    fun `the device's remove-animations setting switches it off`() {
        assertEquals(BackdropMode.HIDDEN, mode(animations = false))
    }

    @Test
    fun `a window too short for the crop shows no clip`() {
        assertEquals(BackdropMode.PLAYING, mode(aspect = BACKDROP_MAX_ASPECT))
        assertEquals(BackdropMode.HIDDEN, mode(aspect = 2.5f))
        // A zero-height window divides to infinity, or NaN when both are zero.
        assertEquals(BackdropMode.HIDDEN, mode(aspect = Float.POSITIVE_INFINITY))
        assertEquals(BackdropMode.HIDDEN, mode(aspect = Float.NaN))
    }

    /**
     * The clip's per-channel maximum over 39 sampled frames (6 per second). A new clip needs new numbers here.
     */
    private val brightestGlow = Color(80, 194, 251)

    @Test
    fun `the launch card's words stay readable over the clip's brightest pixel`() {
        val scheme = auroColorScheme()
        val covered = scheme.background.copy(alpha = BACKDROP_SCRIM_ALPHA).compositeOver(brightestGlow)
        val card = scheme.surfaceContainerLow.copy(alpha = BACKDROP_CARD_ALPHA).compositeOver(covered)
        for ((name, ink) in listOf("onSurface" to scheme.onSurface, "onSurfaceVariant" to scheme.onSurfaceVariant)) {
            val ratio = (ink.luminance() + 0.05f) / (card.luminance() + 0.05f)
            assertTrue(ratio >= 4.5f, "$name on the card is $ratio:1")
        }
    }

    @Test
    fun `the crop fills the window without stretching the picture`() {
        for ((w, h) in listOf(1408 to 792, 985 to 792, 650 to 560, 1240 to 680, 600 to 900)) {
            val (x, y) = backdropCropScale(w, h, 1280, 720)
            assertTrue(x >= 1f && y >= 1f, "$w x $h leaves a gap: $x, $y")
            assertEquals(1280f / 720f, (w * x) / (h * y), 0.001f, "$w x $h is stretched")
        }
        assertEquals(1f to 1f, backdropCropScale(0, 0, 1280, 720))
        assertEquals(1f to 1f, backdropCropScale(100, 100, 0, 0))
    }
}
