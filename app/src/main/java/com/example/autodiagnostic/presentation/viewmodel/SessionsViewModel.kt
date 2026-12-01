package com.example.autodiagnostic.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class SessionsUiState(
    val isLoading: Boolean = true,
    val cars: List<CarEntity> = emptyList(),
    val sessions: List<DiagnosticSessionEntity> = emptyList(),
    val error: String? = null
)

class SessionsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as AutoDiagnosticApplication).repository

    val uiState: StateFlow<SessionsUiState> = combine(
        repository.observeCars(),
        repository.observeAllSessions()
    ) { cars, sessions ->
        SessionsUiState(isLoading = false, cars = cars, sessions = sessions)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SessionsUiState()
    )
}
