package com.example.autodiagnostic.data.repository

import androidx.room.withTransaction
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.account.HistorySnapshot
import com.example.autodiagnostic.data.account.car
import com.example.autodiagnostic.data.account.historyRow
import com.example.autodiagnostic.data.account.result
import com.example.autodiagnostic.data.account.session
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import java.time.Instant
import java.time.Year
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlinx.coroutines.flow.Flow

class AutoDiagnosticRepository(
    private val database: AutoDiagnosticDatabase
) {
    private val carDao = database.carDao()
    private val sessionDao = database.diagnosticSessionDao()
    private val resultDao = database.diagnosticResultDao()

    suspend fun addCar(
        make: String,
        model: String,
        year: Int? = null,
        engineType: String? = null,
        engineDisplacementLiters: Double? = null,
        notes: String? = null
    ): String {
        validateCarInput(make, model, year, engineDisplacementLiters)

        val now = nowUtc()
        val car = CarEntity(
            id = newId(),
            make = make.trim(),
            model = model.trim(),
            year = year,
            engineType = engineType.normalizedOrNull(),
            engineDisplacementLiters = engineDisplacementLiters,
            notes = notes.normalizedOrNull(),
            createdAtUtc = now,
            updatedAtUtc = now
        )
        carDao.insert(car)
        return car.id
    }

    suspend fun updateCar(car: CarEntity): Boolean {
        require(car.id.isNotBlank()) { "Car id must not be blank" }
        validateUtcTimestamp(car.createdAtUtc, "createdAtUtc")
        validateCarInput(car.make, car.model, car.year, car.engineDisplacementLiters)

        val updatedCar = car.copy(
            make = car.make.trim(),
            model = car.model.trim(),
            engineType = car.engineType.normalizedOrNull(),
            notes = car.notes.normalizedOrNull(),
            updatedAtUtc = nowUtc()
        )
        return carDao.update(updatedCar) > 0
    }

    suspend fun getCar(id: String): CarEntity? {
        require(id.isNotBlank()) { "Car id must not be blank" }
        return carDao.getById(id)
    }

    suspend fun getCars(): List<CarEntity> = carDao.getAll()

    fun observeCars(): Flow<List<CarEntity>> = carDao.observeAll()

    suspend fun createSession(
        carId: String,
        startedAtUtc: String = nowUtc(),
        endedAtUtc: String? = null,
        durationMs: Long? = null,
        status: String = SESSION_STATUS_CREATED,
        audioFilePath: String? = null,
        accelerometerFilePath: String? = null,
        gyroscopeFilePath: String? = null,
        metadataFilePath: String? = null,
        schemaVersion: String = CURRENT_SESSION_SCHEMA_VERSION,
        pipelineVersion: String? = null,
        notes: String? = null
    ): String {
        require(carId.isNotBlank()) { "Car id must not be blank" }
        require(carDao.getById(carId) != null) { "Car with id $carId does not exist" }
        validateSessionInput(
            startedAtUtc = startedAtUtc,
            endedAtUtc = endedAtUtc,
            durationMs = durationMs,
            status = status,
            audioFilePath = audioFilePath,
            accelerometerFilePath = accelerometerFilePath,
            gyroscopeFilePath = gyroscopeFilePath,
            metadataFilePath = metadataFilePath,
            schemaVersion = schemaVersion,
            pipelineVersion = pipelineVersion
        )

        val session = DiagnosticSessionEntity(
            id = newId(),
            carId = carId,
            startedAtUtc = startedAtUtc,
            endedAtUtc = endedAtUtc,
            durationMs = durationMs,
            status = status,
            audioFilePath = audioFilePath.normalizedOrNull(),
            accelerometerFilePath = accelerometerFilePath.normalizedOrNull(),
            gyroscopeFilePath = gyroscopeFilePath.normalizedOrNull(),
            metadataFilePath = metadataFilePath.normalizedOrNull(),
            schemaVersion = schemaVersion.trim(),
            pipelineVersion = pipelineVersion.normalizedOrNull(),
            notes = notes.normalizedOrNull()
        )
        sessionDao.insert(session)
        return session.id
    }

    suspend fun updateSession(session: DiagnosticSessionEntity): Boolean {
        require(session.id.isNotBlank()) { "Session id must not be blank" }
        require(session.carId.isNotBlank()) { "Car id must not be blank" }
        require(carDao.getById(session.carId) != null) { "Car with id ${session.carId} does not exist" }
        validateSessionInput(
            startedAtUtc = session.startedAtUtc,
            endedAtUtc = session.endedAtUtc,
            durationMs = session.durationMs,
            status = session.status,
            audioFilePath = session.audioFilePath,
            accelerometerFilePath = session.accelerometerFilePath,
            gyroscopeFilePath = session.gyroscopeFilePath,
            metadataFilePath = session.metadataFilePath,
            schemaVersion = session.schemaVersion,
            pipelineVersion = session.pipelineVersion
        )

        val updatedSession = session.copy(
            audioFilePath = session.audioFilePath.normalizedOrNull(),
            accelerometerFilePath = session.accelerometerFilePath.normalizedOrNull(),
            gyroscopeFilePath = session.gyroscopeFilePath.normalizedOrNull(),
            metadataFilePath = session.metadataFilePath.normalizedOrNull(),
            schemaVersion = session.schemaVersion.trim(),
            pipelineVersion = session.pipelineVersion.normalizedOrNull(),
            notes = session.notes.normalizedOrNull()
        )
        return sessionDao.update(updatedSession) > 0
    }

    suspend fun getSession(id: String): DiagnosticSessionEntity? {
        require(id.isNotBlank()) { "Session id must not be blank" }
        return sessionDao.getById(id)
    }

    suspend fun getAllSessions(): List<DiagnosticSessionEntity> = sessionDao.getAll()

    suspend fun getSessionHistoryForCar(carId: String): List<DiagnosticSessionEntity> {
        require(carId.isNotBlank()) { "Car id must not be blank" }
        return sessionDao.getForCar(carId)
    }

    fun observeAllSessions(): Flow<List<DiagnosticSessionEntity>> = sessionDao.observeAll()

    internal suspend fun recoverInterruptedRecordings(): Int =
        sessionDao.markInterruptedRecordings(SESSION_STATUS_RECORDING, SESSION_STATUS_INCOMPLETE)

    internal suspend fun history(appearances: Map<String, VehicleAppearance>): HistorySnapshot? = database.withTransaction {
        historyForSessions(sessionDao.getAll(), appearances)
    }

    internal suspend fun applyHistory(
        before: HistorySnapshot,
        incoming: HistorySnapshot,
        appearances: Map<String, VehicleAppearance>,
        localAudioSources: Map<String, DiagnosticSessionEntity> = emptyMap()
    ): Boolean = database.withTransaction {
        val sessions = sessionDao.getAll()
        if (historyForSessions(sessions, appearances) != before) return@withTransaction false

        val existing = sessions.associateBy { it.id }
        fun <T> changed(old: Map<String, T>, next: Map<String, T>) = next.filter { (id, value) -> old[id] != value }
        carDao.upsertAll(changed(before.cars, incoming.cars).values.map { it.car() })
        val sessionsToSave = changed(before.sessions, incoming.sessions) +
            incoming.sessions.filterKeys { it in localAudioSources && existing[it]?.audioFilePath == null }
        sessionDao.upsertAll(sessionsToSave.map { (id, row) ->
            row.session(existing[id]?.takeIf { it.audioFilePath != null } ?: localAudioSources[id] ?: existing[id])
        })
        resultDao.upsertAll(changed(before.results, incoming.results).values.map { it.result() })
        for (id in before.results.keys - incoming.results.keys) resultDao.deleteById(id)
        for (id in before.sessions.keys - incoming.sessions.keys) sessionDao.deleteById(id)
        for (id in before.cars.keys - incoming.cars.keys) carDao.deleteById(id)
        true
    }

    private suspend fun historyForSessions(
        sessions: List<DiagnosticSessionEntity>,
        appearances: Map<String, VehicleAppearance>
    ): HistorySnapshot? {
        if (sessions.any { it.status == SESSION_STATUS_RECORDING }) return null
        return HistorySnapshot(
            cars = carDao.getAll().associate { it.id to it.historyRow(appearances[it.id]) },
            sessions = sessions.associate { it.id to it.historyRow() },
            results = resultDao.getAll().associate { it.id to it.historyRow() }
        )
    }

    fun observeSessionHistoryForCar(carId: String): Flow<List<DiagnosticSessionEntity>> {
        require(carId.isNotBlank()) { "Car id must not be blank" }
        return sessionDao.observeForCar(carId)
    }

    suspend fun saveDiagnosticResult(
        sessionId: String,
        status: String,
        qualityStatus: String,
        warning: String,
        classId: String? = null,
        className: String? = null,
        confidence: Double? = null,
        reasonCode: String? = null,
        modelId: String? = null,
        modelVersion: String? = null,
        pipelineVersion: String? = null
    ): String {
        require(sessionId.isNotBlank()) { "Session id must not be blank" }
        require(sessionDao.getById(sessionId) != null) { "Diagnostic session with id $sessionId does not exist" }
        validateResultInput(
            status = status,
            classId = classId,
            className = className,
            confidence = confidence,
            qualityStatus = qualityStatus,
            reasonCode = reasonCode,
            modelId = modelId,
            modelVersion = modelVersion,
            pipelineVersion = pipelineVersion,
            warning = warning
        )

        val result = DiagnosticResultEntity(
            id = newId(),
            sessionId = sessionId,
            status = status,
            classId = classId.normalizedOrNull(),
            className = className.normalizedOrNull(),
            confidence = confidence,
            qualityStatus = qualityStatus.trim(),
            reasonCode = reasonCode.normalizedOrNull(),
            modelId = modelId.normalizedOrNull(),
            modelVersion = modelVersion.normalizedOrNull(),
            pipelineVersion = pipelineVersion.normalizedOrNull(),
            createdAtUtc = nowUtc(),
            warning = warning.trim()
        )
        resultDao.insert(result)
        return result.id
    }

    suspend fun getResultsForSession(sessionId: String): List<DiagnosticResultEntity> {
        require(sessionId.isNotBlank()) { "Session id must not be blank" }
        return resultDao.getForSession(sessionId)
    }

    fun observeResultsForSession(sessionId: String): Flow<List<DiagnosticResultEntity>> {
        require(sessionId.isNotBlank()) { "Session id must not be blank" }
        return resultDao.observeForSession(sessionId)
    }

    fun observeLatestResults(): Flow<List<DiagnosticResultEntity>> = resultDao.observeLatestResults()

    suspend fun getResult(id: String): DiagnosticResultEntity? {
        require(id.isNotBlank()) { "Result id must not be blank" }
        return resultDao.getById(id)
    }

    suspend fun deleteResult(id: String): Boolean {
        require(id.isNotBlank()) { "Result id must not be blank" }
        return resultDao.deleteById(id) > 0
    }

    suspend fun deleteCarIfNoSessions(carId: String): Boolean {
        require(carId.isNotBlank()) { "Car id must not be blank" }
        return database.withTransaction {
            if (sessionDao.countForCar(carId) > 0) {
                false
            } else {
                carDao.deleteById(carId) > 0
            }
        }
    }

    suspend fun deleteCarWithHistory(carId: String): Boolean {
        require(carId.isNotBlank()) { "Car id must not be blank" }
        return database.withTransaction {
            val sessionIds = sessionDao.getIdsForCar(carId)
            if (sessionIds.isNotEmpty()) {
                resultDao.deleteForSessions(sessionIds)
                sessionDao.deleteByCarId(carId)
            }
            carDao.deleteById(carId) > 0
        }
    }

    suspend fun deleteSessionIfNoResults(sessionId: String): Boolean {
        require(sessionId.isNotBlank()) { "Session id must not be blank" }
        return database.withTransaction {
            if (resultDao.countForSession(sessionId) > 0) {
                false
            } else {
                sessionDao.deleteById(sessionId) > 0
            }
        }
    }

    suspend fun deleteSessionWithResults(sessionId: String): Boolean {
        require(sessionId.isNotBlank()) { "Session id must not be blank" }
        return database.withTransaction {
            resultDao.deleteForSession(sessionId)
            sessionDao.deleteById(sessionId) > 0
        }
    }

    private fun validateCarInput(
        make: String,
        model: String,
        year: Int?,
        engineDisplacementLiters: Double?
    ) {
        require(make.isNotBlank()) { "Car make must not be blank" }
        require(model.isNotBlank()) { "Car model must not be blank" }
        if (year != null) {
            val maxAllowedYear = Year.now(ZoneOffset.UTC).value + 1
            require(year in MIN_CAR_YEAR..maxAllowedYear) {
                "Car year must be between $MIN_CAR_YEAR and $maxAllowedYear"
            }
        }
        if (engineDisplacementLiters != null) {
            require(
                !engineDisplacementLiters.isNaN() &&
                    !engineDisplacementLiters.isInfinite() &&
                    engineDisplacementLiters > 0.0
            ) { "Engine displacement must be a positive finite value" }
        }
    }

    private fun validateSessionInput(
        startedAtUtc: String,
        endedAtUtc: String?,
        durationMs: Long?,
        status: String,
        audioFilePath: String?,
        accelerometerFilePath: String?,
        gyroscopeFilePath: String?,
        metadataFilePath: String?,
        schemaVersion: String,
        pipelineVersion: String?
    ) {
        val start = validateUtcTimestamp(startedAtUtc, "startedAtUtc")
        if (endedAtUtc != null) {
            val end = validateUtcTimestamp(endedAtUtc, "endedAtUtc")
            require(!end.isBefore(start)) { "endedAtUtc must not be before startedAtUtc" }
        }
        require(durationMs == null || durationMs >= 0L) { "durationMs must not be negative" }
        require(status in SESSION_STATUSES) { "Unsupported session status: $status" }
        require(schemaVersion.isNotBlank()) { "schemaVersion must not be blank" }
        requireOptionalNonBlank(audioFilePath, "audioFilePath")
        requireOptionalNonBlank(accelerometerFilePath, "accelerometerFilePath")
        requireOptionalNonBlank(gyroscopeFilePath, "gyroscopeFilePath")
        requireOptionalNonBlank(metadataFilePath, "metadataFilePath")
        requireOptionalNonBlank(pipelineVersion, "pipelineVersion")
    }

    private fun validateResultInput(
        status: String,
        classId: String?,
        className: String?,
        confidence: Double?,
        qualityStatus: String,
        reasonCode: String?,
        modelId: String?,
        modelVersion: String?,
        pipelineVersion: String?,
        warning: String
    ) {
        require(status in RESULT_STATUSES) { "Unsupported diagnostic result status: $status" }
        if (status == RESULT_STATUS_COMPLETED) {
            require(!classId.isNullOrBlank()) { "Completed result must contain classId" }
            require(!className.isNullOrBlank()) { "Completed result must contain className" }
        } else {
            require(classId == null && className == null) {
                "classId and className must be null unless result status is completed"
            }
        }
        if (confidence != null) {
            require(!confidence.isNaN() && !confidence.isInfinite() && confidence >= 0.0) {
                "confidence must be a finite non-negative value"
            }
        }
        require(qualityStatus.isNotBlank()) { "qualityStatus must not be blank" }
        require(warning.isNotBlank()) { "warning must not be blank" }
        requireOptionalNonBlank(reasonCode, "reasonCode")
        requireOptionalNonBlank(modelId, "modelId")
        requireOptionalNonBlank(modelVersion, "modelVersion")
        requireOptionalNonBlank(pipelineVersion, "pipelineVersion")
    }

    private fun validateUtcTimestamp(value: String, fieldName: String): Instant {
        require(value.isNotBlank()) { "$fieldName must not be blank" }
        return try {
            Instant.parse(value)
        } catch (exception: DateTimeParseException) {
            throw IllegalArgumentException("$fieldName must be an ISO-8601 UTC instant", exception)
        }
    }

    private fun requireOptionalNonBlank(value: String?, fieldName: String) {
        require(value == null || value.isNotBlank()) { "$fieldName must not be blank when present" }
    }

    private fun String?.normalizedOrNull(): String? {
        return this?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun nowUtc(): String = Instant.now().toString()

    private fun newId(): String = UUID.randomUUID().toString()

    companion object {
        const val CURRENT_SESSION_SCHEMA_VERSION = "1.0"

        const val SESSION_STATUS_CREATED = "created"
        const val SESSION_STATUS_RECORDING = "recording"
        const val SESSION_STATUS_RECORDED = "recorded"
        const val SESSION_STATUS_INCOMPLETE = "incomplete"
        const val SESSION_STATUS_QUALITY_FAILED = "quality_failed"
        const val SESSION_STATUS_PROCESSED = "processed"
        const val SESSION_STATUS_DIAGNOSED = "diagnosed"
        const val SESSION_STATUS_FAILED = "failed"

        internal fun canStartRecording(session: DiagnosticSessionEntity): Boolean =
            (session.status == SESSION_STATUS_CREATED || session.status == SESSION_STATUS_FAILED ||
                session.status == SESSION_STATUS_INCOMPLETE) &&
                listOf(session.audioFilePath, session.accelerometerFilePath, session.gyroscopeFilePath,
                    session.metadataFilePath).all { it == null }

        val SESSION_STATUSES = setOf(
            SESSION_STATUS_CREATED,
            SESSION_STATUS_RECORDING,
            SESSION_STATUS_RECORDED,
            SESSION_STATUS_INCOMPLETE,
            SESSION_STATUS_QUALITY_FAILED,
            SESSION_STATUS_PROCESSED,
            SESSION_STATUS_DIAGNOSED,
            SESSION_STATUS_FAILED
        )

        const val RESULT_STATUS_COMPLETED = "completed"
        const val RESULT_STATUS_UNKNOWN = "unknown"
        const val RESULT_STATUS_INSUFFICIENT_DATA = "insufficient_data"
        const val RESULT_STATUS_MODEL_UNAVAILABLE = "model_unavailable"
        const val RESULT_STATUS_PROCESSING_ERROR = "processing_error"

        val RESULT_STATUSES = setOf(
            RESULT_STATUS_COMPLETED,
            RESULT_STATUS_UNKNOWN,
            RESULT_STATUS_INSUFFICIENT_DATA,
            RESULT_STATUS_MODEL_UNAVAILABLE,
            RESULT_STATUS_PROCESSING_ERROR
        )

        private const val MIN_CAR_YEAR = 1886
    }
}
