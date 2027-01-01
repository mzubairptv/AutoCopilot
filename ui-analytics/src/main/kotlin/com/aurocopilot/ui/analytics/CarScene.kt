package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.animatedFraction
import kotlin.math.ceil

/**
 * The car, side on, standing on the horizon: one drawing, no maker's shape, every lit part one of [parts]. It faces the
 * end of the line (right in English, left in Urdu), so the engine stands under the engine's reading in both.
 *
 * Halos are wide faint strokes rather than a blur: the head-unit build runs on Android 10, which has no blur effect.
 * The drawing is decoration over readings that are printed as text, so it has no semantics of its own.
 */
@Composable
fun CarScene(parts: List<PartReading>, energy: Float?, modifier: Modifier = Modifier) {
    val level = CarPart.entries.associateWith { part ->
        animatedFraction(
            when (parts.firstOrNull { it.part == part }?.light) {
                PartLight.LIT -> 1f
                PartLight.DIM -> DIM_LEVEL
                PartLight.DARK, null -> 0f
            },
            label = part.name,
        )
    }
    val warned = parts.filter { it.warned }.map { it.part }.toSet()
    val fill = animatedFraction(energy ?: 0f, label = "energy")
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl

    Spacer(
        modifier.drawWithCache {
            val ground = size.height - GROUND_INSET * density
            val scale = minOf((ground - 2f * density) / (CarShape.GROUND - CarShape.ROOF), size.width * MAX_CAR_WIDTH / CarShape.WIDTH)
            val left = (size.width - CarShape.WIDTH * scale) / 2f
            val car = softwareLayer()
            onDrawBehind {
                fun light(part: CarPart) = level.getValue(part).value
                fun hue(part: CarPart) = if (part in warned) AuroColors.Error else AuroColors.CarLight
                val any = CarPart.entries.maxOf(::light)
                withTransform({ if (mirrored) scale(-1f, 1f) }) {
                    sky(ground, light(CarPart.OUTSIDE))
                    horizon(ground, 0.35f + 0.65f * any)
                }
                car.draw(this) {
                    withTransform({
                        if (mirrored) scale(-1f, 1f)
                        translate(left, ground - CarShape.GROUND * scale)
                        scale(scale, scale, Offset.Zero)
                    }) {
                        road(light(CarPart.RANGE), (size.width - left) / scale)
                        // The body hides the horizon behind it, so the car stands in front of the light.
                        drawPath(CarShape.body, AuroColors.Background)
                        drawPath(CarShape.body, Brush.verticalGradient(listOf(AuroColors.SurfaceRaised, AuroColors.Surface), startY = CarShape.ROOF, endY = 190f))
                        engine(light(CarPart.ENGINE), hue(CarPart.ENGINE))
                        cabin(light(CarPart.CABIN))
                        store(light(CarPart.ENERGY), hue(CarPart.ENERGY), fill.value.takeIf { energy != null })
                        drawPath(CarShape.body, AuroColors.CarUnlit, style = line(3.5f))
                        glow(CarShape.body, AuroColors.CarLight, light(CarPart.IGNITION))
                        wheel(CarShape.REAR_WHEEL)
                        wheel(CarShape.FRONT_WHEEL)
                    }
                }
            }
        },
    )
}

/**
 * ADR-166: the same car, small, standing at the end of the Copilot's horizon. Only its cabin can light, in [cabin]'s colour,
 * because everything a command can change (temperature, AC, fan, volume) is inside it. Null leaves it dark. Like [CarScene]
 * it is decoration over words that are printed beside it, so it has no semantics of its own.
 */
@Composable
fun CabinCar(cabin: Color?, modifier: Modifier = Modifier) {
    val level = animatedFraction(if (cabin == null) 0f else 1f, label = "cabin")
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    // While the light fades out it keeps the colour it had.
    val last = remember { mutableStateOf(AuroColors.CarLight) }
    SideEffect { if (cabin != null) last.value = cabin }
    Spacer(
        modifier.drawWithCache {
            val scale = minOf(size.height / (CarShape.GROUND - CarShape.ROOF), size.width / (CarShape.NOSE - CarShape.TAIL))
            val hue = cabin ?: last.value
            val car = softwareLayer()
            onDrawBehind {
                car.draw(this) {
                    withTransform({
                        if (mirrored) scale(-1f, 1f)
                        translate(size.width - CarShape.NOSE * scale, size.height - CarShape.GROUND * scale)
                        scale(scale, scale, Offset.Zero)
                    }) {
                        drawPath(CarShape.body, AuroColors.SurfaceRaised)
                        drawPath(CarShape.glass, AuroColors.Background)
                        if (level.value > 0f) {
                            drawPath(CarShape.glass, hue.copy(alpha = 0.16f * level.value), style = line(70f))
                            drawPath(CarShape.glass, hue.copy(alpha = 0.9f * level.value))
                        }
                        drawPath(CarShape.body, AuroColors.CarUnlit, style = line(9f))
                        listOf(CarShape.REAR_WHEEL, CarShape.FRONT_WHEEL).forEach {
                            drawCircle(AuroColors.Background, CarShape.WHEEL_RADIUS, it)
                            drawCircle(AuroColors.CarUnlit, CarShape.WHEEL_RADIUS - 5f, it, style = Stroke(10f))
                        }
                    }
                }
            }
        },
    )
}

/**
 * The car's curves are drawn into a bitmap by the CPU, and only that bitmap goes to the graphics driver. Drawn directly,
 * they ended the whole AAOS emulator each time Home opened, and a car's driver is no better known than that one. The
 * bitmap is redrawn only when a light changes.
 */
private class SoftwareLayer(private val image: ImageBitmap, private val bleed: Int) {
    private val canvas = Canvas(image)
    private val scope = CanvasDrawScope()

    fun draw(target: DrawScope, block: DrawScope.() -> Unit) {
        val whole = Size(target.size.width + 2f * bleed, target.size.height + 2f * bleed)
        scope.draw(target, target.layoutDirection, canvas, whole) {
            drawRect(Color.Transparent, blendMode = BlendMode.Clear)
            inset(bleed.toFloat()) { block() }
        }
        target.drawImage(image, Offset(-bleed.toFloat(), -bleed.toFloat()))
    }
}

/** As large as the drawing, and [BLEED] more on each side for the light that spills over its edge. */
private fun CacheDrawScope.softwareLayer(): SoftwareLayer {
    val bleed = ceil(BLEED * density).toInt()
    fun whole(side: Float) = ceil(side).toInt().coerceAtLeast(1) + 2 * bleed
    return SoftwareLayer(ImageBitmap(whole(size.width), whole(size.height)), bleed)
}

private fun line(width: Float) = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** A lit edge: two faint wide strokes under a bright one. */
private fun DrawScope.glow(path: Path, color: Color, level: Float) {
    if (level <= 0f) return
    drawPath(path, color.copy(alpha = 0.07f * level), style = line(26f))
    drawPath(path, color.copy(alpha = 0.16f * level), style = line(12f))
    drawPath(path, color.copy(alpha = 0.95f * level), style = line(3.5f))
}

private fun DrawScope.sky(ground: Float, level: Float) {
    if (level <= 0f) return
    val radius = size.width * 0.5f
    withTransform({ scale(1f, 0.42f, Offset(size.width / 2f, ground)) }) {
        drawRect(
            Brush.radialGradient(
                listOf(AuroColors.BrandEnd.copy(alpha = 0.26f * level), AuroColors.BrandStart.copy(alpha = 0.10f * level), Color.Transparent),
                center = Offset(size.width / 2f, ground),
                radius = radius,
            ),
            topLeft = Offset(0f, ground - radius),
            size = Size(size.width, radius),
        )
    }
}

/** The horizon is the brand's line, never a reading. */
private fun DrawScope.horizon(ground: Float, level: Float) {
    fun brush(alpha: Float) = Brush.horizontalGradient(
        0f to Color.Transparent,
        0.22f to AuroColors.BrandStart.copy(alpha = alpha * level),
        0.78f to AuroColors.BrandEnd.copy(alpha = alpha * level),
        1f to Color.Transparent,
        // From just outside the line: on the AAOS emulator the pixel at the gradient's very start came out white.
        startX = -2f,
        endX = size.width + 2f,
    )
    listOf(14f to 0.08f, 6f to 0.18f, 1.5f to 0.9f).forEach { (width, alpha) ->
        drawLine(brush(alpha), Offset(0f, ground), Offset(size.width, ground), strokeWidth = width * density)
    }
}

/** The road ahead, as far as the window goes. Its length is not the range; the number is. */
private fun DrawScope.road(level: Float, end: Float) {
    if (level <= 0f) return
    val from = CarShape.NOSE + 24f
    val path = Path().apply { moveTo(from, CarShape.GROUND); lineTo(end, CarShape.GROUND) }
    val brush = Brush.horizontalGradient(listOf(AuroColors.CarLight.copy(alpha = level), Color.Transparent), startX = from, endX = end)
    drawPath(path, brush, style = line(7f))
    drawPath(path, brush, alpha = 0.18f, style = line(24f))
}

private fun DrawScope.engine(level: Float, color: Color) {
    if (level > 0f) {
        clipPath(CarShape.body) {
            drawRect(
                Brush.radialGradient(listOf(color.copy(alpha = 0.62f * level), Color.Transparent), center = Offset(792f, 150f), radius = 150f),
                topLeft = Offset(640f, 60f),
                size = Size(300f, 200f),
            )
        }
    }
    drawPath(CarShape.bonnet, AuroColors.CarUnlit, style = line(3f))
    glow(CarShape.bonnet, color, level)
}

private fun DrawScope.cabin(level: Float) {
    if (level > 0f) {
        drawPath(
            CarShape.glass,
            Brush.verticalGradient(
                listOf(AuroColors.CarLight.copy(alpha = 0.70f * level), AuroColors.CarLight.copy(alpha = 0.28f * level)),
                startY = CarShape.ROOF,
                endY = 112f,
            ),
        )
        clipPath(CarShape.glass) { CarShape.seats.forEach { drawPath(it, AuroColors.Background.copy(alpha = 0.72f * level)) } }
    }
    drawPath(CarShape.glass, AuroColors.CarUnlit, style = line(3f))
    glow(CarShape.glass, AuroColors.CarLight, level * 0.8f)
    clipPath(CarShape.glass) { drawPath(CarShape.pillar, AuroColors.Surface, style = line(11f)) }
}

/** The tank or battery, filled to the level the car reports. With no percentage only its edge is lit. */
private fun DrawScope.store(level: Float, color: Color, fraction: Float?) {
    val box = CarShape.STORE
    drawPath(CarShape.store, AuroColors.Background)
    if (fraction != null && level > 0f) {
        clipPath(CarShape.store) {
            drawRect(color.copy(alpha = 0.85f * level), topLeft = box.topLeft, size = Size(box.width * fraction, box.height))
        }
    }
    drawPath(CarShape.store, AuroColors.CarUnlit, style = line(3f))
    glow(CarShape.store, color, level * 0.8f)
}

private fun DrawScope.wheel(center: Offset) {
    drawCircle(AuroColors.Background, CarShape.WHEEL_RADIUS, center)
    drawCircle(AuroColors.CarUnlit, CarShape.WHEEL_RADIUS - 3f, center, style = Stroke(6f))
    drawCircle(AuroColors.CarUnlit, 23f, center, style = Stroke(3f))
    drawCircle(AuroColors.CarUnlit, 5f, center)
}

private const val DIM_LEVEL = 0.35f
private const val GROUND_INSET = 6f
private const val BLEED = 12f
private const val MAX_CAR_WIDTH = 0.72f

/** The car's outline in its own units, nose to the right. */
internal object CarShape {
    const val WIDTH = 1000f
    const val GROUND = 272f
    const val ROOF = 40f
    const val NOSE = 940f
    const val TAIL = 56f
    const val WHEEL_RADIUS = 44f
    val REAR_WHEEL = Offset(238f, 228f)
    val FRONT_WHEEL = Offset(772f, 228f)
    val STORE = Rect(330f, 178f, 560f, 212f)
    private const val SILL = 236f
    private const val ARCH = 56f

    val body = Path().apply {
        moveTo(78f, SILL)
        cubicTo(58f, 226f, 56f, 196f, 62f, 172f)
        cubicTo(66f, 146f, 74f, 126f, 104f, 118f)
        cubicTo(150f, 108f, 186f, 110f, 220f, 102f)
        cubicTo(276f, 62f, 330f, ROOF, 424f, ROOF)
        cubicTo(520f, ROOF, 572f, 62f, 646f, 106f)
        cubicTo(742f, 112f, 838f, 124f, 896f, 148f)
        cubicTo(928f, 162f, NOSE, 184f, NOSE, 208f)
        cubicTo(NOSE, 226f, 932f, 234f, 914f, SILL)
        lineTo(FRONT_WHEEL.x + ARCH, SILL)
        arcTo(Rect(FRONT_WHEEL, ARCH), 8f, -196f, false)
        lineTo(REAR_WHEEL.x + ARCH, SILL)
        arcTo(Rect(REAR_WHEEL, ARCH), 8f, -196f, false)
        close()
    }

    val glass = Path().apply {
        moveTo(262f, 104f)
        cubicTo(302f, 74f, 350f, 56f, 424f, 56f)
        cubicTo(506f, 56f, 552f, 74f, 606f, 108f)
        cubicTo(500f, 112f, 380f, 110f, 262f, 104f)
        close()
    }

    val pillar = Path().apply { moveTo(446f, 54f); lineTo(454f, 112f) }

    /** Rear and front seat, seen from the side. */
    val seats = listOf(340f, 494f).map { x ->
        Path().apply {
            moveTo(x - 16f, 120f)
            lineTo(x - 26f, 88f)
            cubicTo(x - 30f, 72f, x - 8f, 70f, x - 4f, 84f)
            lineTo(x + 8f, 120f)
            close()
        }
    }

    val bonnet = Path().apply {
        moveTo(654f, 122f)
        cubicTo(742f, 126f, 826f, 138f, 884f, 160f)
    }

    val store = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(STORE, androidx.compose.ui.geometry.CornerRadius(12f))) }
}
