package com.example.autodiagnostic.presentation.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class DashboardGlyph {
    Person, Settings, Wave, Arrow, Car, Bars, Clock, Check, Engine, Home, Grid
}

@Composable
internal fun DashboardIcon(glyph: DashboardGlyph, tint: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, this.size.height / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun path(draw: Path.() -> Unit) = drawPath(Path().apply(draw), tint, style = stroke)
            fun ring(x: Float, y: Float, radius: Float) = drawCircle(tint, radius, Offset(x, y), style = stroke)
            fun box(x: Float, y: Float, w: Float, h: Float, r: Float = 1.2f) =
                drawRoundRect(tint, Offset(x, y), Size(w, h), CornerRadius(r), style = stroke)

            when (glyph) {
                DashboardGlyph.Person -> {
                    ring(12f, 6.5f, 3.4f)
                    path {
                        moveTo(4f, 20f)
                        cubicTo(4f, 15.8f, 7f, 13.2f, 12f, 13.2f)
                        cubicTo(17f, 13.2f, 20f, 15.8f, 20f, 20f)
                        quadraticTo(20f, 21f, 19f, 21f)
                        lineTo(5f, 21f)
                        quadraticTo(4f, 21f, 4f, 20f)
                    }
                }
                DashboardGlyph.Settings -> {
                    ring(12f, 12f, 3.1f)
                    path {
                        moveTo(10f, 2.8f)
                        lineTo(14f, 2.8f); lineTo(15f, 5.2f); lineTo(17.2f, 6.5f)
                        lineTo(19.8f, 6.1f); lineTo(21.8f, 9.5f); lineTo(20.1f, 11.6f)
                        lineTo(20.1f, 12.4f); lineTo(21.8f, 14.5f); lineTo(19.8f, 17.9f)
                        lineTo(17.2f, 17.5f); lineTo(15f, 18.8f); lineTo(14f, 21.2f)
                        lineTo(10f, 21.2f); lineTo(9f, 18.8f); lineTo(6.8f, 17.5f)
                        lineTo(4.2f, 17.9f); lineTo(2.2f, 14.5f); lineTo(3.9f, 12.4f)
                        lineTo(3.9f, 11.6f); lineTo(2.2f, 9.5f); lineTo(4.2f, 6.1f)
                        lineTo(6.8f, 6.5f); lineTo(9f, 5.2f); close()
                    }
                }
                DashboardGlyph.Wave -> path {
                    moveTo(1f, 12f)
                    lineTo(5f, 12f); lineTo(7f, 9.6f); lineTo(9f, 14.2f)
                    lineTo(11.9f, 3f); lineTo(14.1f, 21f); lineTo(17f, 10.4f)
                    lineTo(19f, 13.5f); lineTo(20.5f, 12f); lineTo(23f, 12f)
                }
                DashboardGlyph.Arrow -> path {
                    moveTo(4.5f, 12f); lineTo(19f, 12f)
                    moveTo(13.2f, 6.2f); lineTo(19f, 12f); lineTo(13.2f, 17.8f)
                }
                DashboardGlyph.Car -> {
                    box(2.8f, 10f, 18.4f, 7.8f, 2.8f)
                    path {
                        moveTo(4.2f, 10.1f); lineTo(6.5f, 5.4f)
                        quadraticTo(7f, 4.2f, 8.5f, 4.2f)
                        lineTo(15.5f, 4.2f)
                        quadraticTo(17f, 4.2f, 17.5f, 5.4f)
                        lineTo(19.8f, 10.1f)
                        moveTo(4.2f, 17.6f); lineTo(4.2f, 20f); lineTo(6.6f, 20f); lineTo(6.6f, 17.8f)
                        moveTo(17.4f, 17.8f); lineTo(17.4f, 20f); lineTo(19.8f, 20f); lineTo(19.8f, 17.6f)
                        moveTo(5.8f, 13.9f); lineTo(8f, 13.9f)
                        moveTo(16f, 13.9f); lineTo(18.2f, 13.9f)
                    }
                }
                DashboardGlyph.Bars -> {
                    box(3.4f, 13.4f, 3.8f, 7.6f, 0.8f)
                    box(10.1f, 3.2f, 3.8f, 17.8f, 0.8f)
                    box(16.8f, 8.6f, 3.8f, 12.4f, 0.8f)
                }
                DashboardGlyph.Clock -> {
                    ring(12f, 12f, 9f)
                    path { moveTo(12f, 6.2f); lineTo(12f, 12f); lineTo(16f, 14.4f) }
                }
                DashboardGlyph.Check -> path {
                    moveTo(5f, 12f); lineTo(9.7f, 16.7f); lineTo(19.4f, 7.4f)
                }
                DashboardGlyph.Engine -> path {
                    moveTo(2f, 8f); lineTo(2f, 17f)
                    moveTo(2f, 12.5f); lineTo(5f, 12.5f)
                    moveTo(10f, 3f); lineTo(16f, 3f)
                    moveTo(13f, 3f); lineTo(13f, 6f)
                    moveTo(5f, 9f); lineTo(8f, 9f); lineTo(10f, 6f)
                    lineTo(16f, 6f); lineTo(18f, 9f); lineTo(20f, 9f); lineTo(20f, 7.5f)
                    lineTo(22f, 7.5f); lineTo(22f, 17.5f); lineTo(20f, 17.5f); lineTo(20f, 16f)
                    lineTo(17.8f, 16f); lineTo(17.8f, 19.2f); lineTo(9f, 19.2f)
                    lineTo(5f, 16f); close()
                }
                DashboardGlyph.Home -> path {
                    moveTo(3.8f, 10.2f); lineTo(12f, 3.3f); lineTo(20.2f, 10.2f)
                    lineTo(20.2f, 20.7f); lineTo(14.8f, 20.7f); lineTo(14.8f, 14f)
                    lineTo(9.2f, 14f); lineTo(9.2f, 20.7f); lineTo(3.8f, 20.7f); close()
                }
                DashboardGlyph.Grid -> {
                    box(3.2f, 3.2f, 6.8f, 6.8f)
                    box(14f, 3.2f, 6.8f, 6.8f)
                    box(3.2f, 14f, 6.8f, 6.8f)
                    box(14f, 14f, 6.8f, 6.8f)
                }
            }
        }
    }
}
