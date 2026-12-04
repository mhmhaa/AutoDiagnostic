package com.example.autodiagnostic.presentation.ui.create_session

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.presentation.state.OperationState
import com.example.autodiagnostic.presentation.ui.components.DiagnosticButton
import com.example.autodiagnostic.presentation.ui.components.DiagnosticDetail
import com.example.autodiagnostic.presentation.ui.components.DiagnosticGlyph
import com.example.autodiagnostic.presentation.ui.components.DiagnosticHero
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScreen
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScroll
import com.example.autodiagnostic.presentation.ui.components.DiagnosticTitle
import com.example.autodiagnostic.presentation.ui.components.FieldShape
import com.example.autodiagnostic.presentation.ui.home.DashboardGlyph
import com.example.autodiagnostic.presentation.viewmodel.CreateSessionViewModel

@Composable
fun CreateSessionScreen(
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
    onOpenCars: () -> Unit,
    viewModel: CreateSessionViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var notes by rememberSaveable { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme

    DiagnosticScreen("Новый сеанс", onBack) {
        DiagnosticScroll {
            DiagnosticHero("Подготовка к записи", "Поставь автомобиль на стоянку и выбери его из гаража.", DashboardGlyph.Wave)
            DiagnosticPanel {
                DiagnosticTitle("Автомобиль")
                when {
                    state.isLoadingCars -> CircularProgressIndicator()
                    state.cars.isEmpty() -> {
                        DiagnosticDetail("Сначала добавь автомобиль в гараж.")
                        DiagnosticButton("Добавить автомобиль", onOpenCars)
                    }
                    else -> Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.cars.forEach { car ->
                            val selected = state.selectedCarId == car.id
                            Surface(
                                shape = FieldShape,
                                color = if (selected) colors.primaryContainer else colors.surface,
                                border = BorderStroke(1.dp, if (selected) colors.primary else colors.surfaceVariant)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 60.dp)
                                        .selectable(selected, role = Role.RadioButton, onClick = { viewModel.selectCar(car.id) })
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    DiagnosticGlyph(DashboardGlyph.Car)
                                    Column(Modifier.weight(1f)) {
                                        DiagnosticTitle("${car.make} ${car.model}")
                                        car.year?.let { DiagnosticDetail("$it г.") }
                                    }
                                    RadioButton(selected = selected, onClick = null)
                                }
                            }
                        }
                    }
                }
            }
            DiagnosticPanel {
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(),
                    label = { Text("Заметки") }, placeholder = { Text("Например, шум на холостом ходу") },
                    minLines = 2, shape = FieldShape)
            }
            when (val operation = state.operationState) {
                is OperationState.Error -> Text(operation.message, color = colors.error)
                OperationState.InProgress -> CircularProgressIndicator()
                else -> Unit
            }
            DiagnosticButton(
                "Создать сеанс",
                onClick = { viewModel.createSession(notes, onCreated) },
                enabled = state.selectedCarId != null && state.operationState != OperationState.InProgress
            )
        }
    }
}
