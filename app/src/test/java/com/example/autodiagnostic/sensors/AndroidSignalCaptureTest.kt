package com.example.autodiagnostic.sensors

import android.Manifest
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.OperationResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AndroidSignalCaptureTest {
    @Test
    fun missingAccelerometerLeavesTheSessionIntact() = runTest {
        val application = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val sensors = checkNotNull(application.getSystemService(SensorManager::class.java))
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { shadowOf(sensors).removeSensor(it) }
        val db = Room.inMemoryDatabaseBuilder(application, AutoDiagnosticDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repository = AutoDiagnosticRepository(db)
            val carId = repository.addCar("Toyota", "RAV4")
            val id = repository.createSession(carId)
            val result = AndroidSignalCapture(application, repository).start(id)
            assertEquals("SENSOR_UNAVAILABLE", (result as OperationResult.Failure).reasonCode)
            assertEquals(AutoDiagnosticRepository.SESSION_STATUS_CREATED, repository.getSession(id)?.status)
            assertFalse(File(application.filesDir, "sessions/$id").exists())
        } finally {
            db.close()
        }
    }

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
