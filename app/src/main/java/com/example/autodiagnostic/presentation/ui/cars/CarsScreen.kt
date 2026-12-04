package com.example.autodiagnostic.presentation.ui.cars

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.VehicleBody
import com.example.autodiagnostic.data.VehiclePaint
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.presentation.state.OperationState
import com.example.autodiagnostic.presentation.ui.components.DiagnosticButton
import com.example.autodiagnostic.presentation.ui.components.DiagnosticDetail
import com.example.autodiagnostic.presentation.ui.components.DiagnosticPanel
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScreen
import com.example.autodiagnostic.presentation.ui.components.DiagnosticScroll
import com.example.autodiagnostic.presentation.ui.components.DiagnosticTitle
import com.example.autodiagnostic.presentation.ui.components.FieldShape
import com.example.autodiagnostic.presentation.ui.components.PanelShape
import com.example.autodiagnostic.presentation.ui.home.DashboardGlyph
import com.example.autodiagnostic.presentation.ui.home.DashboardIcon
import com.example.autodiagnostic.presentation.viewmodel.CarDraft
import com.example.autodiagnostic.presentation.viewmodel.CarsViewModel

private val ArtBackdrop = Brush.verticalGradient(listOf(Color(0xFFE2EDFE), Color(0xFFF4F8FF)))

@Composable
internal fun CarsScreen(
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpenCar: (String) -> Unit,
    viewModel: CarsViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    DiagnosticScreen("Мой гараж", onBack) {
        LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                state.isLoading -> item { CircularProgressIndicator() }
                state.cars.isEmpty() -> item {
                    Card(onClick = onAdd, shape = PanelShape,
                        colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AddVehicleEmblem(Modifier.height(94.dp))
                            DiagnosticTitle("Добавить автомобиль")
                            DiagnosticDetail("Добавь машину, чтобы начать диагностику.")
                        }
                    }
                }
                else -> {
                    items(state.cars, key = { it.id }) { car ->
                        GarageCard(car, state.appearances[car.id] ?: VehicleAppearance()) { onOpenCar(car.id) }
                    }
                    item { DiagnosticButton("Добавить автомобиль", onAdd) }
                }
            }
        }
    }
}

@Composable
private fun GarageCard(car: CarEntity, appearance: VehicleAppearance, onOpen: () -> Unit) {
    Card(onClick = onOpen, shape = PanelShape, colors = CardDefaults.cardColors(containerColor = Color.White)) {
        VehicleIllustration(appearance, Modifier.fillMaxWidth().height(137.dp).background(ArtBackdrop))
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DiagnosticTitle("${car.make} ${car.model}")
                DiagnosticDetail(listOfNotNull(appearance.body?.label, car.year?.let { "$it г." }, appearance.paint.label)
                    .joinToString(" · "))
                val engine = listOfNotNull(car.engineType, car.engineDisplacementLiters?.let { "$it л" })
                if (engine.isNotEmpty()) DiagnosticDetail(engine.joinToString(" · "))
                car.notes?.let {
                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            DashboardIcon(DashboardGlyph.Arrow, MaterialTheme.colorScheme.primary, 21.dp)
        }
    }
}

@Composable
internal fun CarEditorScreen(carId: String?, onBack: () -> Unit, viewModel: CarsViewModel = viewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val operation by viewModel.editorOperation.collectAsStateWithLifecycle()
    DiagnosticScreen(if (carId == null) "Новый автомобиль" else "Автомобиль", onBack) {
        DiagnosticScroll {
            val car = state.cars.firstOrNull { it.id == carId }
            when {
                carId != null && state.isLoading -> CircularProgressIndicator()
                carId != null && car == null -> DiagnosticDetail("Автомобиль не найден.")
                else -> CarForm(car, state.appearances[carId] ?: VehicleAppearance(), operation) { draft ->
                    viewModel.saveCar(car, draft, onBack)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CarForm(
    car: CarEntity?,
    initial: VehicleAppearance,
    operation: OperationState,
    onSave: (CarDraft) -> Unit
) {
    var make by rememberSaveable(car?.id) { mutableStateOf(car?.make.orEmpty()) }
    var model by rememberSaveable(car?.id) { mutableStateOf(car?.model.orEmpty()) }
    var year by rememberSaveable(car?.id) { mutableStateOf(car?.year?.toString().orEmpty()) }
    var engine by rememberSaveable(car?.id) { mutableStateOf(car?.engineType.orEmpty()) }
    var displacement by rememberSaveable(car?.id) { mutableStateOf(car?.engineDisplacementLiters?.toString().orEmpty()) }
    var notes by rememberSaveable(car?.id) { mutableStateOf(car?.notes.orEmpty()) }
    var body by rememberSaveable(car?.id) { mutableStateOf(initial.body) }
    var paint by rememberSaveable(car?.id) { mutableStateOf(initial.paint) }

    DiagnosticPanel {
        DiagnosticTitle("Внешний вид")
        VehicleIllustration(VehicleAppearance(body, paint),
            Modifier.fillMaxWidth().height(135.dp).clip(FieldShape).background(ArtBackdrop))
        DiagnosticTitle("Тип кузова")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            FilterChip(body == null, { body = null }, label = { Text("Не указан") })
            for (type in VehicleBody.entries) {
                FilterChip(body == type, { body = type }, label = { Text(type.label) })
            }
        }
        DiagnosticTitle("Цвет кузова · ${paint.label.lowercase()}")
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (item in VehiclePaint.entries) {
                Box(Modifier.size(44.dp).clip(CircleShape)
                    .selectable(paint == item, role = Role.RadioButton, onClick = { paint = item })
                    .semantics { contentDescription = item.label }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(35.dp).background(Color(item.rgb), CircleShape),
                        contentAlignment = Alignment.Center) {
                        if (paint == item) DashboardIcon(DashboardGlyph.Check, Color(0xFF0D213F), 22.dp)
                    }
                }
            }
        }
    }
    DiagnosticPanel {
        DiagnosticTitle("Данные автомобиля")
        CarField("Марка", make, { make = it })
        CarField("Модель", model, { model = it })
        CarField("Год выпуска", year, { year = it.filter(Char::isDigit).take(4) }, KeyboardType.Number)
        CarField("Тип двигателя", engine, { engine = it })
        CarField("Объём двигателя, л", displacement, { displacement = it }, KeyboardType.Decimal)
        OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(),
            label = { Text("Заметки") }, minLines = 2, shape = FieldShape)
    }
    when (operation) {
        is OperationState.Error -> Text(operation.message, color = MaterialTheme.colorScheme.error)
        OperationState.InProgress -> CircularProgressIndicator()
        else -> Unit
    }
    DiagnosticButton(
        if (car == null) "Добавить" else "Сохранить",
        onClick = { onSave(CarDraft(make, model, year, engine, displacement, notes, VehicleAppearance(body, paint))) },
        enabled = make.isNotBlank() && model.isNotBlank() && operation != OperationState.InProgress
    )
}

@Composable
private fun CarField(label: String, value: String, onChange: (String) -> Unit, keyboard: KeyboardType = KeyboardType.Text) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true, shape = FieldShape,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard))
}
