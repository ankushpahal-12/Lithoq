package app.platform.client.ui.screens.chat.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * WhatsApp-inspired seamless vector doodle wallpaper rendered onto a single cached off-screen
 * [ImageBitmap] tile and repeated across the conversation canvas at 120fps without raster bloat.
 */
@Composable
fun ChatWallpaperBackground(
    modifier: Modifier = Modifier,
    topWash: Color = Color(0xFFEEF5F8),
    midWash: Color = Color(0xFFF6FAFC),
    bottomWash: Color = Color(0xFFEAF2F6),
    patternInk: Color = Color(0xFF1E758C).copy(alpha = 0.068f),
    content: @Composable BoxScope.() -> Unit = {}
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val tilePx = with(density) { 236.dp.toPx().roundToInt().coerceAtLeast(120) }

    val patternBrush = remember(tilePx, density.density, patternInk) {
        val tileBitmap = ImageBitmap(
            width = tilePx,
            height = tilePx,
            config = ImageBitmapConfig.Argb8888
        )
        val canvas = Canvas(tileBitmap)
        val drawScope = CanvasDrawScope()
        drawScope.draw(
            density = density,
            layoutDirection = layoutDirection,
            canvas = canvas,
            size = Size(tilePx.toFloat(), tilePx.toFloat())
        ) {
            val strokePx = with(density) { 1.35.dp.toPx() }
            val stroke = Stroke(
                width = strokePx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            drawWallpaperDoodleTile(
                tileSize = tilePx.toFloat(),
                ink = patternInk,
                stroke = stroke
            )
        }
        ShaderBrush(
            ImageShader(
                image = tileBitmap,
                tileModeX = TileMode.Repeated,
                tileModeY = TileMode.Repeated
            )
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(topWash, midWash, bottomWash)
                )
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(brush = patternBrush)
        }
        content()
    }
}

private fun DrawScope.drawWallpaperDoodleTile(
    tileSize: Float,
    ink: Color,
    stroke: Stroke
) {
    val cell = tileSize / 4f
    val motifScale = cell * 0.42f

    val angles = floatArrayOf(
        -18f, 14f, -10f, 22f,
        16f, -20f, 12f, -15f,
        -12f, 20f, -18f, 14f,
        18f, -14f, 16f, -22f
    )
    val xNudge = floatArrayOf(0.46f, 0.54f, 0.48f, 0.55f)
    val yNudge = floatArrayOf(0.48f, 0.54f, 0.46f, 0.52f)

    for (row in 0 until 4) {
        for (col in 0 until 4) {
            val idx = row * 4 + col
            val cx = col * cell + cell * xNudge[(col + row) % 4]
            val cy = row * cell + cell * yNudge[(row * 2 + col) % 4]
            rotate(degrees = angles[idx], pivot = Offset(cx, cy)) {
                translate(left = cx - motifScale * 0.5f, top = cy - motifScale * 0.5f) {
                    drawMotif(index = idx, s = motifScale, ink = ink, stroke = stroke)
                }
            }
        }
    }
}

private fun DrawScope.drawMotif(
    index: Int,
    s: Float,
    ink: Color,
    stroke: Stroke
) {
    when (index % 12) {
        0 -> {
            // Speech bubble with two tiny lines
            drawRoundRect(
                color = ink,
                topLeft = Offset(s * 0.08f, s * 0.14f),
                size = Size(s * 0.84f, s * 0.62f),
                cornerRadius = CornerRadius(s * 0.18f, s * 0.18f),
                style = stroke
            )
            val tail = Path().apply {
                moveTo(s * 0.28f, s * 0.76f)
                lineTo(s * 0.20f, s * 0.90f)
                lineTo(s * 0.44f, s * 0.76f)
            }
            drawPath(tail, color = ink, style = stroke)
            drawLine(ink, Offset(s * 0.28f, s * 0.36f), Offset(s * 0.72f, s * 0.36f), stroke.width, StrokeCap.Round)
            drawLine(ink, Offset(s * 0.28f, s * 0.52f), Offset(s * 0.56f, s * 0.52f), stroke.width, StrokeCap.Round)
        }
        1 -> {
            // Paper plane send icon
            val plane = Path().apply {
                moveTo(s * 0.10f, s * 0.48f)
                lineTo(s * 0.88f, s * 0.14f)
                lineTo(s * 0.58f, s * 0.86f)
                lineTo(s * 0.44f, s * 0.56f)
                close()
            }
            drawPath(plane, color = ink, style = stroke)
            drawLine(ink, Offset(s * 0.44f, s * 0.56f), Offset(s * 0.86f, s * 0.16f), stroke.width, StrokeCap.Round)
        }
        2 -> {
            // Friendly camera outline
            drawRoundRect(
                color = ink,
                topLeft = Offset(s * 0.10f, s * 0.28f),
                size = Size(s * 0.80f, s * 0.54f),
                cornerRadius = CornerRadius(s * 0.14f, s * 0.14f),
                style = stroke
            )
            val topBump = Path().apply {
                moveTo(s * 0.32f, s * 0.28f)
                lineTo(s * 0.38f, s * 0.16f)
                lineTo(s * 0.62f, s * 0.16f)
                lineTo(s * 0.68f, s * 0.28f)
            }
            drawPath(topBump, color = ink, style = stroke)
            drawCircle(ink, radius = s * 0.14f, center = Offset(s * 0.50f, s * 0.55f), style = stroke)
        }
        3 -> {
            // Musical eighth note pair
            drawCircle(ink, radius = s * 0.11f, center = Offset(s * 0.26f, s * 0.74f), style = stroke)
            drawCircle(ink, radius = s * 0.11f, center = Offset(s * 0.72f, s * 0.66f), style = stroke)
            val beam = Path().apply {
                moveTo(s * 0.37f, s * 0.72f)
                lineTo(s * 0.37f, s * 0.22f)
                lineTo(s * 0.83f, s * 0.14f)
                lineTo(s * 0.83f, s * 0.64f)
            }
            drawPath(beam, color = ink, style = stroke)
        }
        4 -> {
            // Crescent moon
            val moon = Path().apply {
                moveTo(s * 0.62f, s * 0.14f)
                cubicTo(s * 0.24f, s * 0.18f, s * 0.18f, s * 0.66f, s * 0.54f, s * 0.84f)
                cubicTo(s * 0.72f, s * 0.90f, s * 0.82f, s * 0.78f, s * 0.72f, s * 0.76f)
                cubicTo(s * 0.44f, s * 0.74f, s * 0.40f, s * 0.32f, s * 0.66f, s * 0.22f)
                close()
            }
            drawPath(moon, color = ink, style = stroke)
        }
        5 -> {
            // Subtle coffee mug
            drawRoundRect(
                color = ink,
                topLeft = Offset(s * 0.18f, s * 0.32f),
                size = Size(s * 0.50f, s * 0.48f),
                cornerRadius = CornerRadius(s * 0.12f, s * 0.12f),
                style = stroke
            )
            drawArc(
                color = ink,
                startAngle = -90f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(s * 0.58f, s * 0.38f),
                size = Size(s * 0.24f, s * 0.28f),
                style = stroke
            )
            drawLine(ink, Offset(s * 0.32f, s * 0.16f), Offset(s * 0.36f, s * 0.24f), stroke.width, StrokeCap.Round)
            drawLine(ink, Offset(s * 0.50f, s * 0.14f), Offset(s * 0.54f, s * 0.24f), stroke.width, StrokeCap.Round)
        }
        6 -> {
            // Voice mic capsule
            drawRoundRect(
                color = ink,
                topLeft = Offset(s * 0.36f, s * 0.14f),
                size = Size(s * 0.28f, s * 0.46f),
                cornerRadius = CornerRadius(s * 0.14f, s * 0.14f),
                style = stroke
            )
            drawArc(
                color = ink,
                startAngle = 0f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(s * 0.24f, s * 0.34f),
                size = Size(s * 0.52f, s * 0.38f),
                style = stroke
            )
            drawLine(ink, Offset(s * 0.50f, s * 0.72f), Offset(s * 0.50f, s * 0.88f), stroke.width, StrokeCap.Round)
            drawLine(ink, Offset(s * 0.36f, s * 0.88f), Offset(s * 0.64f, s * 0.88f), stroke.width, StrokeCap.Round)
        }
        7 -> {
            // Minimal padlock outline
            drawRoundRect(
                color = ink,
                topLeft = Offset(s * 0.22f, s * 0.44f),
                size = Size(s * 0.56f, s * 0.42f),
                cornerRadius = CornerRadius(s * 0.12f, s * 0.12f),
                style = stroke
            )
            drawArc(
                color = ink,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(s * 0.32f, s * 0.16f),
                size = Size(s * 0.36f, s * 0.44f),
                style = stroke
            )
        }
        8 -> {
            // Four-point star sparkle
            val star = Path().apply {
                moveTo(s * 0.50f, s * 0.10f)
                quadraticTo(s * 0.52f, s * 0.46f, s * 0.90f, s * 0.50f)
                quadraticTo(s * 0.52f, s * 0.54f, s * 0.50f, s * 0.90f)
                quadraticTo(s * 0.48f, s * 0.54f, s * 0.10f, s * 0.50f)
                quadraticTo(s * 0.48f, s * 0.46f, s * 0.50f, s * 0.10f)
                close()
            }
            drawPath(star, color = ink, style = stroke)
        }
        9 -> {
            // Happy smiley face
            drawCircle(ink, radius = s * 0.38f, center = Offset(s * 0.50f, s * 0.50f), style = stroke)
            drawCircle(ink, radius = s * 0.035f, center = Offset(s * 0.38f, s * 0.42f))
            drawCircle(ink, radius = s * 0.035f, center = Offset(s * 0.62f, s * 0.42f))
            drawArc(
                color = ink,
                startAngle = 20f,
                sweepAngle = 140f,
                useCenter = false,
                topLeft = Offset(s * 0.32f, s * 0.38f),
                size = Size(s * 0.36f, s * 0.32f),
                style = stroke
            )
        }
        10 -> {
            // Headphones outline
            drawArc(
                color = ink,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(s * 0.18f, s * 0.18f),
                size = Size(s * 0.64f, s * 0.62f),
                style = stroke
            )
            drawRoundRect(
                color = ink,
                topLeft = Offset(s * 0.14f, s * 0.50f),
                size = Size(s * 0.16f, s * 0.32f),
                cornerRadius = CornerRadius(s * 0.08f, s * 0.08f),
                style = stroke
            )
            drawRoundRect(
                color = ink,
                topLeft = Offset(s * 0.70f, s * 0.50f),
                size = Size(s * 0.16f, s * 0.32f),
                cornerRadius = CornerRadius(s * 0.08f, s * 0.08f),
                style = stroke
            )
        }
        else -> {
            // Subtle heart outline
            val heart = Path().apply {
                moveTo(s * 0.50f, s * 0.84f)
                cubicTo(s * 0.14f, s * 0.60f, s * 0.10f, s * 0.24f, s * 0.34f, s * 0.20f)
                cubicTo(s * 0.44f, s * 0.18f, s * 0.50f, s * 0.28f, s * 0.50f, s * 0.32f)
                cubicTo(s * 0.50f, s * 0.28f, s * 0.56f, s * 0.18f, s * 0.66f, s * 0.20f)
                cubicTo(s * 0.90f, s * 0.24f, s * 0.86f, s * 0.60f, s * 0.50f, s * 0.84f)
                close()
            }
            drawPath(heart, color = ink, style = stroke)
        }
    }
}
