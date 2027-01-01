package com.aurocopilot.ui.analytics.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme

/**
 * UI rung (ADR-090): the ONE colour scheme every surface renders in — the shell's theme and the
 * host-render tests both call this, so a render shows the colours a driver will see.
 *
 * `primary` is the neutral [AuroColors.Accent], not the verified colour. Material paints every
 * filled button, selected chip and focused field with `primary`, so while `primary` was the
 * verified green the Mic, Send and rail buttons all wore the one colour that is supposed to mean
 * "done and verified" (ADR-049's meaning rule). Verification surfaces name [AuroColors.Verified]
 * explicitly instead; `tertiary` stays the caveat colour and `error` the failure colour.
 */
fun auroColorScheme(): ColorScheme = darkColorScheme(
    primary = AuroColors.Accent,
    onPrimary = AuroColors.Background,
    primaryContainer = AuroColors.AccentContainer,
    onPrimaryContainer = AuroColors.OnSurface,
    secondaryContainer = AuroColors.AccentContainer,
    onSecondaryContainer = AuroColors.OnSurface,
    tertiary = AuroColors.Caveat,
    onTertiary = AuroColors.Background,
    error = AuroColors.Error,
    onError = AuroColors.Background,
    background = AuroColors.Background,
    onBackground = AuroColors.OnSurface,
    surface = AuroColors.Surface,
    onSurface = AuroColors.OnSurface,
    surfaceVariant = AuroColors.SurfaceVariant,
    onSurfaceVariant = AuroColors.OnSurfaceVariant,
    surfaceContainerLowest = AuroColors.Background,
    surfaceContainerLow = AuroColors.SurfaceVariant,
    surfaceContainer = AuroColors.SurfaceVariant,
    surfaceContainerHigh = AuroColors.SurfaceRaised,
    surfaceContainerHighest = AuroColors.SurfaceRaised,
    outline = AuroColors.Outline,
    outlineVariant = AuroColors.GaugeTrack,
)
