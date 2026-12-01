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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CarsUiState(
    val isLoading: Boolean = true,
    val cars: List<CarEntity> = emptyList(),
    val operationState: OperationState = OperationState.Idle
)

class CarsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as AutoDiagnosticApplication).repository

    private val _uiState = MutableStateFlow(CarsUiState())
    val uiState: StateFlow<CarsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.observeCars().collect { cars ->
                _uiState.update { it.copy(cars = cars, isLoading = false) }
            }
        }
    }

    fun addCar(make: String, model: String, year: Int?) {
        _uiState.update { it.copy(operationState = OperationState.InProgress) }
        viewModelScope.launch {
            try {
                repository.addCar(make = make, model = model, year = year)
                _uiState.update {
                    it.copy(operationState = OperationState.Success("Автомобиль добавлен"))
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        operationState = OperationState.Error(
                            e.message ?: "Не удалось добавить автомобиль"
                        )
                    )
                }
            }
        }
    }

    fun resetOperationState() {
        _uiState.update { it.copy(operationState = OperationState.Idle) }
    }
}
