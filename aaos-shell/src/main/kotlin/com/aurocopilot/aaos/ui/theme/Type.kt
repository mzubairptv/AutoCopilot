package com.aurocopilot.aaos.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.aurocopilot.ui.analytics.theme.AuroNumerals

/**
 * P2 (ADR-049): the glanceable type scale.
 *
 * Material3's defaults are sized for a phone held at arm's length. A car surface is read at a
 * glance from a seated position with the eyes leaving the road for well under a second, so the
 * whole scale is shifted UP rather than tuned per-style: the smallest style the driver ever reads
 * here is 16sp, where Material's default `bodySmall` is 12sp.
 *
 * The floor is the point. The rung-27 device proof measured the conversation list at zero height
 * under fixed chrome; a type scale that also shrank the small print would have made the same
 * screen harder to read at the moment it became visible. Nothing here is smaller than it was.
 *
 * Deliberately NOT scaled further: 16sp is roughly the point at which a line of the longest
 * driver-facing string (`shell_memory_title`) still fits the 792dp automotive surface without
 * wrapping into three lines, which would push the conversation list back toward zero height.
 */
internal val ShellTypography = Typography(
    // The conversation reply — the largest thing on the surface.
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    // The utterance on a card, and the confirmation prompt's title.
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 28.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 26.sp,
    ),
    // Large labels. ADR-143: the verification badge moved to a labelMedium SemiBold pill in the status row
    // (16 sp, still ADR-049 D5's minimum); this style no longer carries it.
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    // Status lines (mic, language, memory).
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 20.sp,
        lineHeight = 27.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    // ADR-165: unset, this was Material's 11 sp, under the 16 sp floor.
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    // Page and section titles, in the cockpit face.
    headlineSmall = TextStyle(
        fontFamily = AuroNumerals,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = AuroNumerals,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 28.sp,
    ),
)

/**
 * B3 (this pass): the Nastaliq line-height adjustment.
 *
 * The scale above is tuned for Latin, whose glyphs need ~1.35× the font size per line. Urdu
 * renders in **Noto Nastaliq**, whose hanging baseline and tall ascenders/descenders need
 * ~2.2× — so every fixed `lineHeight` above FORCES the font into roughly 60% of its natural
 * height, and multi-word Urdu lines clip and overlap vertically. That is the “Urdu looks
 * broken on screen” defect, and it is a metrics defect, not a translation one: the words can
 * be right and the text still unreadable.
 *
 * [URDU_LINE_HEIGHT_SCALE] raises each declared line height to ~2.2× its font size (32 × 1.6
 * = 51.2sp for the 24sp reply, 24 × 1.6 = 38.4sp for the 18sp status lines). It is applied in
 * exactly two places, matching the two independent language questions this surface already
 * separates (ADR-049 D4):
 *
 *  - **Chrome text** — [typographyFor] swaps the whole scale when the chrome language is UR;
 *  - **Turn text** — `replyLineHeightStyle` (in AuroCopilotScreen.kt) merges the same
 *    computed height into a reply whose register is UR_SCRIPT or MIXED, so an Urdu reply
 *    renders unclipped under ENGLISH chrome too.
 *
 * The two applications cannot compound: both SET (never multiply an already-adjusted value),
 * and both compute from the Latin baseline, so UR chrome + UR reply yields exactly one
 * adjustment. EN metrics are untouched — which is also what keeps P3's measured layout floors
 * (taken under EN chrome) valid without a re-measure.
 */
internal const val URDU_LINE_HEIGHT_SCALE = 1.6f

/** The Nastaliq-safe line height for a Latin-tuned [base]. Pure; pinned by [UrduTypographyTest]. */
internal fun urduAdjustedLineHeight(base: TextUnit): TextUnit = (base.value * URDU_LINE_HEIGHT_SCALE).sp

/**
 * The type scale for the ACTIVE chrome language: EN keeps the Latin baseline byte-identical;
 * UR raises every declared line height for Nastaliq. Font SIZES never change — the 16sp floor
 * (ADR-049 D5) and the one-line-glance width budget are Latin/Urdu-invariant decisions.
 */
internal fun typographyFor(chromeLanguage: ChromeLanguage): Typography =
    if (chromeLanguage == ChromeLanguage.EN) {
        ShellTypography
    } else {
        Typography(
            bodyLarge = ShellTypography.bodyLarge.nastaliqLineHeight(),
            titleMedium = ShellTypography.titleMedium.nastaliqLineHeight(),
            titleSmall = ShellTypography.titleSmall.nastaliqLineHeight(),
            labelLarge = ShellTypography.labelLarge.nastaliqLineHeight(),
            labelMedium = ShellTypography.labelMedium.nastaliqLineHeight(),
            bodyMedium = ShellTypography.bodyMedium.nastaliqLineHeight(),
            bodySmall = ShellTypography.bodySmall.nastaliqLineHeight(),
            labelSmall = ShellTypography.labelSmall.nastaliqLineHeight(),
            headlineSmall = ShellTypography.headlineSmall.nastaliqLineHeight(),
            titleLarge = ShellTypography.titleLarge.nastaliqLineHeight(),
        )
    }

private fun TextStyle.nastaliqLineHeight(): TextStyle =
    copy(lineHeight = urduAdjustedLineHeight(lineHeight))
