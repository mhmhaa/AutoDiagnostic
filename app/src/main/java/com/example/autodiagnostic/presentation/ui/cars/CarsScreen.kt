package com.example.autodiagnostic.presentation.ui.cars

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.presentation.state.OperationState
import com.example.autodiagnostic.presentation.viewmodel.CarsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CarsScreen(
    onBack: () -> Unit,
    viewModel: CarsViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var make by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Автомобили") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = make,
                onValueChange = { make = it },
                label = { Text("Марка") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Модель") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = year,
                onValueChange = { year = it.filter(Char::isDigit) },
                label = { Text("Год выпуска") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (val operation = uiState.operationState) {
                    is OperationState.Error -> Text(
                        text = operation.message,
                        color = MaterialTheme.colorScheme.error
                    )
                    is OperationState.Success -> Text(
                        text = operation.message,
                        color = MaterialTheme.colorScheme.primary
                    )
                    OperationState.InProgress -> CircularProgressIndicator()
                    OperationState.Idle -> Unit
                }
                Button(
                    onClick = {
                        viewModel.addCar(
                            make = make.trim(),
                            model = model.trim(),
                            year = year.trim().toIntOrNull()
                        )
                    },
                    enabled = make.isNotBlank() && model.isNotBlank() &&
                        uiState.operationState != OperationState.InProgress
                ) {
                    Text("Добавить")
                }
            }

            Text(
                text = "Сохранённые автомобили",
                style = MaterialTheme.typography.titleMedium
            )

            if (uiState.isLoading) {
                CircularProgressIndicator()
            } else if (uiState.cars.isEmpty()) {
                Text("Автомобилей пока нет")
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.cars, key = { it.id }) { car ->
                        CarItem(car = car)
                    }
                }
            }
        }
    }
}

@Composable
private fun CarItem(car: CarEntity) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("${car.make} ${car.model}", style = MaterialTheme.typography.titleSmall)
            Text(
                text = car.year?.toString() ?: "Год не указан",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
