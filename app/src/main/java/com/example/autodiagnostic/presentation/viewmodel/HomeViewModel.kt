package com.example.autodiagnostic.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

internal data class HomeUiState(
    val isLoading: Boolean = true,
    val car: CarEntity? = null,
    val cars: List<CarEntity> = emptyList(),
    val appearances: Map<String, VehicleAppearance> = emptyMap(),
    val lastSession: DiagnosticSessionEntity? = null,
    val lastResult: DiagnosticResultEntity? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AutoDiagnosticApplication
    private val repository = app.repository
    private val appearance = app.vehicleAppearance

    val uiState = combine(repository.observeCars(), repository.observeAllSessions(),
        appearance.activeCarId, appearance.appearances
    ) { cars, sessions, activeId, appearances ->
        val ordered = cars.sortedBy { it.createdAtUtc }
        val car = ordered.firstOrNull { it.id == activeId } ?: ordered.firstOrNull()
        val latest = sessions.firstOrNull { it.carId == car?.id }
        HomeUiState(isLoading = false, car = car, cars = ordered, appearances = appearances, lastSession = latest)
    }.flatMapLatest { state ->
        val session = state.lastSession ?: return@flatMapLatest flowOf(state)
        repository.observeResultsForSession(session.id)
            .map { state.copy(lastResult = it.firstOrNull()) }
            .onStart { emit(state) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun selectCar(id: String) = appearance.select(id)
}
