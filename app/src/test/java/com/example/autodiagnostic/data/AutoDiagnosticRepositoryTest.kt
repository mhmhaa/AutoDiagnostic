package com.example.autodiagnostic.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoDiagnosticRepositoryTest {
    private lateinit var database: AutoDiagnosticDatabase
    private lateinit var repository: AutoDiagnosticRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AutoDiagnosticDatabase::class.java
        ).allowMainThreadQueries().build()
        repository = AutoDiagnosticRepository(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun interruptedRecordingRecoveryPreservesStoredPaths() = runTest {
        val carId = addTestCar()
        val unfinished = repository.createSession(
            carId = carId,
            status = AutoDiagnosticRepository.SESSION_STATUS_RECORDING,
            audioFilePath = "sessions/unfinished/audio/original_audio.wav"
        )
        val recorded = repository.createSession(carId = carId, status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED)

        assertEquals(1, repository.recoverInterruptedRecordings())
        val recovered = checkNotNull(repository.getSession(unfinished))
        assertEquals(AutoDiagnosticRepository.SESSION_STATUS_INCOMPLETE, recovered.status)
        assertEquals("sessions/unfinished/audio/original_audio.wav", recovered.audioFilePath)
        assertNull(recovered.endedAtUtc)
        assertFalse(AutoDiagnosticRepository.canStartRecording(recovered))
        assertEquals(AutoDiagnosticRepository.SESSION_STATUS_RECORDED, repository.getSession(recorded)?.status)
        assertEquals(0, repository.recoverInterruptedRecordings())
    }

    @Test
    fun addAndGetCar() = runTest {
        val carId = addTestCar()

        val car = repository.getCar(carId)

        assertNotNull(car)
        assertEquals(carId, car!!.id)
        assertEquals("Toyota", car.make)
        assertEquals("Corolla", car.model)
        assertEquals(2015, car.year)
        assertEquals("petrol", car.engineType)
        assertEquals(1.6, car.engineDisplacementLiters!!, 0.0001)
        assertTrue(car.createdAtUtc.isNotBlank())
        assertTrue(car.updatedAtUtc.isNotBlank())
    }

    @Test
    fun updateCar() = runTest {
        val carId = addTestCar()
        val existing = repository.getCar(carId)!!

        val updated = existing.copy(
            make = "Honda",
            model = "Civic",
            year = 2020,
            engineType = "hybrid",
            engineDisplacementLiters = 2.0,
            notes = "Updated notes"
        )

        assertTrue(repository.updateCar(updated))

        val loaded = repository.getCar(carId)!!
        assertEquals("Honda", loaded.make)
        assertEquals("Civic", loaded.model)
        assertEquals(2020, loaded.year)
        assertEquals("hybrid", loaded.engineType)
        assertEquals(2.0, loaded.engineDisplacementLiters!!, 0.0001)
        assertEquals("Updated notes", loaded.notes)
        assertEquals(existing.createdAtUtc, loaded.createdAtUtc)
    }

    @Test
    fun createSessionLinkedToCar() = runTest {
        val carId = addTestCar()

        val sessionId = addTestSession(carId)
        val session = repository.getSession(sessionId)

        assertNotNull(session)
        assertEquals(sessionId, session!!.id)
        assertEquals(carId, session.carId)
        assertEquals(AutoDiagnosticRepository.SESSION_STATUS_RECORDED, session.status)
        assertEquals("sessions/session-a/audio.wav", session.audioFilePath)
        assertEquals("sessions/session-a/accelerometer.csv", session.accelerometerFilePath)
        assertEquals("1.0", session.schemaVersion)
    }

    @Test
    fun saveAndGetDiagnosticResult() = runTest {
        val carId = addTestCar()
        val sessionId = addTestSession(carId)

        val resultId = repository.saveDiagnosticResult(
            sessionId = sessionId,
            status = AutoDiagnosticRepository.RESULT_STATUS_COMPLETED,
            qualityStatus = "pass",
            warning = WARNING,
            classId = "engine_misfire",
            className = "Engine misfire",
            confidence = 0.87,
            modelId = "baseline-model",
            modelVersion = "0.1.0",
            pipelineVersion = "pipeline-1.0"
        )

        val results = repository.getResultsForSession(sessionId)

        assertEquals(1, results.size)
        assertEquals(resultId, results[0].id)
        assertEquals(sessionId, results[0].sessionId)
        assertEquals("completed", results[0].status)
        assertEquals("engine_misfire", results[0].classId)
        assertEquals("Engine misfire", results[0].className)
        assertEquals(0.87, results[0].confidence!!, 0.0001)
        assertEquals("pass", results[0].qualityStatus)
        assertEquals("baseline-model", results[0].modelId)
        assertEquals("0.1.0", results[0].modelVersion)
        assertEquals("pipeline-1.0", results[0].pipelineVersion)
        assertEquals(WARNING, results[0].warning)
    }

    @Test
    fun getSessionHistoryForCar() = runTest {
        val carId = addTestCar()
        val firstSessionId = repository.createSession(
            carId = carId,
            startedAtUtc = "2026-01-01T10:00:00Z",
            status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED
        )
        val secondSessionId = repository.createSession(
            carId = carId,
            startedAtUtc = "2026-01-02T10:00:00Z",
            status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED
        )

        val history = repository.getSessionHistoryForCar(carId)
        val flowHistory = repository.observeSessionHistoryForCar(carId).first()

        assertEquals(listOf(secondSessionId, firstSessionId), history.map { it.id })
        assertEquals(history.map { it.id }, flowHistory.map { it.id })
    }

    @Test
    fun missingRecordsAreHandled() = runTest {
        assertNull(repository.getCar("missing-car"))
        assertNull(repository.getSession("missing-session"))
        assertTrue(repository.getSessionHistoryForCar("missing-car").isEmpty())
        assertTrue(repository.getResultsForSession("missing-session").isEmpty())

        expectIllegalArgument {
            repository.createSession(carId = "missing-car")
        }
        expectIllegalArgument {
            repository.saveDiagnosticResult(
                sessionId = "missing-session",
                status = AutoDiagnosticRepository.RESULT_STATUS_UNKNOWN,
                qualityStatus = "pass",
                warning = WARNING
            )
        }
    }

    @Test
    fun invalidInputIsRejected() = runTest {
        expectIllegalArgument {
            repository.addCar(make = " ", model = "Corolla")
        }
        expectIllegalArgument {
            repository.addCar(make = "Toyota", model = "Corolla", year = 1800)
        }

        val carId = addTestCar()
        expectIllegalArgument {
            repository.createSession(carId = carId, status = "not-a-real-status")
        }

        val sessionId = addTestSession(carId)
        expectIllegalArgument {
            repository.saveDiagnosticResult(
                sessionId = sessionId,
                status = AutoDiagnosticRepository.RESULT_STATUS_COMPLETED,
                qualityStatus = "pass",
                warning = WARNING,
                confidence = Double.NaN
            )
        }
        expectIllegalArgument {
            repository.saveDiagnosticResult(
                sessionId = sessionId,
                status = AutoDiagnosticRepository.RESULT_STATUS_UNKNOWN,
                qualityStatus = "pass",
                warning = WARNING,
                classId = "unexpected-class"
            )
        }
    }

    @Test
    fun getAndDeleteResultById() = runTest {
        val carId = addTestCar()
        val sessionId = addTestSession(carId)
        val resultId = repository.saveDiagnosticResult(
            sessionId = sessionId,
            status = AutoDiagnosticRepository.RESULT_STATUS_COMPLETED,
            qualityStatus = "pass",
            warning = WARNING,
            classId = "healthy",
            className = "Healthy",
            confidence = 0.95
        )

        assertNotNull(repository.getResult(resultId))
        assertTrue(repository.deleteResult(resultId))
        assertNull(repository.getResult(resultId))
    }

    @Test
    fun applicationProvidesRepository() = runTest {
        val application = ApplicationProvider.getApplicationContext<AutoDiagnosticApplication>()

        assertNotNull(application.repository)
    }

    @Test
    fun deleteBehaviourProtectsLinkedEntities() = runTest {
        val carId = addTestCar()
        val sessionId = addTestSession(carId)
        repository.saveDiagnosticResult(
            sessionId = sessionId,
            status = AutoDiagnosticRepository.RESULT_STATUS_COMPLETED,
            qualityStatus = "pass",
            warning = WARNING,
            classId = "healthy",
            className = "Healthy",
            confidence = 0.95
        )

        assertFalse(repository.deleteCarIfNoSessions(carId))
        assertFalse(repository.deleteSessionIfNoResults(sessionId))

        assertTrue(repository.deleteSessionWithResults(sessionId))
        assertNull(repository.getSession(sessionId))
        assertTrue(repository.getResultsForSession(sessionId).isEmpty())

        assertTrue(repository.deleteCarIfNoSessions(carId))
        assertNull(repository.getCar(carId))
    }

    @Test
    fun explicitCascadeDeleteRemovesCarHistoryRowsOnly() = runTest {
        val carId = addTestCar()
        val sessionId = addTestSession(carId)
        repository.saveDiagnosticResult(
            sessionId = sessionId,
            status = AutoDiagnosticRepository.RESULT_STATUS_COMPLETED,
            qualityStatus = "pass",
            warning = WARNING,
            classId = "healthy",
            className = "Healthy",
            confidence = 0.95
        )

        assertTrue(repository.deleteCarWithHistory(carId))

        assertNull(repository.getCar(carId))
        assertNull(repository.getSession(sessionId))
        assertTrue(repository.getResultsForSession(sessionId).isEmpty())
    }

    private suspend fun addTestCar(): String {
        return repository.addCar(
            make = "Toyota",
            model = "Corolla",
            year = 2015,
            engineType = "petrol",
            engineDisplacementLiters = 1.6,
            notes = "Test car"
        )
    }

    private suspend fun addTestSession(carId: String): String {
        return repository.createSession(
            carId = carId,
            startedAtUtc = "2026-01-01T10:00:00Z",
            endedAtUtc = "2026-01-01T10:01:00Z",
            durationMs = 60_000,
            status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED,
            audioFilePath = "sessions/session-a/audio.wav",
            accelerometerFilePath = "sessions/session-a/accelerometer.csv",
            metadataFilePath = "sessions/session-a/session_metadata.json",
            schemaVersion = AutoDiagnosticRepository.CURRENT_SESSION_SCHEMA_VERSION
        )
    }

    private suspend fun expectIllegalArgument(block: suspend () -> Any?) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // Expected validation failure.
        }
    }

    private companion object {
        const val WARNING = "Probabilistic result; not a guaranteed technical diagnosis."
    }
}
