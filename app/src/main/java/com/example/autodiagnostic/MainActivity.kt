package com.example.autodiagnostic

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.autodiagnostic.presentation.navigation.AppNavHost
import com.example.autodiagnostic.presentation.ui.theme.AutoDiagnosticTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AutoDiagnosticTheme {
                AppNavHost()
            }
        }
    }
}
