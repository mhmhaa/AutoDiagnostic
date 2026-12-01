package com.example.autodiagnostic.presentation.ui.create_session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.presentation.state.OperationState
import com.example.autodiagnostic.presentation.viewmodel.CreateSessionViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateSessionScreen(
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
    onOpenCars: () -> Unit,
    viewModel: CreateSessionViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var notes by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Новый сеанс") },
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
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Выберите автомобиль для диагностического сеанса.",
                style = MaterialTheme.typography.bodyLarge
            )

            when {
                uiState.isLoadingCars -> CircularProgressIndicator()
                uiState.cars.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Сначала добавьте автомобиль.")
                    Button(onClick = onOpenCars) {
                        Text("Добавить автомобиль")
                    }
                }
                else -> uiState.cars.forEach { car ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = uiState.selectedCarId == car.id,
                            onClick = { viewModel.selectCar(car.id) }
                        )
                        Text("${car.make} ${car.model}")
                    }
                }
            }

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Заметки") },
                modifier = Modifier.fillMaxWidth()
            )

            when (val operation = uiState.operationState) {
                is OperationState.Error -> Text(
                    text = operation.message,
                    color = MaterialTheme.colorScheme.error
                )
                OperationState.InProgress -> CircularProgressIndicator()
                else -> Unit
            }

            Button(
                onClick = { viewModel.createSession(notes) { onCreated(it) } },
                enabled = uiState.selectedCarId != null &&
                    uiState.operationState != OperationState.InProgress
            ) {
                Text("Создать сеанс")
            }
        }
    }
}
