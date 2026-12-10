package com.example.autodiagnostic.presentation.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.OperationResult
import com.example.autodiagnostic.ml.AnalyzeAcousticSession
import com.example.autodiagnostic.ml.AudioAnalysisMethod
import com.example.autodiagnostic.presentation.state.OperationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SessionDetailUiState(
    val isLoading: Boolean = true,
    val session: DiagnosticSessionEntity? = null,
    val car: CarEntity? = null,
    val results: List<DiagnosticResultEntity> = emptyList(),
    val captureOperation: OperationState = OperationState.Idle,
    val analysisOperation: OperationState = OperationState.Idle,
    val error: String? = null
)

class SessionDetailViewModel(application: Application) : AndroidViewModel(application) {
    private val localData = (application as AutoDiagnosticApplication).accountData()
    private val repository = localData.repository
    private val signalCapture = localData.signalCapture

    private val _uiState = MutableStateFlow(SessionDetailUiState())
    val uiState: StateFlow<SessionDetailUiState> = _uiState.asStateFlow()

    private var loadedSessionId: String? = null

    fun load(sessionId: String) {
        if (sessionId.isBlank() || loadedSessionId == sessionId) return
        loadedSessionId = sessionId

        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            try {
                localData.awaitRecordingRecovery()
                val session = repository.getSession(sessionId)
                if (session == null) {
                    _uiState.update {
                        it.copy(isLoading = false, error = "Сеанс не найден")
                    }
                    return@launch
                }
                val car = repository.getCar(session.carId)
                val results = repository.getResultsForSession(sessionId)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        session = session,
                        car = car,
                        results = results,
                        error = null
                    )
                }

                combine(repository.observeAllSessions(), repository.observeResultsForSession(sessionId)) { sessions, results ->
                    sessions.firstOrNull { it.id == sessionId } to results
                }.collect { (updatedSession, updatedResults) ->
                    _uiState.update { state ->
                        if (updatedSession != null) {
                            state.copy(session = updatedSession, results = updatedResults, isLoading = false, error = null)
                        } else {
                            state.copy(isLoading = false, error = "Сеанс не найден")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = e.message ?: "Не удалось загрузить сеанс"
                    )
                }
            }
        }
    }

    fun startRecording() {
        val session = _uiState.value.session ?: return
        if (!AutoDiagnosticRepository.canStartRecording(session)) return
        if (_uiState.value.captureOperation == OperationState.InProgress) return

        _uiState.update { it.copy(captureOperation = OperationState.InProgress) }
        viewModelScope.launch {
            when (val result = signalCapture.start(session.id)) {
                is OperationResult.Success -> {
                    _uiState.update { it.copy(captureOperation = OperationState.Idle) }
                }
                is OperationResult.Failure -> {
                    _uiState.update {
                        it.copy(captureOperation = OperationState.Error(result.message))
                    }
                }
            }
        }
    }

    fun stopRecording() {
        val sessionId = _uiState.value.session?.id ?: return
        if (_uiState.value.captureOperation == OperationState.InProgress) return

        _uiState.update { it.copy(captureOperation = OperationState.InProgress) }
        viewModelScope.launch {
            when (val result = signalCapture.stop(sessionId)) {
                is OperationResult.Success -> {
                    _uiState.update { it.copy(captureOperation = OperationState.Idle) }
                }
                is OperationResult.Failure -> {
                    _uiState.update {
                        it.copy(captureOperation = OperationState.Error(result.message))
                    }
                }
            }
        }
    }

    fun onRecordingPermissionDenied() {
        _uiState.update {
            it.copy(
                captureOperation = OperationState.Error("Нет разрешения на запись аудио")
            )
        }
    }

    fun importAudio(uri: Uri) {
        val state = _uiState.value
        val session = state.session ?: return
        if (!AutoDiagnosticRepository.canStartRecording(session) || state.captureOperation == OperationState.InProgress) return

        _uiState.update { it.copy(captureOperation = OperationState.InProgress) }
        viewModelScope.launch {
            try {
                when (val result = localData.importAudio(session.id, uri)) {
                    is OperationResult.Success -> {
                        val updated = repository.getSession(session.id)
                        _uiState.update {
                            it.copy(session = updated, captureOperation = OperationState.Success("Аудиофайл сохранён."))
                        }
                    }
                    is OperationResult.Failure -> _uiState.update {
                        it.copy(captureOperation = OperationState.Error(result.message))
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(captureOperation = OperationState.Error("Не удалось сохранить аудиофайл в сеансе."))
                }
            }
        }
    }

    internal fun analyzeAudio(method: AudioAnalysisMethod) {
        val state = _uiState.value
        val session = state.session ?: return
        if (!AnalyzeAcousticSession.canAnalyze(session) ||
            state.captureOperation == OperationState.InProgress || state.analysisOperation == OperationState.InProgress
        ) return
        _uiState.update { it.copy(analysisOperation = OperationState.InProgress) }
        viewModelScope.launch {
            try {
                when (val result = localData.analyzeAcousticSession.run(session.id, method)) {
                    is OperationResult.Success -> {
                        val results = repository.getResultsForSession(session.id)
                        _uiState.update {
                            it.copy(results = results, analysisOperation = OperationState.Success("Результат сохранён."))
                        }
                    }
                    is OperationResult.Failure -> _uiState.update {
                        it.copy(analysisOperation = OperationState.Error(result.message))
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(analysisOperation = OperationState.Error("Не удалось сохранить результат анализа."))
                }
            }
        }
    }
}
