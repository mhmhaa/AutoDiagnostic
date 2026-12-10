package com.example.autodiagnostic.presentation.ui.session_detail

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.ml.AnalyzeAcousticSession
import com.example.autodiagnostic.ml.AudioAnalysisMethod
import com.example.autodiagnostic.presentation.state.OperationState
import com.example.autodiagnostic.presentation.ui.components.DiagnosticButton
import com.example.autodiagnostic.presentation.ui.components.DiagnosticDetail
import com.example.autodiagnostic.presentation.ui.components.DiagnosticGlyph
import com.example.autodiagnostic.presentation.ui.components.DiagnosticHero
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScreen
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScroll
import com.example.autodiagnostic.presentation.ui.components.DiagnosticTitle
import com.example.autodiagnostic.presentation.ui.components.diagnosticTime
import com.example.autodiagnostic.presentation.ui.components.resultStatus
import com.example.autodiagnostic.presentation.ui.components.sessionStatus
import com.example.autodiagnostic.presentation.ui.home.DashboardGlyph
import com.example.autodiagnostic.presentation.ui.result.DiagnosticResultPanel
import com.example.autodiagnostic.presentation.ui.result.ResultTechnicalDetails
import com.example.autodiagnostic.presentation.viewmodel.SessionDetailViewModel
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionDetailScreen(
    sessionId: String,
    onBack: () -> Unit,
    viewModel: SessionDetailViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    var method by rememberSaveable(sessionId) { mutableStateOf(AudioAnalysisMethod.MODEL) }
    val latest = state.results.firstOrNull { method.matches(it.pipelineVersion) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startRecording() else viewModel.onRecordingPermissionDenied()
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importAudio)
    }
    LaunchedEffect(sessionId) { viewModel.load(sessionId) }
    LaunchedEffect(latest?.id, state.analysisOperation) {
        if (latest != null && state.analysisOperation is OperationState.Success) scroll.animateScrollTo(0)
    }

    DiagnosticScreen("Сеанс", onBack) {
        DiagnosticScroll(scroll) {
            val session = state.session
            when {
                state.isLoading -> CircularProgressIndicator()
                state.error != null -> Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                session != null -> {
                    val carName = listOfNotNull(state.car?.make, state.car?.model).joinToString(" ")
                        .ifBlank { "Автомобиль" }
                    if (AnalyzeAcousticSession.canAnalyze(session)) {
                        DiagnosticPanel {
                            DiagnosticTitle("Способ анализа")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (option in AudioAnalysisMethod.entries) {
                                    FilterChip(
                                        selected = method == option,
                                        onClick = { method = option },
                                        enabled = state.analysisOperation != OperationState.InProgress,
                                        label = { Text(option.title) }
                                    )
                                }
                            }
                            if (method == AudioAnalysisMethod.RHYTHM && latest == null) {
                                DiagnosticDetail("Эксперимент для четырёхцилиндровых двигателей на холостом ходу.")
                            }
                            if (method == AudioAnalysisMethod.POLZA) {
                                DiagnosticDetail("Нужны аккаунт и интернет. Стороннему сервису передаются числовые признаки звука. WAV остаётся на устройстве.")
                            }
                        }
                    }
                    if (latest != null) {
                        DiagnosticResultPanel(latest, refreshing = state.analysisOperation == OperationState.InProgress)
                    } else {
                        DiagnosticHero(
                            "Автомобиль: $carName",
                            sessionStatus(session.status) + " · " + diagnosticTime(session.startedAtUtc),
                            DashboardGlyph.Wave
                        )
                    }
                    RecordingPanel(
                        session = session,
                        capture = state.captureOperation,
                        analysis = state.analysisOperation,
                        method = method,
                        hasResult = latest != null,
                        onStart = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onImport = { audioPicker.launch(arrayOf("audio/*", "application/octet-stream")) },
                        onStop = viewModel::stopRecording,
                        onAnalyze = { viewModel.analyzeAudio(method) }
                    )
                    SessionDetails(session, carName, state.results, latest)
                }
            }
        }
    }
}

@Composable
private fun RecordingPanel(
    session: DiagnosticSessionEntity,
    capture: OperationState,
    analysis: OperationState,
    method: AudioAnalysisMethod,
    hasResult: Boolean,
    onStart: () -> Unit,
    onImport: () -> Unit,
    onStop: () -> Unit,
    onAnalyze: () -> Unit
) {
    val canStart = AutoDiagnosticRepository.canStartRecording(session)
    val recording = session.status == AutoDiagnosticRepository.SESSION_STATUS_RECORDING
    val canAnalyze = AnalyzeAcousticSession.canAnalyze(session)
    val colors = MaterialTheme.colorScheme

    DiagnosticPanel {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            DiagnosticGlyph(DashboardGlyph.Wave)
            DiagnosticTitle(when {
                recording -> "Идёт запись"
                hasResult -> "Запись сеанса"
                else -> "Запись сигналов"
            })
        }
        when {
            recording -> DiagnosticDetail("Держи телефон неподвижно до окончания записи.")
            canStart -> DiagnosticDetail("Телефон запишет звук, данные акселерометра и гироскопа, если он доступен.")
            canAnalyze && !hasResult -> DiagnosticDetail("Запись готова к анализу.")
            canAnalyze -> Unit
            session.audioFilePath == null && session.status in setOf(
                AutoDiagnosticRepository.SESSION_STATUS_RECORDED, AutoDiagnosticRepository.SESSION_STATUS_DIAGNOSED
            ) -> DiagnosticDetail("Аудиозапись доступна только на исходном устройстве.")
            session.status == AutoDiagnosticRepository.SESSION_STATUS_INCOMPLETE ->
                DiagnosticDetail("Запись прервана. Для повторной записи создай новый сеанс.")
            else -> DiagnosticDetail("Для новой записи создай сеанс.")
        }
        when (capture) {
            is OperationState.Error -> Text(capture.message, color = colors.error)
            is OperationState.Success -> DiagnosticDetail(capture.message)
            OperationState.InProgress -> DiagnosticDetail("Подготавливаем звук…")
            OperationState.Idle -> Unit
        }
        when {
            canStart -> {
                DiagnosticButton("Начать запись", onStart, capture != OperationState.InProgress)
                OutlinedButton(
                    onClick = onImport,
                    enabled = capture != OperationState.InProgress,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) { Text("Загрузить аудиофайл") }
                DiagnosticDetail("Моно WAV, 16 бит, от 16 до 192 кГц.")
            }
            recording -> DiagnosticButton("Остановить запись", onStop, capture != OperationState.InProgress)
        }
        if (canAnalyze) {
            SessionAudioPlayback(checkNotNull(session.audioFilePath))
            val label = when {
                analysis == OperationState.InProgress && method == AudioAnalysisMethod.POLZA -> "Выполняем стороннюю проверку…"
                analysis == OperationState.InProgress -> "Анализируем звук…"
                method == AudioAnalysisMethod.POLZA -> "Запустить стороннюю проверку"
                hasResult -> "Повторить анализ"
                else -> "Анализировать звук"
            }
            DiagnosticButton(
                label,
                onAnalyze,
                enabled = capture != OperationState.InProgress && analysis != OperationState.InProgress
            )
        }
        if (analysis is OperationState.Error) Text(analysis.message, color = colors.error)
    }
}

@Composable
private fun SessionDetails(
    session: DiagnosticSessionEntity,
    carName: String,
    results: List<DiagnosticResultEntity>,
    selectedResult: DiagnosticResultEntity?
) {
    var expanded by rememberSaveable(session.id) { mutableStateOf(false) }
    DiagnosticPanel {
        session.notes?.let {
            DiagnosticTitle("Заметки")
            DiagnosticDetail(it)
        }
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
            Text(if (expanded) "Скрыть технические детали" else "Технические детали")
        }
        if (expanded) {
            DiagnosticTitle("Сведения о сеансе")
            DiagnosticDetail(carName)
            DiagnosticDetail("Анализов в сеансе · ${results.size}")
            session.durationMs?.let {
                DiagnosticDetail("Длительность записи · ${"%.1f".format(Locale.forLanguageTag("ru-RU"), it / 1000.0)} с")
            }
            DiagnosticDetail("Начало · ${diagnosticTime(session.startedAtUtc)}")
            DiagnosticDetail("Окончание · ${session.endedAtUtc?.let(::diagnosticTime) ?: "не завершён"}")
            DiagnosticDetail("Схема · ${session.schemaVersion}")
            session.pipelineVersion?.let { DiagnosticDetail("Подготовка сеанса · $it") }
            selectedResult?.let { ResultTechnicalDetails(it) }
            val otherResults = results.filter { it.id != selectedResult?.id }
            if (otherResults.isNotEmpty()) {
                DiagnosticTitle("Другие анализы")
                for (result in otherResults) {
                    val label = result.className ?: resultStatus(result.status)
                    val method = AudioAnalysisMethod.entries.first { it.matches(result.pipelineVersion) }
                    DiagnosticDetail("${diagnosticTime(result.createdAtUtc)} · ${method.title} · $label")
                }
            }
            DiagnosticTitle("Файлы сигналов")
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DiagnosticDetail("Аудио · ${session.audioFilePath ?: "нет файла"}")
                    DiagnosticDetail("Акселерометр · ${session.accelerometerFilePath ?: "нет файла"}")
                    DiagnosticDetail("Гироскоп · ${session.gyroscopeFilePath ?: "нет файла"}")
                    DiagnosticDetail("Метаданные · ${session.metadataFilePath ?: "нет файла"}")
                }
            }
        }
    }
}
