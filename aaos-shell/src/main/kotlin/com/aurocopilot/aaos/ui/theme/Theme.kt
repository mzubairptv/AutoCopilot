package com.aurocopilot.aaos.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * P2 (ADR-049): the shell's real Material3 theme.
 *
 * Before this rung `AuroCopilotTheme` was `MaterialTheme(content = content)` — an empty wrapper
 * whose own KDoc said "full shell polish is a later rung". It passed the Material defaults
 * through, which meant the surface rendered in Material's baseline light-derived scheme with a
 * phone type scale, on an automotive panel, in daylight.
 *
 * Only a DARK scheme is provided, and that is a decision rather than an omission: glare is the
 * default condition in a car, so a light surface is the degraded case, not an alternative. A
 * driver who wants one is asking for a different product decision, not a missing toggle — and a
 * toggle whose other position is worse in every driving condition would be a control that only
 * exists to look complete.
 */
@Composable
internal fun AuroCopilotTheme(content: @Composable () -> Unit) {
    // B3: the type scale follows the chrome language — EN keeps the Latin baseline,
    // UR raises every line height for Nastaliq (see [typographyFor]). The resolved value
    // is remembered on the language so a toggle is the only re-composition trigger.
    val chromeLanguage = LocalChromeLanguage.current
    MaterialTheme(
        colorScheme = ShellColorScheme,
        typography = remember(chromeLanguage) { typographyFor(chromeLanguage) },
        content = content,
    )
}

/**
 * UI rung (ADR-090): the ONE scheme the dashboards' host renders also use (`auroColorScheme`).
 * `primary` is the neutral accent — Material paints every filled button and selection with it, and
 * while it was [ShellColors.ShellVerified] the Mic, Send and rail buttons all wore the colour that
 * means "done and verified". The verification badge names the verified colour explicitly; the caveat
 * colour still occupies `tertiary` and the failure colour `error`.
 */
private val ShellColorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()
