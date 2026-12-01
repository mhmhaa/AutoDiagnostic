package com.example.autodiagnostic.sensors

import android.Manifest
import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.OperationResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidSignalCaptureTest {
    @Test
    fun startWithoutMicrophonePermissionReturnsPermissionDenied() = runTest {
        val application = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val database = Room.inMemoryDatabaseBuilder(
            application,
            AutoDiagnosticDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repository = AutoDiagnosticRepository(database)
            val carId = repository.addCar(make = "Toyota", model = "RAV4")
            val sessionId = repository.createSession(
                carId = carId,
                status = AutoDiagnosticRepository.SESSION_STATUS_CREATED
            )
            val capture = AndroidSignalCapture(application, repository)

            val result = capture.start(sessionId)

            val failure = result as? OperationResult.Failure
            assertNotNull(failure)
            assertEquals("MICROPHONE_PERMISSION_DENIED", failure!!.reasonCode)
        } finally {
            database.close()
        }
    }
}
