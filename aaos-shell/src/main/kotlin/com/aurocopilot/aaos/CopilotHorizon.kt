package com.aurocopilot.aaos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.ui.HandsFreePhase
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.CabinCar
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.easedColor

/** ADR-166: what the Copilot's horizon is lit by. Each has its own colour, and never without its words. */
internal enum class HorizonLight { QUIET, WORKING, ASKING, READING, VERIFIED, CAVEAT, FAILED }

/**
 * What the strip says: [activity] is what is happening now, [result] how the last command ended. At least one of them is
 * always there. [light] is the horizon's, [resultLight] the result's own words' colour: while the car listens again the
 * horizon shows the listening and the last result stays readable beside it.
 */
internal data class CopilotPresence(
    val light: HorizonLight,
    val activity: LabelSpec?,
    val result: LabelSpec?,
    val resultLight: HorizonLight,
    /** The car itself confirmed a command that changed something in the cabin. */
    val cabinVerified: Boolean,
)

/**
 * The one rule for the strip, pure so the JVM tests pin every row.
 *
 * A waiting question comes first, then work in progress, then the last result. While a request is being worked on, the
 * previous result is gone: it is about another command. CLOSE_MATCH is never [HorizonLight.VERIFIED] and never lights the
 * cabin (ADR-133), because [verificationBadgeTone] decides both.
 */
internal fun copilotPresence(
    outcome: UiCommandOutcome?,
    confirmationPending: Boolean,
    conversationStarted: Boolean,
    turnPhase: UiTurnPhase,
    partialTokenCount: Int,
    turnFailed: Boolean,
    handsFreePhase: HandsFreePhase?,
    micStatus: LabelSpec?,
): CopilotPresence {
    val inFlight = turnPhase == UiTurnPhase.IN_FLIGHT
    val activity = handsFreePhase?.let(::handsFreePhaseLabel) ?: turnPhaseLabel(turnPhase, partialTokenCount) ?: micStatus
    val (resultLight, result) = when {
        inFlight -> HorizonLight.QUIET to null
        confirmationPending -> HorizonLight.ASKING to LabelSpec(R.string.shell_verify_confirmation)
        outcome != null -> horizonLight(outcome) to verificationBadgeLabel(outcome)
        turnFailed -> HorizonLight.FAILED to LabelSpec(R.string.shell_presence_failed)
        activity != null -> HorizonLight.QUIET to null
        // "No command yet" is only true before the first exchange. Later it is only known that there is no result to show.
        else -> HorizonLight.QUIET to LabelSpec(if (conversationStarted) R.string.shell_presence_no_result else R.string.shell_verify_none)
    }
    return CopilotPresence(
        light = if (resultLight != HorizonLight.ASKING && (inFlight || handsFreePhase != null)) HorizonLight.WORKING else resultLight,
        activity = activity,
        result = result,
        resultLight = resultLight,
        cabinVerified = resultLight == HorizonLight.VERIFIED && (outcome as? UiCommandOutcome.VerifiedOutcome)?.capability in CABIN_CAPABILITIES,
    )
}

/**
 * What the strip shows after a press of the microphone. A press that heard nothing leaves the last result; any other press
 * replaces it, and a failed one clears it, so an old green result never stands beside a command that did not go through.
 */
internal fun resultAfterSpokenTurn(outcome: com.aurocopilot.ui.UiPushToTalkOutcome, shown: com.aurocopilot.tooling.CommandResult?): com.aurocopilot.tooling.CommandResult? =
    if (outcome.noSpeech || !outcome.newTurn) shown else outcome.result

/** A result's light. A read is the car's own light, as on Home: a value it gave, no verdict. */
internal fun horizonLight(outcome: UiCommandOutcome): HorizonLight = when {
    outcome == UiCommandOutcome.ConfirmationOutcome -> HorizonLight.ASKING
    else -> when (verificationBadgeTone(outcome)) {
        BadgeTone.NONE -> HorizonLight.QUIET
        BadgeTone.VERIFIED -> HorizonLight.VERIFIED
        BadgeTone.CAVEAT -> HorizonLight.CAVEAT
        BadgeTone.FAILURE -> HorizonLight.FAILED
        BadgeTone.NEUTRAL -> HorizonLight.READING
    }
}

/** Everything the catalog can change is inside the car. Another capability would light nothing until its part is drawn. */
private val CABIN_CAPABILITIES = setOf("HVAC_TEMPERATURE_CONTROL", "HVAC_POWER_CONTROL", "HVAC_FAN_CONTROL", "AUDIO_VOLUME_CONTROL")

/** The horizon's two ends. Only work in progress wears the brand's gradient. */
internal fun horizonColors(light: HorizonLight): Pair<Color, Color> = when (light) {
    HorizonLight.QUIET -> AuroColors.CarUnlit to AuroColors.CarUnlit
    HorizonLight.WORKING -> AuroColors.BrandStart to AuroColors.BrandEnd
    HorizonLight.ASKING -> AuroColors.OnSurface to AuroColors.OnSurface
    HorizonLight.READING -> AuroColors.CarLight to AuroColors.CarLight
    HorizonLight.VERIFIED -> AuroColors.Verified to AuroColors.Verified
    HorizonLight.CAVEAT -> AuroColors.Caveat to AuroColors.Caveat
    HorizonLight.FAILED -> AuroColors.Error to AuroColors.Error
}

private fun resultColor(light: HorizonLight): Color = if (light == HorizonLight.QUIET) AuroColors.OnSurfaceVariant else horizonColors(light).first

internal const val HORIZON_TEST_TAG = "copilot-horizon"
internal const val HORIZON_RESULT_TEST_TAG = "copilot-result"

/**
 * The strip: the words on the left, how the last command ended beside the small car, and the lit line under both. When the
 * two do not fit on one line the result takes a line of its own; neither is ever cut short.
 *
 * @param large the driving view's larger words.
 * @param overBackdrop the launch clip is behind this strip, so the words get a dark plate (ADR-156).
 */
@Composable
internal fun CopilotHorizon(presence: CopilotPresence, outcome: UiCommandOutcome?, inFlight: Boolean, large: Boolean, overBackdrop: Boolean, modifier: Modifier = Modifier) {
    val (from, to) = horizonColors(presence.light)
    val start by easedColor(from, "horizon start")
    val end by easedColor(to, "horizon end")
    val style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium
    val plate = if (overBackdrop) Modifier.backdropPlate(MaterialTheme.colorScheme.background) else Modifier
    Column(
        modifier
            .fillMaxWidth()
            .testTag(HORIZON_TEST_TAG)
            .drawBehind { horizonLine(size.height - HORIZON_INSET.toPx(), start, end, mirrored = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) }
            .padding(bottom = HORIZON_INSET),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Bottom) {
            FlowRow(
                modifier = Modifier.weight(1f).align(Alignment.CenterVertically),
                horizontalArrangement = if (presence.activity != null && presence.result != null) Arrangement.SpaceBetween else if (presence.result != null) Arrangement.End else Arrangement.Start,
            ) {
                presence.activity?.let { label ->
                    val spoken = labelText(turnPhaseStateDescription(UiTurnPhase.IN_FLIGHT))
                    Text(
                        labelText(label),
                        style = style,
                        color = if (presence.light == HorizonLight.WORKING) AuroColors.OnSurface else AuroColors.OnSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp).then(plate)
                            .then(if (inFlight) Modifier.testTag(TURN_PROGRESS_TEST_TAG).semantics { stateDescription = spoken } else Modifier),
                    )
                }
                presence.result?.let { label ->
                    // P3 (ADR-050): the verdict is spoken in its own words, beside the visible ones.
                    val spoken = when {
                        presence.resultLight == HorizonLight.ASKING -> LabelSpec(R.string.shell_a11y_state_confirmation)
                        outcome == null && presence.resultLight == HorizonLight.FAILED -> label
                        else -> verificationStateDescription(outcome)
                    }.let { labelText(it) }
                    Text(
                        isolateUnits(labelText(label)),
                        style = style.copy(fontWeight = if (presence.resultLight == HorizonLight.QUIET) FontWeight.Normal else FontWeight.SemiBold),
                        color = resultColor(presence.resultLight),
                        modifier = plate.testTag(HORIZON_RESULT_TEST_TAG).semantics { stateDescription = spoken },
                    )
                }
            }
            CabinCar(if (presence.cabinVerified) AuroColors.Verified else null, Modifier.size(width = 104.dp, height = 27.dp))
        }
    }
}

private val HORIZON_INSET = 8.dp

/** The same light the Home horizon stands in: a bright line in two wide, faint ones. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.horizonLine(y: Float, start: Color, end: Color, mirrored: Boolean) {
    val (left, right) = if (mirrored) end to start else start to end
    listOf(12f to 0.10f, 5f to 0.22f, 1.5f to 1f).forEach { (width, alpha) ->
        val brush = Brush.horizontalGradient(
            0f to left.copy(alpha = 0f),
            0.12f to left.copy(alpha = alpha),
            0.88f to right.copy(alpha = alpha),
            1f to right.copy(alpha = alpha * 0.4f),
            // From just outside the line: on the AAOS emulator the pixel at the gradient's very start came out white.
            startX = -2f,
            endX = size.width + 2f,
        )
        drawLine(brush, Offset(0f, y), Offset(size.width, y), strokeWidth = width * density)
    }
}

private val MEASURE = Regex("""[-+]?\d+(?:[.,]\d+)?[ \u00A0]?(?:°[CF]|%|km/h|kWh|kPa|km|rpm|bar|psi|L|V)(?![A-Za-z])""")

/**
 * A number and its unit never break across two lines, and inside an Urdu line they are one left-to-right run: "22 °C" is
 * otherwise laid out as "C° 22", because the degree sign and the letter each take the line's direction.
 */
internal fun isolateUnits(text: String): String {
    val urdu = text.any { it in '\u0590'..'\u08FF' }
    return MEASURE.replace(text) { match -> match.value.replace(' ', '\u00A0').let { if (urdu) "\u2066$it\u2069" else it } }
}
