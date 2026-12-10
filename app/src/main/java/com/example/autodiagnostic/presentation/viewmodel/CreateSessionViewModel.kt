package com.example.autodiagnostic.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.presentation.state.OperationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CreateSessionUiState(
    val isLoadingCars: Boolean = true,
    val cars: List<CarEntity> = emptyList(),
    val selectedCarId: String? = null,
    val operationState: OperationState = OperationState.Idle
)

class CreateSessionViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AutoDiagnosticApplication
    private val repository = app.repository
    private val appearance = app.vehicleAppearance

    private val _uiState = MutableStateFlow(CreateSessionUiState())
    val uiState: StateFlow<CreateSessionUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(repository.observeCars(), appearance.activeCarId) { cars, activeId ->
                cars to activeId
            }.collect { (cars, activeId) ->
                _uiState.update { state ->
                    val selected = state.selectedCarId?.takeIf { id -> cars.any { it.id == id } }
                        ?: cars.firstOrNull { it.id == activeId }?.id
                        ?: cars.minByOrNull { it.createdAtUtc }?.id
                    state.copy(
                        cars = cars,
                        isLoadingCars = false,
                        selectedCarId = selected
                    )
                }
            }
        }
    }

    fun selectCar(carId: String) {
        _uiState.update { it.copy(selectedCarId = carId) }
    }

    fun createSession(notes: String, onCreated: (String) -> Unit) {
        val state = _uiState.value
        val carId = state.selectedCarId
        if (carId == null) {
            _uiState.update {
                it.copy(operationState = OperationState.Error("Выберите автомобиль"))
            }
            return
        }

        _uiState.update { it.copy(operationState = OperationState.InProgress) }
        viewModelScope.launch {
            try {
                val sessionId = repository.createSession(
                    carId = carId,
                    notes = notes.ifBlank { null }
                )
                onCreated(sessionId)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        operationState = OperationState.Error(
                            e.message ?: "Не удалось создать сеанс"
                        )
                    )
                }
            }
        }
    }
}
