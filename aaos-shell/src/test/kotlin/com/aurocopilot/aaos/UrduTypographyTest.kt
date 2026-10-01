package com.aurocopilot.aaos

import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.ShellTypography
import com.aurocopilot.aaos.ui.theme.TurnDirection
import com.aurocopilot.aaos.ui.theme.URDU_LINE_HEIGHT_SCALE
import com.aurocopilot.aaos.ui.theme.typographyFor
import com.aurocopilot.aaos.ui.theme.urduAdjustedLineHeight
import androidx.compose.ui.text.style.TextDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * B3: the Nastaliq line-height adjustment, as pure functions — the rung-22 discipline.
 *
 * What is pinned:
 *  1. **EN keeps the Latin baseline byte-identical** — [typographyFor] returns the untouched
 *     [ShellTypography] for EN, so P3's measured layout floors (all taken under EN chrome)
 *     remain valid without a re-measure.
 *  2. **UR raises every declared line height by the stated scale** — each style's line height
 *     is the baseline × [URDU_LINE_HEIGHT_SCALE], and no FONT SIZE moves (the 16sp floor is a
 *     language-invariant decision).
 *  3. **The adjustment is idempotent-safe by construction** — [urduAdjustedLineHeight] is a
 *     pure multiply, and both application sites SET the value from the baseline, so UR chrome
 *     + UR reply cannot compound into a doubled height (asserted: re-applying to the adjusted
 *     scale's value is not what any site does, but the value itself stays the single product).
 *  4. **The reply style's direction contract is unchanged** — the B3 addition must not have
 *     altered the pinned ADR-055 rule (AUTO declares Content; explicit paths stay Unspecified),
 *     and the Urdu line height arrives only on the RTL path.
 */
class UrduTypographyTest {

    @Test
    fun `EN chrome keeps the Latin baseline untouched`() {
        assertEquals(ShellTypography, typographyFor(ChromeLanguage.EN))
    }

    @Test
    fun `UR chrome raises every line height and moves no font size`() {
        val adjusted = typographyFor(ChromeLanguage.UR)
        val baseline = ShellTypography

        // Every style the shell declares carries the multiplied line height...
        assertEquals(
            (baseline.bodyLarge.lineHeight.value * URDU_LINE_HEIGHT_SCALE),
            adjusted.bodyLarge.lineHeight.value,
        )
        assertEquals(
            (baseline.labelMedium.lineHeight.value * URDU_LINE_HEIGHT_SCALE),
            adjusted.labelMedium.lineHeight.value,
        )
        assertEquals(
            (baseline.bodySmall.lineHeight.value * URDU_LINE_HEIGHT_SCALE),
            adjusted.bodySmall.lineHeight.value,
        )
        // ...and NO font size moves.
        assertEquals(baseline.bodyLarge.fontSize, adjusted.bodyLarge.fontSize)
        assertEquals(baseline.labelMedium.fontSize, adjusted.labelMedium.fontSize)
        assertEquals(baseline.bodySmall.fontSize, adjusted.bodySmall.fontSize)
    }

    @Test
    fun `the adjustment reaches the Nastaliq-natural band for the reply style`() {
        // 22sp reply × 1.6 = 35.2sp line height — inside the ~2.2x em band Nastaliq needs
        // (the Latin baseline's 30sp forced ~1.36x, which clipped multi-word lines).
        val adjusted = urduAdjustedLineHeight(ShellTypography.bodyLarge.lineHeight)
        assertTrue(
            adjusted.value >= 34f,
            "the adjusted reply line height must reach the Nastaliq-safe band, was ${adjusted.value}sp",
        )
    }

    @Test
    fun `the reply style keeps the ADR-055 direction contract and adds height only for Urdu script`() {
        // AUTO (MIXED) still declares content direction, explicit paths stay unspecified...
        assertEquals(TextDirection.Content, replyTextStyle(null).textDirection)
        assertEquals(TextDirection.Unspecified, replyTextStyle(TurnDirection.LTR).textDirection)
        assertEquals(TextDirection.Unspecified, replyTextStyle(TurnDirection.RTL).textDirection)

        // ...and the Nastaliq height rides ONLY the RTL (Urdu-script) path. The other paths
        // leave the height UNSPECIFIED — "inherit from the merged style" — which is the same
        // one-source-of-truth discipline as the direction property: the merged bodyLarge
        // baseline (Latin, or already-adjusted under UR chrome) is the height those paths get.
        assertEquals(
            urduAdjustedLineHeight(ShellTypography.bodyLarge.lineHeight),
            replyTextStyle(TurnDirection.RTL).lineHeight,
        )
        assertEquals(
            androidx.compose.ui.unit.TextUnit.Unspecified,
            replyTextStyle(TurnDirection.LTR).lineHeight,
        )
        assertEquals(
            androidx.compose.ui.unit.TextUnit.Unspecified,
            replyTextStyle(null).lineHeight,
        )
    }
}
