package com.xm5.connect.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xm5.connect.model.HeadphoneColorway

private data class Xm5ColorPalette(
    val bodyLight: Color,
    val bodyMid: Color,
    val bodyDark: Color,
    val cushionLight: Color,
    val cushionDark: Color,
    val bandHighlight: Color,
    val metallicAccent: Color,
    val micRing: Color,
    val studioGlow: Color
)

private fun HeadphoneColorway.palette(): Xm5ColorPalette = when (this) {
    HeadphoneColorway.BLACK -> Xm5ColorPalette(
        bodyLight = Color(0xFF393B42),
        bodyMid = Color(0xFF23252A),
        bodyDark = Color(0xFF141518),
        cushionLight = Color(0xFF2E3036),
        cushionDark = Color(0xFF101114),
        bandHighlight = Color(0xFF535660),
        metallicAccent = Color(0xFFC5A879),
        micRing = Color(0xFF4F535E),
        studioGlow = Color(0x384C8DF6)
    )
    HeadphoneColorway.PLATINUM_SILVER -> Xm5ColorPalette(
        bodyLight = Color(0xFFE7E2D9),
        bodyMid = Color(0xFFCFC9BE),
        bodyDark = Color(0xFF9F998E),
        cushionLight = Color(0xFFDCD6CB),
        cushionDark = Color(0xFF8C857A),
        bandHighlight = Color(0xFFF6F2EB),
        metallicAccent = Color(0xFF8C7D6B),
        micRing = Color(0xFFABA497),
        studioGlow = Color(0x33D8D0C2)
    )
    HeadphoneColorway.SMOKY_PINK -> HeadphoneColorway.PLATINUM_SILVER.palette().copy(bodyMid = Color(0xFFCFB2AB), bodyLight = Color(0xFFECCFC5))
    HeadphoneColorway.MIDNIGHT_BLUE -> Xm5ColorPalette(
        bodyLight = Color(0xFF36496B),
        bodyMid = Color(0xFF22314C),
        bodyDark = Color(0xFF131D2F),
        cushionLight = Color(0xFF2A3B59),
        cushionDark = Color(0xFF0E1624),
        bandHighlight = Color(0xFF536B96),
        metallicAccent = Color(0xFF9FB4D6),
        micRing = Color(0xFF4A6087),
        studioGlow = Color(0x404C8DF6)
    )
}

/**
 * Custom studio-lit Jetpack Compose Canvas illustration of the Sony WH-1000XM5.
 * Captures the signature seamless rounded headband, slim cylindrical stepless sliders,
 * single-point swivel yokes, soft-fit angled earpads, and matte sculpted oval earcups.
 */
@Composable
fun Xm5HeadphoneIllustration(
    colorway: HeadphoneColorway,
    isConnected: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 186.dp
) {
    val p = colorway.palette()
    val glowAlpha = if (isConnected) 1f else 0.35f

    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.5f

        // 1. Subtle studio radial backdrop glow + soft ground shadow
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    p.studioGlow.copy(alpha = p.studioGlow.alpha * glowAlpha),
                    Color.Transparent
                ),
                center = Offset(cx, h * 0.46f),
                radius = w * 0.52f
            ),
            radius = w * 0.52f,
            center = Offset(cx, h * 0.46f)
        )
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x66000000), Color.Transparent),
                center = Offset(cx, h * 0.90f),
                radius = w * 0.36f
            ),
            topLeft = Offset(cx - w * 0.36f, h * 0.84f),
            size = Size(w * 0.72f, h * 0.12f)
        )

        // 2. Signature XM5 seamless rounded headband arch
        val bandRect = Rect(
            left = w * 0.165f,
            top = h * 0.085f,
            right = w * 0.835f,
            bottom = h * 0.82f
        )
        val bandPath = Path().apply {
            arcTo(
                rect = bandRect,
                startAngleDegrees = 198f,
                sweepAngleDegrees = 144f,
                forceMoveTo = true
            )
        }
        // Headband underside cushion shadow
        drawPath(
            path = bandPath,
            color = p.cushionDark,
            style = Stroke(width = w * 0.088f, cap = StrokeCap.Round)
        )
        // Headband main leather body
        drawPath(
            path = bandPath,
            brush = Brush.linearGradient(
                colors = listOf(p.bodyDark, p.bodyLight, p.bodyMid, p.bodyDark),
                start = Offset(w * 0.2f, h * 0.08f),
                end = Offset(w * 0.8f, h * 0.35f)
            ),
            style = Stroke(width = w * 0.072f, cap = StrokeCap.Round)
        )
        // Top specular rim highlight on headband
        val highlightRect = Rect(
            left = w * 0.185f,
            top = h * 0.072f,
            right = w * 0.815f,
            bottom = h * 0.78f
        )
        val highlightPath = Path().apply {
            arcTo(
                rect = highlightRect,
                startAngleDegrees = 212f,
                sweepAngleDegrees = 116f,
                forceMoveTo = true
            )
        }
        drawPath(
            path = highlightPath,
            color = p.bandHighlight.copy(alpha = 0.55f),
            style = Stroke(width = w * 0.014f, cap = StrokeCap.Round)
        )

        // 3. Slim cylindrical XM5 stepless sliders & swivel stems (left & right)
        fun drawSliderStem(isLeft: Boolean) {
            val sign = if (isLeft) -1f else 1f
            val topX = cx + sign * w * 0.305f
            val topY = h * 0.32f
            val botX = cx + sign * w * 0.328f
            val botY = h * 0.585f

            // Cylindrical stem body
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(p.bodyDark, p.bodyLight, p.bodyDark),
                    startX = minOf(topX, botX) - w * 0.025f,
                    endX = maxOf(topX, botX) + w * 0.025f
                ),
                start = Offset(topX, topY),
                end = Offset(botX, botY),
                strokeWidth = w * 0.036f,
                cap = StrokeCap.Round
            )
            // Subtle metallic Sony brand accent line on yoke
            drawLine(
                color = p.metallicAccent.copy(alpha = 0.9f),
                start = Offset(cx + sign * w * 0.312f, h * 0.39f),
                end = Offset(cx + sign * w * 0.318f, h * 0.455f),
                strokeWidth = w * 0.008f,
                cap = StrokeCap.Round
            )
            // Swivel pivot cap connecting into earcup
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(p.bodyLight, p.bodyDark),
                    center = Offset(botX - sign * w * 0.005f, botY - h * 0.005f),
                    radius = w * 0.034f
                ),
                radius = w * 0.026f,
                center = Offset(botX, botY)
            )
        }
        drawSliderStem(isLeft = true)
        drawSliderStem(isLeft = false)

        // 4. Sculpted oval XM5 earcups + plush soft-fit earpads
        fun drawEarcup(isLeft: Boolean) {
            val sign = if (isLeft) -1f else 1f
            val cupCenterX = cx + sign * w * 0.27f
            val cupCenterY = h * 0.675f
            val tiltAngle = if (isLeft) -11f else 11f

            rotate(degrees = tiltAngle, pivot = Offset(cupCenterX, cupCenterY)) {
                // Inner soft-fit leather earpad cushion
                val padW = w * 0.145f
                val padH = h * 0.315f
                val padOffsetX = -sign * w * 0.068f
                drawOval(
                    brush = Brush.horizontalGradient(
                        colors = if (isLeft) {
                            listOf(p.cushionDark, p.cushionLight, p.cushionDark)
                        } else {
                            listOf(p.cushionDark, p.cushionLight, p.cushionDark)
                        },
                        startX = cupCenterX + padOffsetX - padW / 2f,
                        endX = cupCenterX + padOffsetX + padW / 2f
                    ),
                    topLeft = Offset(cupCenterX + padOffsetX - padW / 2f, cupCenterY - padH / 2f),
                    size = Size(padW, padH)
                )

                // Seam groove between earpad and outer shell
                val shellW = w * 0.185f
                val shellH = h * 0.335f
                val shellOffsetX = sign * w * 0.015f
                drawOval(
                    color = Color(0x66000000),
                    topLeft = Offset(cupCenterX + shellOffsetX - shellW / 2f - sign * w * 0.012f, cupCenterY - shellH / 2f),
                    size = Size(shellW, shellH)
                )

                // Outer matte sculpted oval earcup shell
                drawOval(
                    brush = Brush.linearGradient(
                        colors = listOf(p.bodyLight, p.bodyMid, p.bodyDark),
                        start = Offset(cupCenterX + shellOffsetX - shellW * 0.4f, cupCenterY - shellH * 0.45f),
                        end = Offset(cupCenterX + shellOffsetX + shellW * 0.45f, cupCenterY + shellH * 0.48f)
                    ),
                    topLeft = Offset(cupCenterX + shellOffsetX - shellW / 2f, cupCenterY - shellH / 2f),
                    size = Size(shellW, shellH)
                )

                // Rim specular contour highlight
                drawOval(
                    color = p.bandHighlight.copy(alpha = 0.35f),
                    topLeft = Offset(cupCenterX + shellOffsetX - shellW / 2f + 1.5f, cupCenterY - shellH / 2f + 1.5f),
                    size = Size(shellW - 3f, shellH - 3f),
                    style = Stroke(width = w * 0.008f)
                )

                // XM5 signature twin feed-forward ANC microphone ports
                val micX = cupCenterX + shellOffsetX + sign * shellW * 0.12f
                drawRoundRect(
                    color = p.micRing,
                    topLeft = Offset(micX - w * 0.016f, cupCenterY - shellH * 0.24f),
                    size = Size(w * 0.032f, h * 0.018f),
                    cornerRadius = CornerRadius(w * 0.01f, w * 0.01f)
                )
                drawRoundRect(
                    color = p.micRing.copy(alpha = 0.8f),
                    topLeft = Offset(micX - w * 0.012f, cupCenterY + shellH * 0.22f),
                    size = Size(w * 0.024f, h * 0.014f),
                    cornerRadius = CornerRadius(w * 0.008f, w * 0.008f)
                )
            }
        }
        drawEarcup(isLeft = true)
        drawEarcup(isLeft = false)
    }
}
