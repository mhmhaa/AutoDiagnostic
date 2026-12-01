package com.example.autodiagnostic.presentation.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenCars: () -> Unit,
    onOpenSessions: () -> Unit,
    onCreateSession: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("AutoDiagnostic") })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Локальная диагностика автомобиля по акустическим и инерциальным сигналам смартфона.",
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = "Запись сигналов, обработка и нейросетевая модель будут подключены на следующих этапах.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onCreateSession) {
                Text("Создать сеанс")
            }
            OutlinedButton(onClick = onOpenSessions) {
                Text("Сохранённые сеансы")
            }
            OutlinedButton(onClick = onOpenCars) {
                Text("Автомобили")
            }
        }
    }
}
