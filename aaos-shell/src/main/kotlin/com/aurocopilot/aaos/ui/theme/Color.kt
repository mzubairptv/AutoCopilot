package com.aurocopilot.aaos.ui.theme

import androidx.compose.ui.graphics.Color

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
    val Background = Color(0xFF101418)
    val Surface = Color(0xFF1A1F24)
    val SurfaceVariant = Color(0xFF232A31)
    val OnSurface = Color(0xFFE6E9EC)
    val OnSurfaceVariant = Color(0xFFB9C1C9)
    val Outline = Color(0xFF8A949E)

    /** Success-licensable verification only. */
    val ShellVerified = Color(0xFF7FC4A8)

    /** `CLOSE_MATCH` and other qualified states — a caveat, never a success and never a failure. */
    val ShellCaveat = Color(0xFFE0B25C)

    /** A stated failure, denial or refusal. */
    val ShellError = Color(0xFFE06C75)
}
