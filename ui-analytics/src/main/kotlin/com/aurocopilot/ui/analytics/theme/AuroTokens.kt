package com.aurocopilot.ui.analytics.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.ui.analytics.DataStatus
import com.aurocopilot.ui.analytics.ScoreBand

/**
 * OBD-UI plan P1: the design tokens, in ONE place. Before this file the palette lived in three
 * (the shell's `ShellColors`, `colors.xml`, and literals scattered through the dashboard cards);
 * the shell's palette now reads from here and `colors.xml` is pinned equal by a JVM test, so the
 * window frame cannot drift from the Compose surface.
 *
 * The meaning rules carried over from ADR-049 are binding: [Verified] licenses a success claim and
 * is used for nothing else; [Caveat] is `CLOSE_MATCH` and other qualified states; [Error] is a
 * stated failure. No data-status colour may equal one of those three (a test pins it), and no
 * status is ever conveyed by colour alone — every chip carries its text.
 */
object AuroColors {
    // ADR-165: true black, so the screen's edge disappears at night and the lit car is what is left.
    // Panels are a step above it with no border; only what can be pressed is raised.
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF0E141A)
    val SurfaceVariant = Color(0xFF0E141A)
    val OnSurface = Color(0xFFF2F5F8)
    val OnSurfaceVariant = Color(0xFFB4BFCA)
    val Outline = Color(0xFF8E9BA8)

    /** Success-licensable verification only. */
    val Verified = Color(0xFF7FC4A8)

    /** `CLOSE_MATCH` and other qualified states — a caveat, never a success and never a failure. */
    val Caveat = Color(0xFFE0B25C)

    /** A stated failure, denial or refusal. */
    val Error = Color(0xFFE06C75)

    /**
     * UI rung (ADR-090): the neutral ACCENT — navigation selection, filled buttons, focused fields,
     * section-header bars. It carries NO verdict: [Verified] is for success-licensing verification
     * only, so the accent is a light steel that equals no meaning colour and no data-status colour
     * (CockpitPresentationTest pins both).
     */
    val Accent = Color(0xFFDDE3EA)

    /** The accent's quiet container: the selected rail item, selected chips. */
    val AccentContainer = Color(0xFF26354A)

    /** Something that can be pressed, and dialogs: one step above [Surface]. */
    val SurfaceRaised = Color(0xFF1B2530)

    /** Gauge track (the unfilled arc / bar). */
    val GaugeTrack = Color(0xFF243142)

    /**
     * Redesign rung (ADR-102): the brand gradient, DECORATIVE ONLY — the wordmark, header rules, the
     * copilot mark, selection accents and chip outlines. It never marks a vehicle value, a data status
     * or a verdict (those keep their own colours, and always their words).
     */
    val BrandStart = Color(0xFF5FD4E6)
    val BrandEnd = Color(0xFF9AA8FF)

    /** ADR-165: the light in the drawn car wherever it is giving a reading. Not a verdict and not a data status. */
    val CarLight = Color(0xFFD3EBF7)

    /** The car's lines where it is saying nothing. */
    val CarUnlit = Color(0xFF3A4754)

    /** Per data status; see [statusColor]. */
    val StatusLive = Color(0xFF6FB3E0)
    val StatusSimulated = Color(0xFFB59CE6)
    val StatusStale = Color(0xFFD08770)

    /** A neutral, non-verdict grey for a quantity that is neither good nor bad (ADR-142: idle time). */
    val Neutral = Color(0xFF6B7A8C)
}

/** Spacing scale (dp). Every surface uses these steps; no ad-hoc padding values. */
object AuroSpacing {
    val Xs = 4.dp
    val S = 8.dp
    val M = 12.dp
    val L = 16.dp
    val Xl = 24.dp
}

/** Shape and size tokens. */
object AuroShape {
    val CardRadius = 18.dp
    val ChipRadius = 10.dp

    /** The shell's measured touch-target floor (ADR-046/050). */
    val MinTouchTarget = 76.dp
}

/** One colour per data status — the chip's TEXT is what carries the meaning. */
fun statusColor(status: DataStatus): Color = when (status) {
    DataStatus.LIVE -> AuroColors.StatusLive
    DataStatus.SIMULATED -> AuroColors.StatusSimulated
    DataStatus.CURRENT -> AuroColors.OnSurfaceVariant
    DataStatus.STALE -> AuroColors.StatusStale
    DataStatus.WAITING -> AuroColors.Outline
    DataStatus.UNAVAILABLE -> AuroColors.OnSurfaceVariant
    DataStatus.UNSUPPORTED -> AuroColors.Outline
}

/**
 * Category accents — one palette shared by the metric cards, tiles, gauges and sparklines.
 *
 * UI rung (ADR-090): cool hues only. The old palette drew POWERTRAIN in red (#EF5350, a shade from
 * the Error colour), so a normal 88 °C coolant reading or 50 km/h sat inside a big red arc that
 * read as an alarm — and only warnings the VEHICLE raises are warnings here. Red, green and amber
 * carry verdict meaning (error / verified / caveat), so no category uses them (CockpitPresentationTest
 * pins the hue band).
 */
fun categoryColor(category: MetricCategory): Color = when (category) {
    MetricCategory.POWERTRAIN -> Color(0xFF8FA8FF)
    MetricCategory.ENERGY -> Color(0xFF4DD0E1)
    MetricCategory.HVAC -> Color(0xFF64B5F6)
    MetricCategory.AUDIO -> Color(0xFFCE93D8)
    MetricCategory.CHASSIS -> Color(0xFFB0BEC5)
    MetricCategory.TRIP -> Color(0xFF81D4FA)
    MetricCategory.ENVIRONMENT -> Color(0xFF9FA8DA)
    MetricCategory.OTHER -> Color(0xFF9E9E9E)
}

/**
 * Graphs rung (ADR-102): one colour per PLOTTED LINE, by its position in the selection, so two
 * signals of the same category (speed and engine speed are both powertrain) never share a colour
 * in an overlay. Same rule as the category hues: cool and neutral only — no red, green or amber,
 * which carry verdict meaning (pinned by GraphsModelTest).
 */
val GraphSeriesPalette: List<Color> = listOf(
    Color(0xFF7FA7FF), // blue
    Color(0xFF4DD9E8), // cyan
    Color(0xFFC58CF2), // violet
    Color(0xFFEEF2F7), // white
)

/** The colour of the line at [index] in the selection. */
fun graphSeriesColor(index: Int): Color = GraphSeriesPalette[index.mod(GraphSeriesPalette.size)]

/** Driving-mode banner accents. */
fun drivingModeColor(mode: UxMode): Color = when (mode) {
    UxMode.DRIVING -> Color(0xFFEF5350)
    UxMode.UNKNOWN -> Color(0xFFBA68C8)
    UxMode.PARKED -> Color(0xFF66BB6A)
}

/** Driving-score band accents. */
fun scoreBandColor(band: ScoreBand): Color = when (band) {
    ScoreBand.EXCELLENT -> Color(0xFF2E7D32)
    ScoreBand.GOOD -> Color(0xFF1565C0)
    ScoreBand.FAIR -> Color(0xFFEF6C00)
    ScoreBand.POOR -> Color(0xFFC62828)
}

/** Opacities used across the cockpit. */
object AuroAlpha {
    /** The faint wash behind an icon, a selected chip, or a grid line. */
    const val TINT: Float = 0.16f
}
