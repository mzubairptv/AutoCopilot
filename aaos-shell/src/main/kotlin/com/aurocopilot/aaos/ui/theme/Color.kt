package com.aurocopilot.aaos.ui.theme

import androidx.compose.ui.graphics.Color
import com.aurocopilot.ui.analytics.theme.AuroColors

/**
 * P2 (ADR-049): the shell's palette, as Compose colours.
 *
 * Dark-first and deliberately low-saturation. The reason is the same one that shapes the whole
 * surface: this is read at a glance, in glare, by someone whose primary task is driving. Saturated
 * colours on a dark panel bloom and cost more attention than the information they carry, so the
 * accent set is narrow and each accent means exactly one thing:
 *
 *  - [ShellVerified] — a verification that licenses a success claim. It is used for NOTHING else.
 *  - [ShellCaveat]   — `CLOSE_MATCH` and other "true but qualified" states. Deliberately not the
 *                      success colour and deliberately not the error colour: a caveat is neither
 *                      (ADR-017 / Phase 0.3 §15.5).
 *  - [ShellError]    — a stated failure or refusal.
 *
 * These mirror `res/values/colors.xml`, which exists for the Android window frame rather than for
 * Compose. Two sources for one palette is a real (small) duplication, kept because the window
 * theme cannot read Compose colours and the alternative — generating one from the other at build
 * time — would add a build step for four values.
 */
internal object ShellColors {
    // OBD-UI plan P1: the values live in ONE place now — `:ui-analytics`' AuroColors — so the shell
    // chrome and the dashboard cannot drift. `colors.xml` is pinned equal by CockpitTokensTest.
    val Background: Color = AuroColors.Background
    val Surface: Color = AuroColors.Surface
    val SurfaceVariant: Color = AuroColors.SurfaceVariant
    val OnSurface: Color = AuroColors.OnSurface
    val OnSurfaceVariant: Color = AuroColors.OnSurfaceVariant
    val Outline: Color = AuroColors.Outline

    /** Success-licensable verification only. */
    val ShellVerified: Color = AuroColors.Verified

    /** `CLOSE_MATCH` and other qualified states — a caveat, never a success and never a failure. */
    val ShellCaveat: Color = AuroColors.Caveat

    /** A stated failure, denial or refusal. */
    val ShellError: Color = AuroColors.Error
}
