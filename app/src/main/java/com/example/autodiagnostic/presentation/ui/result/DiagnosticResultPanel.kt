package com.example.autodiagnostic.presentation.ui.result

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.domain.model.POLZA_PIPELINE
import com.example.autodiagnostic.ml.PolzaDiagnosis
import com.example.autodiagnostic.presentation.ui.components.DiagnosticDetail
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticTitle
import com.example.autodiagnostic.presentation.ui.components.resultStatus
import java.text.NumberFormat

@Composable
internal fun DiagnosticResultPanel(result: DiagnosticResultEntity, refreshing: Boolean) {
    val completed = result.status == "completed" && result.className != null
    val classId = result.classId.takeIf { completed }
    val symbol = diagnosticSymbol(classId)
    val title = result.className.takeIf { completed } ?: resultStatus(result.status)
    val advice = diagnosticAdvice(classId)
    val polza = result.pipelineVersion == POLZA_PIPELINE
    val summary = when {
        refreshing -> "Предыдущая оценка · идёт анализ"
        polza -> "Результат сторонней проверки"
        classId == "healthy" -> "Результат по звуку"
        completed -> "Предположение по звуку"
        else -> null
    }

    DiagnosticPanel {
        Text(
            "Что делать",
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DiagnosticIllustration(symbol)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                summary?.let {
                    Text(it, color = symbol.ink, style = MaterialTheme.typography.labelLarge)
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
        }

        result.confidence?.let {
            DiagnosticDetail("Уверенность нейросети · ${NumberFormat.getPercentInstance().format(it)}")
            DiagnosticDetail("Процент отражает уверенность модели в выбранном классе. Вероятность реальной неисправности не измерена.")
        }
        if (polza && result.qualityStatus == "audio_checks_passed") {
            DiagnosticDetail(result.warning)
        }
        Text(advice?.nextStep ?: nextStepFor(result, classId), style = MaterialTheme.typography.bodyLarge)
        if (advice != null) {
            Column(
                Modifier.fillMaxWidth().background(symbol.surface.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Когда действовать срочно", color = symbol.ink, style = MaterialTheme.typography.labelLarge)
                Text(advice.caution, style = MaterialTheme.typography.bodyMedium)
            }
            DiagnosticDetail("Причину стоит подтвердить на осмотре.")
        }
    }
}

private fun nextStepFor(result: DiagnosticResultEntity, classId: String?): String = when {
    result.reasonCode == "RHYTHM_CUE_UNVALIDATED" ->
        "По ритму пока нельзя оценить вероятность пропуска воспламенения. Переключись на «Нейросеть» для отдельной оценки."
    result.reasonCode == "RHYTHM_RECORDING_TOO_SHORT" || result.reasonCode == "RHYTHM_NO_VALID_WINDOWS" ->
        "Запиши несколько секунд холостого хода без перегрузки микрофона и постороннего шума."
    classId == "healthy" -> "Если необычный шум сохраняется или на панели горит предупреждение, обратись в сервис."
    result.status == "insufficient_data" -> when (result.reasonCode) {
        "SIGNAL_TOO_QUIET" -> "Запиши звук заново в более тихом месте, держа телефон неподвижно на безопасном расстоянии."
        "SIGNAL_QUALITY_INSUFFICIENT" -> "Создай новый сеанс и запиши несколько секунд звука. При перегрузке попробуй увеличить расстояние до источника."
        else -> "Создай новый сеанс и повтори запись."
    }
    result.status == "unknown" -> "Повтори запись в тихом месте. Если необычный шум сохраняется, покажи автомобиль специалисту."
    result.status == "model_unavailable" -> "Проверь, что установлена сборка с диагностической моделью."
    result.status == "processing_error" -> "Попробуй повторить анализ. При повторном сбое открой технические детали ниже."
    else -> "Покажи автомобиль специалисту, если необычный шум сохраняется."
}

@Composable
internal fun ResultTechnicalDetails(result: DiagnosticResultEntity) {
    DiagnosticTitle("Качество записи")
    val quality = when (result.qualityStatus) {
        "audio_checks_passed" -> "Базовая проверка аудио пройдена"
        "audio_checks_failed" -> "Аудио не прошло проверку"
        "not_evaluated" -> "Качество аудио не оценено"
        else -> result.qualityStatus
    }
    DiagnosticDetail(quality)
    result.reasonCode?.let { DiagnosticDetail(resultExplanation(it)) }
    val model = if (result.pipelineVersion == POLZA_PIPELINE) result.modelId else result.modelVersion
    model?.let { DiagnosticDetail("Модель · $it") }
    result.pipelineVersion?.let { DiagnosticDetail("Обработка · $it") }
    if (result.warning.isNotBlank()) {
        DiagnosticTitle("Ограничения оценки")
        DiagnosticDetail(if (result.pipelineVersion == POLZA_PIPELINE) PolzaDiagnosis.WARNING else result.warning)
    }
}

private fun resultExplanation(reason: String): String = when (reason) {
    "LOW_CONFIDENCE" -> "Оценка ниже порога уверенности модели."
    "SOURCE_FILE_MISSING" -> "Файл аудиозаписи отсутствует."
    "SOURCE_FILE_CORRUPTED" -> "Файл WAV повреждён или сохранён не полностью."
    "UNSUPPORTED_AUDIO_FORMAT" -> "Требуется моно WAV PCM16 с частотой от 16 до 192 кГц."
    "UNSUPPORTED_SCHEMA_VERSION" -> "Версия сохранённого сеанса не поддерживается."
    "SIGNAL_EMPTY" -> "В проверяемом звуке нет изменяющегося сигнала."
    "SIGNAL_TOO_QUIET" -> "Уровень звука слишком низкий для анализа."
    "SIGNAL_QUALITY_INSUFFICIENT" -> "Запись короче секунды или перегружена."
    "RHYTHM_RECORDING_TOO_SHORT" -> "Для проверки ритма нужно хотя бы две секунды звука."
    "RHYTHM_NO_VALID_WINDOWS" -> "Ни один двухсекундный фрагмент не прошёл проверку качества."
    "RHYTHM_CUE_UNVALIDATED" -> "Ритм измерен. Признак пока не подтверждён для диагностики."
    "POLZA_NOT_ENOUGH_WINDOWS" -> "Для сторонней проверки нужны хотя бы два пригодных фрагмента записи."
    "MODEL_NOT_FOUND" -> "В приложении отсутствуют файл модели или манифест."
    "MODEL_VERSION_INCOMPATIBLE" -> "Модель несовместима с приложением или устройством."
    "PREPROCESSING_FAILED" -> "Не удалось подготовить вход модели."
    "INFERENCE_FAILED" -> "Модель не смогла обработать запись."
    else -> reason
}
