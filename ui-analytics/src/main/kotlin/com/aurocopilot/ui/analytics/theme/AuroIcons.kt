package com.aurocopilot.ui.analytics.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * UI rung (ADR-090): the cockpit's glyphs, drawn here as 24-unit stroke paths.
 *
 * Why hand-drawn: the Material icon artifacts are a separate library, and adding a library to a
 * production classpath is an ACR on this project; eleven outline glyphs are not worth one. Every
 * glyph is a plain 2-unit stroke on a 24×24 grid, tinted by the caller, and NEVER the only carrier of
 * meaning — each icon sits beside its text label (a11y: the label is the content description).
 */
object AuroIcons {
    val Copilot: ImageVector by lazy {
        glyph("copilot") {
            // speech bubble
            moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 16f); lineTo(10f, 16f); lineTo(6f, 20f); lineTo(6f, 16f); lineTo(4f, 16f); close()
            moveTo(8f, 10.5f); lineTo(16f, 10.5f)
        }
    }

    val Home: ImageVector by lazy {
        glyph("home") {
            // 2×2 dashboard grid
            moveTo(4f, 4f); lineTo(11f, 4f); lineTo(11f, 11f); lineTo(4f, 11f); close()
            moveTo(13f, 4f); lineTo(20f, 4f); lineTo(20f, 11f); lineTo(13f, 11f); close()
            moveTo(4f, 13f); lineTo(11f, 13f); lineTo(11f, 20f); lineTo(4f, 20f); close()
            moveTo(13f, 13f); lineTo(20f, 13f); lineTo(20f, 20f); lineTo(13f, 20f); close()
        }
    }

    val Car: ImageVector by lazy {
        glyph("car") {
            // side view, nose to the right
            moveTo(4f, 16.5f); lineTo(2.5f, 16.5f); lineTo(2.5f, 12f); lineTo(6f, 11f); lineTo(9f, 7f); lineTo(14f, 7f); lineTo(17.5f, 11f); lineTo(21.5f, 12.5f); lineTo(21.5f, 16.5f); lineTo(20f, 16.5f)
            moveTo(8.5f, 16.5f); lineTo(15.5f, 16.5f)
            moveTo(4f, 16.5f); arcTo(2.2f, 2.2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 8.4f, y1 = 16.5f)
            arcTo(2.2f, 2.2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 4f, y1 = 16.5f)
            moveTo(15.6f, 16.5f); arcTo(2.2f, 2.2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 20f, y1 = 16.5f)
            arcTo(2.2f, 2.2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 15.6f, y1 = 16.5f)
        }
    }

    val Gauge: ImageVector by lazy {
        glyph("gauge") {
            // open dial + needle
            moveTo(4f, 17f); arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 20f, y1 = 17f)
            moveTo(12f, 15f); lineTo(16f, 9f)
        }
    }

    val Diagnostics: ImageVector by lazy {
        glyph("diagnostics") {
            // warning triangle with a bar
            moveTo(12f, 3.5f); lineTo(21f, 19.5f); lineTo(3f, 19.5f); close()
            moveTo(12f, 9.5f); lineTo(12f, 14f)
            moveTo(12f, 16.5f); lineTo(12f, 17f)
        }
    }

    val Trips: ImageVector by lazy {
        glyph("trips") {
            // route: two pins joined by a path
            moveTo(6f, 18f); curveTo(6f, 12f, 18f, 12f, 18f, 6f)
            moveTo(4f, 18f); lineTo(8f, 18f)
            moveTo(16f, 6f); lineTo(20f, 6f)
        }
    }

    val Service: ImageVector by lazy {
        glyph("service") {
            // spanner
            moveTo(14.5f, 4f); arcTo(4.5f, 4.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, x1 = 19.5f, y1 = 10f)
            lineTo(17f, 10f); lineTo(6.5f, 20.5f); lineTo(3.5f, 17.5f); lineTo(14f, 7f); lineTo(14f, 4.5f)
        }
    }

    val Activity: ImageVector by lazy {
        glyph("activity") {
            // list with bullets
            moveTo(9f, 6f); lineTo(20f, 6f)
            moveTo(9f, 12f); lineTo(20f, 12f)
            moveTo(9f, 18f); lineTo(20f, 18f)
            moveTo(4.5f, 6f); lineTo(5f, 6f)
            moveTo(4.5f, 12f); lineTo(5f, 12f)
            moveTo(4.5f, 18f); lineTo(5f, 18f)
        }
    }

    val Drivers: ImageVector by lazy {
        glyph("drivers") {
            // two people
            moveTo(9f, 11f); arcTo(3f, 3f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 9f, y1 = 5f)
            arcTo(3f, 3f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 9f, y1 = 11f)
            moveTo(3f, 20f); curveTo(3f, 15f, 15f, 15f, 15f, 20f)
            moveTo(16f, 5.5f); arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 16f, y1 = 10.5f)
            moveTo(17.5f, 14f); curveTo(19.5f, 14.5f, 21f, 16.5f, 21f, 20f)
        }
    }

    val System: ImageVector by lazy {
        glyph("system") {
            // sliders
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(4f, 17f); lineTo(20f, 17f)
            moveTo(9f, 4.5f); lineTo(9f, 9.5f)
            moveTo(15f, 14.5f); lineTo(15f, 19.5f)
        }
    }

    /** ADR-102: the Graphs destination — axes and a live line. */
    val Graph: ImageVector by lazy {
        glyph("graph") {
            moveTo(4f, 4f); lineTo(4f, 20f); lineTo(20f, 20f)
            moveTo(7f, 15f); lineTo(11f, 10f); lineTo(14f, 13f); lineTo(19f, 7f)
        }
    }

    /** ADR-102: the agent graph — three linked nodes. */
    val AgentGraph: ImageVector by lazy {
        glyph("agent-graph") {
            moveTo(4f, 6f); lineTo(8f, 6f); lineTo(8f, 10f); lineTo(4f, 10f); close()
            moveTo(16f, 4f); lineTo(20f, 4f); lineTo(20f, 8f); lineTo(16f, 8f); close()
            moveTo(16f, 16f); lineTo(20f, 16f); lineTo(20f, 20f); lineTo(16f, 20f); close()
            moveTo(8f, 8f); lineTo(16f, 6f)
            moveTo(8f, 9f); lineTo(16f, 18f)
        }
    }

    /** ADR-103: "more controls" — three dots. */
    val More: ImageVector by lazy {
        glyph("more") {
            moveTo(5.5f, 12f); lineTo(6.5f, 12f)
            moveTo(11.5f, 12f); lineTo(12.5f, 12f)
            moveTo(17.5f, 12f); lineTo(18.5f, 12f)
        }
    }

    /** ADR-102: a forward arrow (callers mirror it under RTL). */
    val Arrow: ImageVector by lazy {
        glyph("arrow") {
            moveTo(4f, 12f); lineTo(19f, 12f)
            moveTo(13f, 6f); lineTo(19f, 12f); lineTo(13f, 18f)
        }
    }

    val Mic: ImageVector by lazy {
        glyph("mic") {
            moveTo(9f, 6f); arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15f, y1 = 6f)
            lineTo(15f, 11f); arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 9f, y1 = 11f); close()
            moveTo(5.5f, 11f); curveTo(5.5f, 19f, 18.5f, 19f, 18.5f, 11f)
            moveTo(12f, 17f); lineTo(12f, 21f)
        }
    }

    /** ADR-105: ends a hands-free conversation (the Mic button while one is running). */
    val Stop: ImageVector by lazy {
        glyph("stop") {
            moveTo(7f, 7f); lineTo(17f, 7f); lineTo(17f, 17f); lineTo(7f, 17f); close()
        }
    }

    val Send: ImageVector by lazy {
        glyph("send") {
            moveTo(4f, 12f); lineTo(20f, 4f); lineTo(14f, 20f); lineTo(11f, 13f); close()
            moveTo(11f, 13f); lineTo(20f, 4f)
        }
    }

    private fun glyph(name: String, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = "auro.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw,
        ).build()
}
