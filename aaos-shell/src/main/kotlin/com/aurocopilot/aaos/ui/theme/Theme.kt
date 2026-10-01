package com.aurocopilot.aaos.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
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

private val ShellColorScheme = darkColorScheme(
    primary = ShellColors.ShellVerified,
    onPrimary = ShellColors.Background,
    // The caveat colour occupies `tertiary`, which is where the verification badge already looks
    // for a qualified state — so the badge's meaning and the scheme's slot agree.
    tertiary = ShellColors.ShellCaveat,
    onTertiary = ShellColors.Background,
    error = ShellColors.ShellError,
    onError = ShellColors.Background,
    background = ShellColors.Background,
    onBackground = ShellColors.OnSurface,
    surface = ShellColors.Surface,
    onSurface = ShellColors.OnSurface,
    surfaceVariant = ShellColors.SurfaceVariant,
    onSurfaceVariant = ShellColors.OnSurfaceVariant,
    outline = ShellColors.Outline,
)
