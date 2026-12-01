package com.example.autodiagnostic

import android.app.Application
import com.example.autodiagnostic.data.DatabaseProvider
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.ports.SignalCapture
import com.example.autodiagnostic.sensors.AndroidSignalCapture

class AutoDiagnosticApplication : Application() {
    val repository: AutoDiagnosticRepository by lazy {
        DatabaseProvider.repository(this)
    }

    val signalCapture: SignalCapture by lazy {
        AndroidSignalCapture(this, repository)
    }
}
