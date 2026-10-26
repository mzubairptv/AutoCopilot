package com.aurocopilot.ui.analytics.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

/**
 * Redesign rung (ADR-102): whether surfaces may animate. [com.aurocopilot.ui.analytics.DrivingModeLayout]
 * provides `true` ONLY while the car is PARKED. While driving, or when the mode is UNKNOWN, every value
 * jumps straight to its new reading: a sweeping arc pulls a moving driver's eye and tells them nothing
 * the number beside it does not (the reasoning behind the original no-animation rule in the gauges).
 *
 * The default is `false`, so a surface hosted outside the layout never animates by accident.
 */
val LocalAuroMotion = staticCompositionLocalOf { false }

/** How long a value eases toward a new reading. Short: one sample period is 1 s. */
const val VALUE_MOTION_MS: Int = 450

/**
 * A drawn fraction that eases toward [target] while motion is allowed, and otherwise IS [target].
 * Only the drawing eases: printed numbers always show the reading as it is.
 */
@Composable
fun animatedFraction(target: Float, label: String): State<Float> =
    if (LocalAuroMotion.current) {
        animateFloatAsState(target, tween(VALUE_MOTION_MS, easing = FastOutSlowInEasing), label = label)
    } else {
        rememberUpdatedState(target)
    }

/** The hairline every card and tile draws: structure, never a status. */
val AuroCardBorder: BorderStroke = BorderStroke(1.dp, AuroColors.Hairline)
