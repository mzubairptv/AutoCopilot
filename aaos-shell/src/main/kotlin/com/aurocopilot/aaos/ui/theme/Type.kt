package com.aurocopilot.aaos.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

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
        fontSize = 22.sp,
        lineHeight = 30.sp,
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
    // The verification badge — read first, so it is a label style, not a body style.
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
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
)
