package com.example.autodiagnostic.presentation.ui.session_detail

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.presentation.state.OperationState
import com.example.autodiagnostic.presentation.viewmodel.SessionDetailViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionDetailScreen(
    sessionId: String,
    onBack: () -> Unit,
    onOpenResult: (String) -> Unit,
    viewModel: SessionDetailViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startRecording()
        } else {
            viewModel.onRecordingPermissionDenied()
        }
    }

    LaunchedEffect(sessionId) {
        viewModel.load(sessionId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Сеанс") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when {
                uiState.isLoading -> CircularProgressIndicator()
                uiState.error != null -> Text(
                    text = uiState.error.orEmpty(),
                    color = MaterialTheme.colorScheme.error
                )
                uiState.session != null -> {
                    SessionInfo(
                        session = uiState.session!!,
                        carName = listOfNotNull(uiState.car?.make, uiState.car?.model)
                            .joinToString(" ")
                            .ifBlank { "Автомобиль" }
                    )
                    RecordingControls(
                        session = uiState.session!!,
                        captureOperation = uiState.captureOperation,
                        onStartRecording = {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        onStopRecording = viewModel::stopRecording
                    )
                    ResultsSection(results = uiState.results)
                    Button(onClick = { onOpenResult(sessionId) }) {
                        Text("Открыть результат")
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionInfo(session: DiagnosticSessionEntity, carName: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Автомобиль: $carName", style = MaterialTheme.typography.titleSmall)
            InfoLine("Статус", session.status)
            InfoLine("Начало", session.startedAtUtc)
            InfoLine("Окончание", session.endedAtUtc ?: "не завершён")
            InfoLine("Длительность", session.durationMs?.let { "$it мс" } ?: "не указана")
            InfoLine("Схема", session.schemaVersion)
            InfoLine("Pipeline", session.pipelineVersion ?: "не указан")
            session.notes?.let { InfoLine("Заметки", it) }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Файлы сигналов", style = MaterialTheme.typography.titleSmall)
            InfoLine("Аудио", session.audioFilePath ?: "не задано")
            InfoLine("Акселерометр", session.accelerometerFilePath ?: "не задано")
            InfoLine("Гироскоп", session.gyroscopeFilePath ?: "не задано")
            InfoLine("Метаданные", session.metadataFilePath ?: "не задано")
        }
    }
}

@Composable
private fun RecordingControls(
    session: DiagnosticSessionEntity,
    captureOperation: OperationState,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit
) {
    val canStart = session.status == AutoDiagnosticRepository.SESSION_STATUS_CREATED ||
        session.status == AutoDiagnosticRepository.SESSION_STATUS_FAILED ||
        session.status == AutoDiagnosticRepository.SESSION_STATUS_INCOMPLETE
    val canStop = session.status == AutoDiagnosticRepository.SESSION_STATUS_RECORDING
    val operationInProgress = captureOperation == OperationState.InProgress

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Запись сигналов", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "Используются микрофон, акселерометр и гироскоп при наличии. " +
                    "На эмуляторе сигналы могут быть тестовыми.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            when (val operation = captureOperation) {
                is OperationState.Error -> Text(
                    text = operation.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
                OperationState.InProgress -> Text(
                    text = "Выполняется операция записи...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                is OperationState.Success -> Text(
                    text = operation.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                OperationState.Idle -> Unit
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canStart) {
                    Button(
                        onClick = onStartRecording,
                        enabled = !operationInProgress
                    ) {
                        Text("Начать запись")
                    }
                }
                if (canStop) {
                    Button(
                        onClick = onStopRecording,
                        enabled = !operationInProgress
                    ) {
                        Text("Остановить запись")
                    }
                }
            }

            if (!canStart && !canStop) {
                Text(
                    text = "Для текущего статуса сеанса запись недоступна.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ResultsSection(results: List<DiagnosticResultEntity>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Результаты", style = MaterialTheme.typography.titleSmall)
            if (results.isEmpty()) {
                Text(
                    text = "Результатов пока нет. Анализ будет доступен после реализации обработки и модели.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                results.forEach { result ->
                    Text(
                        text = "${result.status}: ${result.className ?: result.reasonCode ?: "без класса"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Text(
        text = "$label: $value",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
