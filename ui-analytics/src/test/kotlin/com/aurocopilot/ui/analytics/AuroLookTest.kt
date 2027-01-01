package com.aurocopilot.ui.analytics

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.statusColor
import java.awt.Font
import java.awt.font.FontRenderContext
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR-165: text reads on every ground it is put on, the light is not a verdict, and the reading face holds still. */
class AuroLookTest {

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun `every text colour passes 4,5 to 1 on every ground`() {
        val grounds = listOf(AuroColors.Background, AuroColors.Surface, AuroColors.SurfaceVariant, AuroColors.SurfaceRaised)
        val text = listOf(AuroColors.OnSurface, AuroColors.OnSurfaceVariant, AuroColors.Outline, AuroColors.Verified, AuroColors.Caveat, AuroColors.Error)
        for (g in grounds) for (t in text) assertTrue(contrast(t, g) >= 4.5f, "$t on $g is ${contrast(t, g)}")
    }

    @Test
    fun `the car's light is no verdict and no data status`() {
        assertFalse(AuroColors.CarLight in setOf(AuroColors.Verified, AuroColors.Caveat, AuroColors.Error) + DataStatus.entries.map(::statusColor))
    }

    @Test
    fun `the reading face has digits of one width, and the degree and percent signs`() {
        for (name in listOf("b612_regular", "b612_bold")) {
            val font = Font.createFont(Font.TRUETYPE_FONT, File("src/main/res/font/$name.ttf")).deriveFont(100f)
            val context = FontRenderContext(null, true, true)
            assertEquals(1, ('0'..'9').map { font.getStringBounds(it.toString(), context).width }.toSet().size, "$name digits")
            "°%—.,:/".forEach { assertTrue(font.canDisplay(it), "$name has no $it") }
        }
    }

    @Test
    fun `an isolated reading keeps its words`() = assertEquals("22 °C", keepLeftToRight("22 °C").trim('\u2066', '\u2069'))
}
