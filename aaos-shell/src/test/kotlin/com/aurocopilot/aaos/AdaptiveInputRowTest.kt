package com.aurocopilot.aaos

import com.aurocopilot.aaos.InputRowRole.CONTROL
import com.aurocopilot.aaos.InputRowRole.FIELD
import com.aurocopilot.aaos.InputRowRole.INPUT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The input row's line-planning rule ([planInputRow]), as a pure function — the rung-22 discipline.
 *
 * The widths are the ones the 2026-10-22 cloud run rendered on the API-35
 * `automotive_1024p_landscape` profile (mdpi, so px == dp): mic 160, send 173, the Urdu language
 * toggle 112, Memory 172, and Analytics at its natural ~228. That run's row was 776dp wide
 * (1024 − the 200dp cockpit rail − 2 × 24dp padding), and the plain `Row` squeezed Analytics into
 * one letter per line and the field to zero. These tests pin the rule that replaced it.
 */
class AdaptiveInputRowTest {

    private val roles = listOf(INPUT, FIELD, INPUT, CONTROL, CONTROL, CONTROL)
    private val widths = listOf(160, 0, 173, 112, 172, 228)
    private val spacing = 12
    private val minField = 200

    private fun plan(maxWidth: Int, roles: List<InputRowRole> = this.roles, widths: List<Int> = this.widths) =
        planInputRow(roles, widths, maxWidth, spacing, minField)

    @Test
    fun `the 1024dp automotive row wraps the toggles below the input group`() {
        val plan = plan(maxWidth = 776)

        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5)), plan.lines)
        // The field takes the rest of the first line: 776 − 160 − 173 − 2 × 12.
        assertEquals(419, plan.fieldWidth)
    }

    @Test
    fun `no toggle is ever placed on a line wider than the row`() {
        // The defect's own property: a squeezed child is one whose line overflowed. Every line the
        // plan produces fits at the children's NATURAL widths, so nothing is measured below them.
        for (maxWidth in listOf(776, 600, 500, 400, 1160, 1400)) {
            val plan = plan(maxWidth)
            for (line in plan.lines) {
                val used = line.sumOf { if (it == 1) plan.fieldWidth!! else widths[it] } +
                    spacing * (line.size - 1)
                assertTrue(used <= maxWidth || line.size == 1, "line $line overflows $maxWidth: $used")
            }
            assertEquals((0..5).toList(), plan.lines.flatten(), "every child placed once, in order")
        }
    }

    @Test
    fun `a wide display keeps the single line and the field takes the rest`() {
        // 1408x792 default: 1160dp of row. 160 + 173 + 112 + 172 + 228 + 5 × 12 = 905, + 200 fits.
        val plan = plan(maxWidth = 1160)

        assertEquals(listOf((0..5).toList()), plan.lines)
        assertEquals(1160 - 905, plan.fieldWidth)
    }

    @Test
    fun `the row wraps exactly when the field would drop below its minimum`() {
        assertEquals(1, plan(maxWidth = 905 + minField).lines.size)
        assertEquals(2, plan(maxWidth = 905 + minField - 1).lines.size)
    }

    @Test
    fun `toggles that do not share a line flow onto further lines rather than squeezing`() {
        // 400dp: the three toggles (112 + 172 + 228 + 2 × 12 = 536) do not fit one line.
        val plan = plan(maxWidth = 400)

        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4), listOf(5)), plan.lines)
    }

    @Test
    fun `with text input locked there is no field and the controls still never squeeze`() {
        // ADR-064: while restrictive the field and send are not rendered — mic plus the toggles.
        val lockedRoles = listOf(INPUT, CONTROL, CONTROL, CONTROL)
        val lockedWidths = listOf(160, 112, 172, 228)

        val wide = plan(maxWidth = 776, roles = lockedRoles, widths = lockedWidths)
        assertEquals(listOf((0..3).toList()), wide.lines, "160 + 512 + 36 = 708 fits 776")
        assertNull(wide.fieldWidth)

        // 600dp: 708 does not fit, so the toggles move below the mic — and, at 536dp, share a line.
        val narrow = plan(maxWidth = 600, roles = lockedRoles, widths = lockedWidths)
        assertEquals(listOf(listOf(0), listOf(1, 2, 3)), narrow.lines)
    }
}
