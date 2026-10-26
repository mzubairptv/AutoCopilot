package com.aurocopilot.aaos

import com.aurocopilot.aaos.InputRowRole.CONTROL
import com.aurocopilot.aaos.InputRowRole.FIELD
import com.aurocopilot.aaos.InputRowRole.INPUT
import kotlin.test.Test
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The input row's line-planning rule ([planInputRow]), as a pure function — the rung-22 discipline.
 *
 * The widths are dp that `InputRowLayoutDeviceTest` measured on the API-35
 * `automotive_1024p_landscape` cloud profile (run 39826906378, Compose density ~1.43): mic 112,
 * send 122, the Urdu language toggle 79, Memory 121, Analytics 129. That profile's row is ~528dp,
 * and the field measured 271dp, which is the 270 this plan computes. Before the fix the plain `Row`
 * squeezed Analytics into one letter per line and the field to zero; these tests pin the rule that
 * replaced it. The plan is unit-agnostic (the composable feeds it px), so dp in = dp out here.
 */
class AdaptiveInputRowTest {

    private val roles = listOf(INPUT, FIELD, INPUT, CONTROL, CONTROL, CONTROL)
    private val widths = listOf(112, 0, 122, 79, 121, 129)
    private val spacing = 12
    /** The shipped constant, so this suite cannot drift from what the row actually uses. */
    private val minField = INPUT_FIELD_MIN_WIDTH.value.toInt()

    /** 112 + 122 + 79 + 121 + 129 + 5 × 12: everything on the row except the field. */
    private val buttonsAndGaps = 623

    private fun plan(maxWidth: Int, roles: List<InputRowRole> = this.roles, widths: List<Int> = this.widths) =
        planInputRow(roles, widths, maxWidth, spacing, minField)

    @Test
    fun `the 1024x768 automotive row wraps the toggles below the input group`() {
        val plan = plan(maxWidth = 528)

        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5)), plan.lines)
        // The field takes the rest of the first line: 528 − 112 − 122 − 2 × 12 (device: 271.09dp).
        assertEquals(270, plan.fieldWidth)
    }

    @Test
    fun `no line the plan produces is wider than the row`() {
        // The defect's own property: a squeezed child is one whose line overflowed. Every line the
        // plan produces fits at the children's NATURAL widths, so nothing is measured below them.
        // (Below ~258 even the input group alone cannot fit; that degenerate width is out of scope.)
        for (maxWidth in listOf(528, 400, 300, 1160, 1400)) {
            val plan = plan(maxWidth)
            for (line in plan.lines) {
                val used = line.sumOf { if (it == 1) plan.fieldWidth!! else widths[it] } +
                    spacing * (line.size - 1)
                assertTrue(used <= maxWidth, "line $line overflows $maxWidth: $used")
            }
            assertEquals((0..5).toList(), plan.lines.flatten(), "every child placed once, in order")
        }
    }

    /**
     * The layout floors' reference panel: 1408x792 Automotive at density ~1.43, a ~796dp row
     * (983.8dp window − the 140dp rail − 2 × 24dp padding, cloud run 39954702502). It must stay ONE
     * line — the floors were measured on that layout, and the 200dp first draft of the minimum
     * wrapped it and took the conversation list under every floor.
     */
    @Test
    fun `the 1408x792 reference panel keeps one line`() {
        val plan = plan(maxWidth = 796)

        assertEquals(listOf((0..5).toList()), plan.lines)
        assertEquals(796 - buttonsAndGaps, plan.fieldWidth)
    }

    /**
     * An INDEPENDENT floor for the shipped minimum (guardian review of ADR-101): the suite above
     * reads the constant, so it alone would follow the constant down. The English hint "Ask the
     * car…" measures ~121dp on the 1408x792 panel (tour screenshot, cloud run 39968197384:
     * 434 → 607 px at density ~1.43), plus the field's 2 × 16dp padding ≈ 153dp; below 150dp the
     * hint clips.
     */
    @Test
    fun `the row mode - the 1408x792 panel keeps FULL, the 1024x768 panel goes COMPACT`() {
        // ADR-103: the threshold is the measured FULL row (623 dp of buttons and gaps) plus the field minimum.
        assertEquals(buttonsAndGaps + minField, FULL_INPUT_ROW_MIN_WIDTH.value.toInt())
        assertEquals(InputRowMode.FULL, inputRowMode(796.dp), "the reference panel the floors were measured on")
        assertEquals(InputRowMode.COMPACT, inputRowMode(528.dp), "the 1024x768 Automotive row")
        assertEquals(InputRowMode.FULL, inputRowMode(FULL_INPUT_ROW_MIN_WIDTH))
        assertEquals(InputRowMode.COMPACT, inputRowMode(FULL_INPUT_ROW_MIN_WIDTH - 1.dp))
        assertEquals(24.dp, copilotSurfacePadding(InputRowMode.FULL), "FULL keeps the measured layout's padding")
        assertEquals(16.dp, copilotSurfacePadding(InputRowMode.COMPACT))
    }

    @Test
    fun `the COMPACT row is one line on the 1024x768 panel, with a usable field`() {
        // mic, field, send, More - every button a 76 dp square.
        val compactRoles = listOf(InputRowRole.INPUT, InputRowRole.FIELD, InputRowRole.INPUT, InputRowRole.INPUT)
        val plan = plan(maxWidth = 528, roles = compactRoles, widths = listOf(76, 0, 76, 76))
        assertEquals(listOf(listOf(0, 1, 2, 3)), plan.lines)
        assertEquals(528 - 3 * 76 - 3 * spacing, plan.fieldWidth)
        assertTrue(plan.fieldWidth!! >= minField)
        // While the mode locks text input there is no field or Send: mic and More only.
        val locked = plan(maxWidth = 528, roles = listOf(InputRowRole.INPUT, InputRowRole.INPUT), widths = listOf(76, 76))
        assertEquals(listOf(listOf(0, 1)), locked.lines)
    }

    @Test
    fun `the field minimum never drops below the width its hint needs`() {
        assertTrue(INPUT_FIELD_MIN_WIDTH.value >= 150f, "INPUT_FIELD_MIN_WIDTH=${INPUT_FIELD_MIN_WIDTH} clips the hint")
    }

    @Test
    fun `a wide display keeps the single line and the field takes the rest`() {
        // A wide row, well above the ~783dp one-line threshold (a 1408px panel at mdpi would give
        // 1408 − the 140dp rail − 2 × 24dp padding = 1220dp).
        val plan = plan(maxWidth = 1160)

        assertEquals(listOf((0..5).toList()), plan.lines)
        assertEquals(1160 - buttonsAndGaps, plan.fieldWidth)
    }

    @Test
    fun `the row wraps exactly when the field would drop below its minimum`() {
        assertEquals(1, plan(maxWidth = buttonsAndGaps + minField).lines.size)
        assertEquals(2, plan(maxWidth = buttonsAndGaps + minField - 1).lines.size)
    }

    @Test
    fun `toggles that do not share a line flow onto further lines rather than squeezing`() {
        // 300dp: the three toggles (79 + 121 + 129 + 2 × 12 = 353) do not fit one line.
        val plan = plan(maxWidth = 300)

        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4), listOf(5)), plan.lines)
    }

    @Test
    fun `with text input locked there is no field and the controls still never squeeze`() {
        // ADR-064: while restrictive the field and send are not rendered — mic plus the toggles.
        val lockedRoles = listOf(INPUT, CONTROL, CONTROL, CONTROL)
        val lockedWidths = listOf(112, 79, 121, 129)

        val wide = plan(maxWidth = 528, roles = lockedRoles, widths = lockedWidths)
        assertEquals(listOf((0..3).toList()), wide.lines, "112 + 329 + 36 = 477 fits 528")
        assertNull(wide.fieldWidth)

        // 450dp: 477 does not fit, so the toggles move below the mic and, at 353dp, share a line.
        val narrow = plan(maxWidth = 450, roles = lockedRoles, widths = lockedWidths)
        assertEquals(listOf(listOf(0), listOf(1, 2, 3)), narrow.lines)
    }
}
