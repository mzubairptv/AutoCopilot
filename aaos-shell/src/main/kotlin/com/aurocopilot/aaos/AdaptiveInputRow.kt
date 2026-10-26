package com.aurocopilot.aaos

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The input row's responsive layout: one line when everything fits, and the toggles wrapped to
 * their own line when it does not.
 *
 * ## The defect this replaces
 *
 * The row was a plain `Row` of up to six children — mic, the weighted text field, send, the
 * language toggle, Memory and Analytics. A `Row` measures its unweighted children first, each
 * against whatever width the ones before it left. The 2026-10-22 cloud runs on the API-35
 * `automotive_1024p_landscape` profile showed the result. That display is 1024x768 px, but Compose
 * runs it at a density of ~1.43 (a 715dp window), so the row is only ~528dp. The buttons alone
 * need ~623dp (mic 112, send 122, language 79, Memory 121, Analytics 129, plus five 12dp gaps), so
 * the LAST button (Analytics) was measured into a sliver and wrapped one letter per line, and the
 * weighted field was handed zero width: the driver had no visible text input at all. No earlier
 * device run saw it, because those ran on the wider 1408x792 profile.
 *
 * ## The rule
 *
 * Every non-field child is measured at its NATURAL width and is never squeezed. If the whole row
 * fits with the field at [INPUT_FIELD_MIN_WIDTH], it stays one line (the wide-display layout is
 * unchanged, so the measured list-height floors of `LayoutRegressionDeviceTest` are untouched).
 * Otherwise the input group (mic, field, send) keeps the first line — the field taking the rest
 * of it — and the [InputRowRole.CONTROL] toggles flow onto the lines below. The cost is one line
 * of height, paid only on a display too narrow for one, and it is the honest trade: the
 * alternative is a control the driver cannot read.
 *
 * The decision is [planInputRow], a pure function, so the rule is pinned on the JVM
 * (`AdaptiveInputRowTest`) and this composable only measures and places.
 */
@Composable
internal fun AdaptiveInputRow(
    modifier: Modifier = Modifier,
    spacing: Dp = 12.dp,
    minFieldWidth: Dp = INPUT_FIELD_MIN_WIDTH,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        if (measurables.isEmpty()) return@Layout layout(constraints.minWidth, 0) {}
        val maxWidth = constraints.maxWidth
        val roles = measurables.map { it.layoutId as? InputRowRole ?: InputRowRole.INPUT }
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = arrayOfNulls<Placeable>(measurables.size)
        measurables.forEachIndexed { i, measurable ->
            if (roles[i] != InputRowRole.FIELD) placeables[i] = measurable.measure(loose)
        }
        val plan = planInputRow(
            roles = roles,
            widths = List(measurables.size) { placeables[it]?.width ?: 0 },
            maxWidth = maxWidth,
            spacing = spacing.roundToPx(),
            minFieldWidth = minFieldWidth.roundToPx(),
        )
        measurables.forEachIndexed { i, measurable ->
            if (roles[i] == InputRowRole.FIELD) {
                val width = plan.fieldWidth ?: 0
                placeables[i] = measurable.measure(
                    Constraints(minWidth = width, maxWidth = width, maxHeight = loose.maxHeight),
                )
            }
        }

        val gap = spacing.roundToPx()
        val lineHeights = plan.lines.map { line -> line.maxOf { placeables[it]!!.height } }
        val height = lineHeights.sum() + gap * (plan.lines.size - 1).coerceAtLeast(0)
        layout(maxWidth, height) {
            var y = 0
            plan.lines.forEachIndexed { lineIndex, line ->
                var x = 0
                line.forEach { i ->
                    val placeable = placeables[i]!!
                    // placeRelative mirrors the row under RTL chrome, as the Row it replaces did.
                    placeable.placeRelative(x, y)
                    x += placeable.width + gap
                }
                y += lineHeights[lineIndex] + gap
            }
        }
    }
}

/** What a child of [AdaptiveInputRow] is — set with `Modifier.layoutId(...)`; untagged = INPUT. */
internal enum class InputRowRole {
    /** Part of the input group that keeps the first line (mic, send). */
    INPUT,

    /** The text field: takes the width its line leaves, never less than the stated minimum. */
    FIELD,

    /** A toggle (language, Memory, Analytics): moves below the input group when the row is full. */
    CONTROL,
}

/**
 * Where each child goes: [lines] holds child indices in composition order, line by line, and
 * [fieldWidth] is the width the field is measured at (null when there is no field — the field is
 * not rendered while the driving mode locks text input, ADR-064).
 */
internal data class InputRowPlan(val lines: List<List<Int>>, val fieldWidth: Int?)

/**
 * The pure line-planning rule behind [AdaptiveInputRow]. All sizes are in the same unit (px on
 * device, any unit in tests); `widths` holds each child's natural width, the field's entry ignored.
 *
 * Invariant (the regression this exists for): every non-field child is placed at its natural
 * width — nothing is ever squeezed below it.
 */
internal fun planInputRow(
    roles: List<InputRowRole>,
    widths: List<Int>,
    maxWidth: Int,
    spacing: Int,
    minFieldWidth: Int,
): InputRowPlan {
    require(roles.size == widths.size) { "one width per child" }
    val all = roles.indices.toList()
    val fieldIndex = roles.indexOf(InputRowRole.FIELD).takeIf { it >= 0 }

    fun fixedWidth(line: List<Int>) =
        line.filter { it != fieldIndex }.sumOf { widths[it] } + spacing * (line.size - 1).coerceAtLeast(0)

    fun fits(line: List<Int>) =
        fixedWidth(line) + (if (fieldIndex in line) minFieldWidth else 0) <= maxWidth

    if (fits(all)) {
        return InputRowPlan(listOf(all), fieldIndex?.let { (maxWidth - fixedWidth(all)).coerceAtLeast(0) })
    }

    val inputLine = all.filter { roles[it] != InputRowRole.CONTROL }
    val lines = mutableListOf<List<Int>>()
    if (inputLine.isNotEmpty()) lines += inputLine
    // The toggles flow greedily below the input group; one wider than the row still gets a line of
    // its own at its natural width rather than being squeezed.
    var current = mutableListOf<Int>()
    for (i in all.filter { roles[it] == InputRowRole.CONTROL }) {
        if (current.isNotEmpty() && !fits(current + i)) {
            lines += current
            current = mutableListOf()
        }
        current += i
    }
    if (current.isNotEmpty()) lines += current

    val fieldWidth = fieldIndex?.let { (maxWidth - fixedWidth(inputLine)).coerceAtLeast(0) }
    return InputRowPlan(lines, fieldWidth)
}

/**
 * The narrowest the text field may be before the toggles wrap: room for the "Ask the car…" hint
 * and a few typed words.
 *
 * 160dp, not the 200dp this rung first used, and the number is device-measured rather than
 * chosen: on the 1408x792 Automotive panel (density ~1.43, a ~796dp row) the buttons and gaps
 * measure ~622dp, which leaves the field ~174dp. That single-line layout is the one
 * `LayoutRegressionDeviceTest`'s floors were measured on (launch 235.46dp = today's 147.4dp + the
 * 88dp second line). At 200dp the row wrapped there and took the conversation list under every
 * floor (cloud run 39954702502). 160dp keeps that layout and still wraps any row too narrow for
 * the buttons themselves (the 1024x768 panel's ~528dp).
 */
internal val INPUT_FIELD_MIN_WIDTH = 160.dp

/**
 * ADR-103: how the Copilot input row is drawn for the width it has.
 *
 * FULL is the row every measured floor was taken on: Mic and Send with their words, and the
 * language / Memory / Analytics toggles inline. COMPACT is for a row too narrow for that on one line:
 * Mic and Send become 76 dp icon buttons (same spoken names) and the three toggles fold into ONE
 * "More" button whose menu offers the same controls (same spoken names, 76 dp items). On the
 * 1024x768 Automotive panel (~528 dp row) that is 76 + 160 + 76 + 76 + 3 x 12 = 424 dp — one line —
 * where FULL wrapped onto a second, 88 dp line and took the conversation list under its floors.
 */
internal enum class InputRowMode { FULL, COMPACT }

/** FULL when the full row fits one line with the field at its minimum; COMPACT otherwise. */
internal fun inputRowMode(rowWidth: androidx.compose.ui.unit.Dp): InputRowMode =
    if (rowWidth >= FULL_INPUT_ROW_MIN_WIDTH) InputRowMode.FULL else InputRowMode.COMPACT

/**
 * The narrowest row that holds the FULL layout on one line, from the device measurements recorded
 * in ADR-101: mic 112 + send 122 + language 79 + Memory 121 + Analytics 129 + five 12 dp gaps
 * (623 dp) + the field's [INPUT_FIELD_MIN_WIDTH] (160 dp). The 1408x792 panel's ~796 dp row stays
 * FULL — byte-for-byte the layout `LayoutRegressionDeviceTest`'s floors were measured on.
 */
internal val FULL_INPUT_ROW_MIN_WIDTH = 783.dp

/**
 * ADR-103: the Copilot surface's padding. The compact panel is also ~16 dp shorter than the 1408x792
 * one (768 vs 792 px at the same density), so the compact surface pays 16 dp padding, not 24.
 */
internal fun copilotSurfacePadding(mode: InputRowMode): androidx.compose.ui.unit.Dp =
    if (mode == InputRowMode.COMPACT) 16.dp else 24.dp
