package com.example.autodiagnostic.presentation.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.autodiagnostic.presentation.ui.home.DashboardGlyph
import com.example.autodiagnostic.presentation.ui.home.DashboardIcon
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val PanelShape = RoundedCornerShape(24.dp)
internal val FieldShape = RoundedCornerShape(16.dp)
private val DarkBlue = Color(0xFF0D2749)
private val ScreenBlue = Color(0xFFDCE9FA)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiagnosticScreen(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Scaffold(
        containerColor = Color.Transparent,
        modifier = Modifier.background(Brush.verticalGradient(listOf(ScreenBlue, colors.background))),
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Box(
                            Modifier.size(36.dp).background(Color.White, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад", Modifier.size(21.dp))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.widthIn(max = 540.dp).fillMaxSize().padding(horizontal = 20.dp),
                content = content
            )
        }
    }
}

@Composable
internal fun DiagnosticScroll(
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(scrollState).padding(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content
    )
}

@Composable
internal fun DiagnosticHero(title: String, detail: String, glyph: DashboardGlyph) {
    Box(
        Modifier.fillMaxWidth().clip(PanelShape)
            .background(Brush.horizontalGradient(listOf(DarkBlue, Color(0xFF285181))))
    ) {
        Canvas(Modifier.matchParentSize()) {
            val center = Offset(size.width - 44.dp.toPx(), size.height * 0.53f)
            drawCircle(Color.White.copy(alpha = 0.16f), 44.dp.toPx(), center, style = Stroke(1.dp.toPx()))
            drawCircle(Color.White.copy(alpha = 0.12f), 62.dp.toPx(), center, style = Stroke(1.dp.toPx()))
        }
        Row(
            Modifier.fillMaxWidth().padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    color = Color.White)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFDCE9FC))
            }
            DiagnosticGlyph(glyph, tint = Color.White, fill = Color.White.copy(alpha = 0.14f))
        }
    }
}

@Composable
internal fun DiagnosticPanel(content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = PanelShape,
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content)
    }
}

@Composable
internal fun DiagnosticTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun DiagnosticDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun DiagnosticGlyph(
    glyph: DashboardGlyph,
    tint: Color = MaterialTheme.colorScheme.primary,
    fill: Color = MaterialTheme.colorScheme.primaryContainer
) {
    Box(Modifier.size(46.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
        DashboardIcon(glyph, tint, 26.dp)
    }
}

@Composable
internal fun DiagnosticButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    ) { Text(label, fontWeight = FontWeight.SemiBold) }
}

@Composable
internal fun StatusChip(text: String, foreground: Color, fill: Color) {
    Text(
        text,
        Modifier.background(fill, CircleShape).defaultMinSize(minHeight = 28.dp)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = foreground
    )
}

internal fun sessionStatus(status: String) = when (status) {
    "created" -> "Сеанс создан"
    "recording" -> "Идёт запись"
    "recorded" -> "Запись сохранена"
    "incomplete" -> "Запись прервана"
    "quality_failed" -> "Недостаточно данных"
    "processed" -> "Сигнал обработан"
    "diagnosed" -> "Анализ завершён"
    "failed" -> "Ошибка записи"
    else -> status
}

internal fun resultStatus(status: String) = when (status) {
    "completed" -> "Анализ завершён"
    "unknown" -> "Результат неопределён"
    "insufficient_data" -> "Недостаточно данных"
    "model_unavailable" -> "Модель недоступна"
    "processing_error" -> "Ошибка анализа"
    else -> status
}

internal fun diagnosticTime(raw: String) = runCatching {
    Instant.parse(raw).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("ru-RU")))
}.getOrDefault(raw)
