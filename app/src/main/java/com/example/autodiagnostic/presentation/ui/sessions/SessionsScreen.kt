package com.example.autodiagnostic.presentation.ui.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticButton
import com.example.autodiagnostic.presentation.ui.components.DiagnosticDetail
import com.example.autodiagnostic.presentation.ui.components.DiagnosticGlyph
import com.example.autodiagnostic.presentation.ui.components.DiagnosticHero
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScreen
import com.example.autodiagnostic.presentation.ui.components.DiagnosticTitle
import com.example.autodiagnostic.presentation.ui.components.PanelShape
import com.example.autodiagnostic.presentation.ui.components.StatusChip
import com.example.autodiagnostic.presentation.ui.components.diagnosticTime
import com.example.autodiagnostic.presentation.ui.components.sessionStatus
import com.example.autodiagnostic.presentation.ui.home.DashboardGlyph
import com.example.autodiagnostic.presentation.ui.home.DashboardIcon
import com.example.autodiagnostic.presentation.ui.result.DiagnosticIllustration
import com.example.autodiagnostic.presentation.ui.result.diagnosticSymbol
import com.example.autodiagnostic.presentation.viewmodel.SessionsViewModel

private val FaultLabelInk = Color(0xFF8E461B)
private val FaultLabelFill = Color(0xFFFFEDDB)

@Composable
fun SessionsScreen(
    onBack: () -> Unit,
    onCreateSession: () -> Unit,
    onOpenSession: (String) -> Unit,
    viewModel: SessionsViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val carNames = state.cars.associate { it.id to "${it.make} ${it.model}".trim() }
    val colors = MaterialTheme.colorScheme
    var filterId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedId = filterId?.takeIf { it in carNames }
    val visible = state.sessions.filter { selectedId == null || it.carId == selectedId }

    DiagnosticScreen("Сеансы", onBack) {
        LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                DiagnosticHero("История диагностик", "Открой сеанс, чтобы посмотреть запись и результат.", DashboardGlyph.Bars)
            }
            item { DiagnosticButton("Создать сеанс", onCreateSession) }
            if (state.cars.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    DiagnosticTitle("Фильтр по автомобилю")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(selectedId == null, { filterId = null }, label = { Text("Все автомобили") })
                        }
                        items(state.cars, key = { it.id }) { car ->
                            val label = listOfNotNull(carNames[car.id], car.year?.let { "$it г." }).joinToString(" · ")
                            FilterChip(selectedId == car.id, { filterId = car.id }, label = { Text(label) })
                        }
                    }
                }
            }
            when {
                state.isLoading -> item { CircularProgressIndicator() }
                state.error != null -> item { Text(state.error.orEmpty(), color = colors.error) }
                visible.isEmpty() -> item {
                    DiagnosticPanel {
                        DiagnosticDetail(if (selectedId == null) "Сеансов пока нет" else "У этого автомобиля пока нет сеансов")
                    }
                }
                else -> items(visible, key = { it.id }) { session ->
                    val fault = state.latestResults[session.id]?.let { result ->
                        result.takeIf {
                            it.status == "completed" && it.classId != null && it.classId != "healthy" &&
                                !it.className.isNullOrBlank()
                        }
                    }
                    Card(
                        onClick = { onOpenSession(session.id) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = PanelShape,
                        colors = CardDefaults.cardColors(containerColor = Color.White)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (fault == null) {
                                DiagnosticGlyph(DashboardGlyph.Wave)
                            } else {
                                DiagnosticIllustration(diagnosticSymbol(fault.classId), iconSize = 46.dp)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                DiagnosticTitle(carNames[session.carId]?.ifBlank { null } ?: "Автомобиль")
                                DiagnosticDetail(diagnosticTime(session.startedAtUtc))
                                if (fault != null) {
                                    StatusChip(checkNotNull(fault.className), FaultLabelInk, FaultLabelFill)
                                } else {
                                    StatusChip(sessionStatus(session.status), colors.primary, colors.primaryContainer)
                                }
                            }
                            DashboardIcon(DashboardGlyph.Arrow, colors.primary, 20.dp)
                        }
                    }
                }
            }
        }
    }
}
