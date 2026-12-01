package com.example.autodiagnostic

import android.app.Application
import com.example.autodiagnostic.data.DatabaseProvider
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository

class AutoDiagnosticApplication : Application() {
    val repository: AutoDiagnosticRepository by lazy {
        DatabaseProvider.repository(this)
    }
}
