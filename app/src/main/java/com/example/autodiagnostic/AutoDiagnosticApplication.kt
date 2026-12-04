package com.example.autodiagnostic

import android.app.Application
import com.example.autodiagnostic.data.DatabaseProvider
import com.example.autodiagnostic.data.VehicleAppearanceStore
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.ports.SignalCapture
import com.example.autodiagnostic.ml.AnalyzeAcousticSession
import com.example.autodiagnostic.ml.LiteRtAcousticModel
import com.example.autodiagnostic.sensors.AndroidSignalCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async

class AutoDiagnosticApplication : Application() {
    internal val vehicleAppearance by lazy { VehicleAppearanceStore(this) }

    val repository: AutoDiagnosticRepository by lazy {
        DatabaseProvider.repository(this)
    }

    val signalCapture: SignalCapture by lazy {
        AndroidSignalCapture(this, repository)
    }
    internal val analyzeAcousticSession by lazy {
        AnalyzeAcousticSession(repository, LiteRtAcousticModel(assets), filesDir)
    }
    private val recordingRecovery by lazy {
        CoroutineScope(Dispatchers.IO).async(start = CoroutineStart.LAZY) {
            repository.recoverInterruptedRecordings()
        }
    }

    override fun onCreate() {
        super.onCreate()
        recordingRecovery.start()
    }

    internal suspend fun awaitRecordingRecovery() {
        recordingRecovery.await()
    }
}
