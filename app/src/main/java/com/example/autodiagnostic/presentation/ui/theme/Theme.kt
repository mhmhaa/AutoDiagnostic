package com.example.autodiagnostic.presentation.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val diagnosticColors = lightColorScheme(
    primary = Color(0xFF16365C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE9FC),
    onPrimaryContainer = Color(0xFF102445),
    secondary = Color(0xFF4D688A),
    secondaryContainer = Color(0xFFE0EBFB),
    onSecondaryContainer = Color(0xFF102445),
    background = Color(0xFFF2F6FC),
    onBackground = Color(0xFF101F38),
    surface = Color(0xFFF8FAFE),
    onSurface = Color(0xFF101F38),
    surfaceVariant = Color(0xFFE3EBF7),
    onSurfaceVariant = Color(0xFF526480),
    surfaceContainer = Color(0xFFEAF0F9),
    surfaceContainerHigh = Color(0xFFE3ECF9),
    outline = Color(0xFF6C7E98)
)

@Composable
fun AutoDiagnosticTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = diagnosticColors, content = content)
}
