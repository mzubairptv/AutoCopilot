package com.aurocopilot.ui.analytics.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.aurocopilot.ui.analytics.R

/**
 * B612, drawn for Airbus cockpit displays (SIL OFL 1.1, `third_party/fonts/b612/OFL.txt`): readings on
 * cards and page titles only. Running text and Urdu keep the system fonts; B612 has no Arabic letters, so an Urdu title falls back by itself.
 * Its digits are all one width (AuroLookTest), so a changing number does not shift.
 */
val AuroNumerals: FontFamily = FontFamily(
    Font(R.font.b612_regular, FontWeight.Normal),
    Font(R.font.b612_bold, FontWeight.Bold),
)

/** The styles that are not Material roles. */
object AuroType {
    /** A reading on the Home car. */
    val Reading = TextStyle(fontFamily = AuroNumerals, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 36.sp)
}
