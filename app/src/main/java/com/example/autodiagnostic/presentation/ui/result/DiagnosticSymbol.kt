package com.example.autodiagnostic.presentation.ui.result

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class DiagnosticSymbol(val ink: Color, val surface: Color) {
    SPARK(Color(0xFF954621), Color(0xFFFFE9D8)),
    VALVES(Color(0xFF58438E), Color(0xFFEEE6FF)),
    BELT(Color(0xFF23558E), Color(0xFFE0EEFD)),
    INTAKE(Color(0xFF126C71), Color(0xFFDCF4F2)),
    EXHAUST(Color(0xFF82531D), Color(0xFFFFEDD0)),
    HEALTHY(Color(0xFF176B4D), Color(0xFFDDF3E8)),
    SIGNAL(Color(0xFF435B7B), Color(0xFFE7EEF9))
}

internal fun diagnosticSymbol(classId: String?) = when (classId) {
    "misfire" -> DiagnosticSymbol.SPARK
    "tappet_issue" -> DiagnosticSymbol.VALVES
    "belt_issue" -> DiagnosticSymbol.BELT
    "intake_air_leak" -> DiagnosticSymbol.INTAKE
    "exhaust_leak" -> DiagnosticSymbol.EXHAUST
    "healthy" -> DiagnosticSymbol.HEALTHY
    else -> DiagnosticSymbol.SIGNAL
}

@Composable
internal fun DiagnosticIllustration(symbol: DiagnosticSymbol, iconSize: Dp = 60.dp) {
    val ink = symbol.ink
    Canvas(
        Modifier.size(iconSize).background(
            Brush.linearGradient(listOf(symbol.surface.copy(alpha = 0.6f), symbol.surface)),
            RoundedCornerShape(iconSize * (19f / 60f))
        )
    ) {
        scale(size.width / 60f, size.height / 60f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 2.45f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun path(draw: Path.() -> Unit) = drawPath(Path().apply(draw), ink, style = stroke)
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                drawLine(ink, Offset(x1, y1), Offset(x2, y2), stroke.width, cap = StrokeCap.Round)
            fun circle(x: Float, y: Float, radius: Float) =
                drawCircle(ink, radius, Offset(x, y), style = stroke)
            fun capsule(x: Float, y: Float, width: Float, height: Float, radius: Float) =
                drawRoundRect(ink, Offset(x, y), Size(width, height), CornerRadius(radius), style = stroke)

            when (symbol) {
                DiagnosticSymbol.SPARK -> {
                    capsule(24f, 20f, 12f, 15f, 3f)
                    line(30f, 14f, 30f, 20f)
                    line(24f, 25f, 36f, 25f)
                    line(24f, 30f, 36f, 30f)
                    line(30f, 35f, 30f, 42f)
                    path {
                        moveTo(41f, 33f); lineTo(36f, 40f); lineTo(43f, 40f); lineTo(38f, 48f)
                    }
                    line(18f, 19f, 15f, 16f)
                }
                DiagnosticSymbol.VALVES -> {
                    for (left in listOf(18f, 34f)) {
                        capsule(left, 15f, 8f, 9f, 2f)
                        line(left + 4f, 24f, left + 4f, 44f)
                        line(left - 1f, 44f, left + 9f, 44f)
                        path {
                            moveTo(left, 28f); lineTo(left + 8f, 31f)
                            lineTo(left, 34f); lineTo(left + 8f, 37f)
                        }
                    }
                }
                DiagnosticSymbol.BELT -> {
                    path {
                        moveTo(14f, 33f); lineTo(24f, 18f)
                        cubicTo(28f, 12f, 35f, 13f, 39f, 19f)
                        lineTo(46f, 34f); cubicTo(49f, 40f, 45f, 46f, 39f, 46f)
                        lineTo(22f, 46f); cubicTo(15f, 46f, 10f, 40f, 14f, 33f)
                    }
                    circle(31f, 22f, 4f); circle(22f, 37f, 4f); circle(39f, 37f, 4f)
                }
                DiagnosticSymbol.INTAKE -> {
                    path {
                        moveTo(17f, 34f); lineTo(27f, 34f)
                        quadraticTo(35f, 34f, 35f, 26f)
                        lineTo(35f, 18f); lineTo(43f, 18f); lineTo(43f, 28f)
                        quadraticTo(43f, 42f, 29f, 42f); lineTo(17f, 42f); close()
                    }
                    path {
                        moveTo(13f, 23f); lineTo(26f, 23f)
                        moveTo(22f, 19f); lineTo(26f, 23f); lineTo(22f, 27f)
                    }
                }
                DiagnosticSymbol.EXHAUST -> {
                    capsule(17f, 27f, 22f, 13f, 4f)
                    path { moveTo(11f, 36f); lineTo(14f, 36f); lineTo(17f, 33f) }
                    line(39f, 33f, 46f, 33f)
                    path {
                        moveTo(43f, 25f); quadraticTo(46f, 21f, 50f, 24f)
                        moveTo(42f, 18f); quadraticTo(45f, 14f, 49f, 17f)
                    }
                }
                DiagnosticSymbol.HEALTHY -> {
                    circle(30f, 30f, 15f)
                    path { moveTo(23f, 30f); lineTo(28f, 35f); lineTo(37f, 25f) }
                }
                DiagnosticSymbol.SIGNAL -> {
                    path {
                        moveTo(13f, 31f); lineTo(21f, 31f); lineTo(25f, 23f)
                        lineTo(30f, 39f); lineTo(35f, 27f); lineTo(38f, 31f)
                    }
                    line(43f, 31f, 47f, 31f)
                }
            }
        }
    }
}
