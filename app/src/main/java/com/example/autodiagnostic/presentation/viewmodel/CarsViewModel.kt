package com.example.autodiagnostic.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.presentation.state.OperationState
import java.time.Year
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class CarsUiState(
    val isLoading: Boolean = true,
    val cars: List<CarEntity> = emptyList(),
    val appearances: Map<String, VehicleAppearance> = emptyMap()
)

internal data class CarDraft(
    val make: String,
    val model: String,
    val year: String,
    val engine: String,
    val displacement: String,
    val notes: String,
    val appearance: VehicleAppearance
)

internal class CarsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AutoDiagnosticApplication
    private val repository = app.repository
    private val appearance = app.vehicleAppearance
    private val operation = MutableStateFlow<OperationState>(OperationState.Idle)
    val editorOperation = operation.asStateFlow()

    val uiState = combine(repository.observeCars(), appearance.appearances) { cars, appearances ->
        CarsUiState(false, cars, appearances)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CarsUiState())

    fun saveCar(car: CarEntity?, draft: CarDraft, onSaved: () -> Unit) {
        if (operation.value == OperationState.InProgress) return
        val year = draft.year.trim().toIntOrNull()
        val displacement = draft.displacement.trim().replace(',', '.').toDoubleOrNull()
        val message = when {
            draft.make.isBlank() || draft.model.isBlank() -> "Укажи марку и модель."
            draft.year.isNotBlank() && (year == null || year !in 1886..(Year.now().value + 1)) ->
                "Укажи корректный год выпуска."
            draft.displacement.isNotBlank() && (displacement == null || !displacement.isFinite() || displacement <= 0) ->
                "Укажи объём двигателя в литрах, например 1,6."
            else -> null
        }
        if (message != null) {
            operation.value = OperationState.Error(message)
            return
        }

        operation.value = OperationState.InProgress
        viewModelScope.launch {
            try {
                val id = if (car == null) {
                    repository.addCar(draft.make, draft.model, year, draft.engine, displacement, draft.notes)
                } else {
                    val updated = repository.updateCar(car.copy(
                        make = draft.make,
                        model = draft.model,
                        year = year,
                        engineType = draft.engine,
                        engineDisplacementLiters = displacement,
                        notes = draft.notes
                    ))
                    check(updated) { "Автомобиль больше не найден." }
                    car.id
                }
                appearance.save(id, draft.appearance)
                if (car == null) appearance.select(id)
                operation.value = OperationState.Success("Автомобиль сохранён")
                onSaved()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                operation.value = OperationState.Error(error.message ?: "Не удалось сохранить автомобиль.")
            }
        }
    }
}
