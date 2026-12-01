package com.example.autodiagnostic.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ResultUiState(
    val isLoading: Boolean = true,
    val session: DiagnosticSessionEntity? = null,
    val results: List<DiagnosticResultEntity> = emptyList(),
    val error: String? = null
)

class ResultViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as AutoDiagnosticApplication).repository

    private val _uiState = MutableStateFlow(ResultUiState())
    val uiState: StateFlow<ResultUiState> = _uiState.asStateFlow()

    private var loadedSessionId: String? = null

    fun load(sessionId: String) {
        if (sessionId.isBlank() || loadedSessionId == sessionId) return
        loadedSessionId = sessionId

        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            try {
                val session = repository.getSession(sessionId)
                val results = repository.getResultsForSession(sessionId)
                _uiState.update {
                    it.copy(isLoading = false, session = session, results = results)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = e.message ?: "Не удалось загрузить результат"
                    )
                }
            }
        }
    }
}
