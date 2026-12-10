package com.example.autodiagnostic.sensors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.OperationResult
import com.example.autodiagnostic.domain.ports.SignalCapture
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Android implementation of [SignalCapture].
 *
 * It coordinates [InertialSensorRecorder] and [AudioRecorder], stores raw
 * files under `filesDir/sessions/<sessionId>` and updates the Room session
 * metadata through [AutoDiagnosticRepository].
 */
class AndroidSignalCapture(
    context: Context,
    private val repository: AutoDiagnosticRepository
) : SignalCapture {
    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)

    private val lock = Any()
    private val operationMutex = Mutex()
    private val importer = ImportSessionAudio(appContext, repository)

    internal suspend fun importAudio(sessionId: String, uri: Uri): OperationResult<Unit> =
        withContext(Dispatchers.IO) { operationMutex.withLock { importer.run(sessionId, uri) } }

    @Volatile
    private var activeSessionId: String? = null

    @Volatile
    private var audioRecorder: AudioRecorder? = null

    @Volatile
    private var inertialRecorder: InertialSensorRecorder? = null

    @Volatile
    private var sessionStartUtc: String? = null

    @Volatile
    private var sessionStartElapsedMs: Long = 0L

    @Volatile
    private var sessionStartElapsedRealtimeNanos: Long = 0L

    override suspend fun start(sessionId: String): OperationResult<Unit> {
        return withContext(Dispatchers.IO) { operationMutex.withLock { startInternal(sessionId) } }
    }

    override suspend fun stop(sessionId: String): OperationResult<Unit> {
        return withContext(Dispatchers.IO) { operationMutex.withLock { stopInternal(sessionId) } }
    }

    private suspend fun startInternal(sessionId: String): OperationResult<Unit> {
        if (sessionId.isBlank()) {
            return failure(REASON_SESSION_NOT_FOUND, "Session id must not be blank")
        }
        if (activeSessionId != null) {
            return failure(REASON_RECORDING_IN_PROGRESS, "Another recording is already active")
        }

        val session = try {
            repository.getSession(sessionId)
        } catch (exception: Exception) {
            return failure(REASON_RECORDING_FAILED, "Failed to load session: ${exception.message}")
        } ?: return failure(REASON_SESSION_NOT_FOUND, "Diagnostic session not found")

        if (session.status == AutoDiagnosticRepository.SESSION_STATUS_RECORDING) {
            return failure(REASON_RECORDING_IN_PROGRESS, "Session is already recording")
        }
        if (!AutoDiagnosticRepository.canStartRecording(session)) {
            return failure(
                REASON_RECORDING_FAILED,
                "Для новой записи создай другой сеанс."
            )
        }

        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return failure(REASON_MICROPHONE_PERMISSION_DENIED, "Microphone permission is not granted")
        }

        val manager = sensorManager
            ?: return failure(REASON_SENSOR_UNAVAILABLE, "SensorManager is unavailable")
        val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return failure(REASON_SENSOR_UNAVAILABLE, "Accelerometer is not available")
        val gyroscope = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        val sessionsRoot = File(appContext.filesDir, "sessions")
        val sessionDirectory = File(sessionsRoot, session.id)
        if (sessionDirectory.exists()) {
            return failure(REASON_RECORDING_FAILED, "В папке сеанса уже есть данные. Создай новый сеанс.")
        }

        val paths = try {
            SessionCapturePathsFactory.create(appContext, session.id)
        } catch (exception: Exception) {
            return failure(REASON_RECORDING_FAILED, "Failed to prepare session storage: ${exception.message}")
        }

        val inertial = InertialSensorRecorder(
            sensorManager = manager,
            accelerometer = accelerometer,
            gyroscope = gyroscope,
            accelerometerFile = paths.accelerometerFile,
            gyroscopeFile = paths.gyroscopeFile
        )
        val startedAtUtc = Instant.now().toString()
        val startedElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        val startedElapsedMs = startedElapsedRealtimeNanos / NANOS_PER_MILLI
        val inertialStart = inertial.start()
        if (inertialStart is OperationResult.Failure) {
            paths.sessionDirectory.deleteRecursively()
            return failure(inertialStart.reasonCode, inertialStart.message)
        }

        val audio = AudioRecorder(appContext, paths.audioFile)
        val audioStart = audio.start()
        if (audioStart is OperationResult.Failure) {
            inertial.stop()
            paths.sessionDirectory.deleteRecursively()
            return failure(audioStart.reasonCode, audioStart.message)
        }

        try {
            repository.updateSession(
                session.copy(
                    status = AutoDiagnosticRepository.SESSION_STATUS_RECORDING,
                    startedAtUtc = startedAtUtc,
                    endedAtUtc = null,
                    durationMs = null,
                    audioFilePath = paths.audioPath,
                    accelerometerFilePath = paths.accelerometerPath,
                    gyroscopeFilePath = gyroscope?.let { paths.gyroscopePath },
                    metadataFilePath = null,
                    notes = session.notes
                )
            )
        } catch (exception: Exception) {
            audio.stop()
            inertial.stop()
            paths.sessionDirectory.deleteRecursively()
            return failure(REASON_RECORDING_FAILED, "Failed to update session state: ${exception.message}")
        }

        synchronized(lock) {
            activeSessionId = session.id
            audioRecorder = audio
            inertialRecorder = inertial
            sessionStartUtc = startedAtUtc
            sessionStartElapsedMs = startedElapsedMs
            sessionStartElapsedRealtimeNanos = startedElapsedRealtimeNanos
        }
        return OperationResult.Success(Unit)
    }

    private suspend fun stopInternal(sessionId: String): OperationResult<Unit> {
        if (sessionId.isBlank()) {
            return failure(REASON_SESSION_NOT_FOUND, "Session id must not be blank")
        }

        val active = synchronized(lock) {
            if (activeSessionId != sessionId) {
                null
            } else {
                val capture = ActiveCapture(
                    sessionId = sessionId,
                    audio = audioRecorder,
                    inertial = inertialRecorder,
                    startedAtUtc = sessionStartUtc,
                    startedElapsedMs = sessionStartElapsedMs,
                    startedElapsedRealtimeNanos = sessionStartElapsedRealtimeNanos
                )
                activeSessionId = null
                audioRecorder = null
                inertialRecorder = null
                sessionStartUtc = null
                sessionStartElapsedMs = 0L
                sessionStartElapsedRealtimeNanos = 0L
                capture
            }
        } ?: return failure(REASON_RECORDING_INTERRUPTED, "No active recording for this session")

        val audioResult = active.audio?.stop()?.valueOrNull()
        val inertialResult = active.inertial?.stop()?.valueOrNull()

        val endedAt = Instant.now()
        val endedAtUtc = maxOf(endedAt, active.startedAtUtc?.let(Instant::parse) ?: endedAt).toString()
        val durationMs = if (active.startedElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - active.startedElapsedMs).coerceAtLeast(0L)
        } else {
            null
        }

        var sessionForFailure: DiagnosticSessionEntity? = null
        try {
            val session = repository.getSession(sessionId)
                ?: return failure(REASON_SESSION_NOT_FOUND, "Diagnostic session not found")
            sessionForFailure = session

            val paths = SessionCapturePathsFactory.create(appContext, sessionId)
            val warnings = mutableListOf<String>()
            warnings.addAll(inertialResult?.warnings.orEmpty())

            val audioMeta = buildAudioMetadata(paths, audioResult, warnings)
            val accelMeta = buildAccelerometerMetadata(paths, inertialResult, warnings)
            val gyroMeta = buildGyroscopeMetadata(paths, inertialResult, warnings)

            if (inertialResult?.accelerometerInvalidEventCount?.let { it > 0 } == true) {
                warnings.add(WARNING_SENSOR_EVENTS_INVALID)
            }
            if (inertialResult?.gyroscopeInvalidEventCount?.let { it > 0 } == true) {
                warnings.add(WARNING_SENSOR_EVENTS_INVALID)
            }

            val synchronization = SynchronizationMetadata(
                timeBase = TIME_BASE_ELAPSED_REALTIME_NANOS,
                sessionStartElapsedRealtimeNanos = active.startedElapsedRealtimeNanos.takeIf { it > 0L },
                audioStartElapsedRealtimeNanos = audioResult?.startElapsedRealtimeNanos,
                accelerometerStartElapsedRealtimeNanos = inertialResult?.startElapsedRealtimeNanos,
                gyroscopeStartElapsedRealtimeNanos = inertialResult
                    ?.takeIf { it.gyroscopeSensorPresent }
                    ?.startElapsedRealtimeNanos,
                audioSampleRateHz = audioResult?.sampleRateHz,
                alignmentStatus = ALIGNMENT_STATUS_ANCHORS_ONLY,
                notes = SYNCHRONIZATION_NOTES
            )

            val recordingStatus = resolveRecordingStatus(audioMeta, accelMeta)
            val metadata = SessionMetadata(
                schemaVersion = AutoDiagnosticRepository.CURRENT_SESSION_SCHEMA_VERSION,
                sessionId = sessionId,
                createdAtUtc = active.startedAtUtc ?: session.startedAtUtc,
                recordingStatus = recordingStatus,
                audio = audioMeta,
                accelerometer = accelMeta,
                gyroscope = gyroMeta,
                device = DeviceSessionMetadata(
                    manufacturer = Build.MANUFACTURER,
                    model = Build.MODEL,
                    androidSdkInt = Build.VERSION.SDK_INT,
                    androidRelease = Build.VERSION.RELEASE
                ),
                synchronization = synchronization,
                notes = session.notes,
                warnings = warnings.distinct()
            )

            val metadataWriteFailed = try {
                SessionMetadataJson.write(paths.metadataFile, metadata)
                false
            } catch (exception: Exception) {
                true
            }

            val dbStatus = when {
                metadataWriteFailed -> AutoDiagnosticRepository.SESSION_STATUS_INCOMPLETE
                recordingStatus == RECORDING_STATUS_COMPLETED -> AutoDiagnosticRepository.SESSION_STATUS_RECORDED
                recordingStatus == RECORDING_STATUS_INCOMPLETE -> AutoDiagnosticRepository.SESSION_STATUS_INCOMPLETE
                else -> AutoDiagnosticRepository.SESSION_STATUS_FAILED
            }

            repository.updateSession(
                session.copy(
                    status = dbStatus,
                    endedAtUtc = endedAtUtc,
                    durationMs = durationMs,
                    audioFilePath = audioMeta?.let { paths.audioPath },
                    accelerometerFilePath = accelMeta?.let { paths.accelerometerPath },
                    gyroscopeFilePath = gyroMeta?.let { paths.gyroscopePath },
                    metadataFilePath = if (metadataWriteFailed) null else paths.metadataPath,
                    notes = session.notes
                )
            )
            return OperationResult.Success(Unit)
        } catch (exception: Exception) {
            val failedSession = sessionForFailure
            if (failedSession != null) {
                try {
                    repository.updateSession(
                        failedSession.copy(
                            status = AutoDiagnosticRepository.SESSION_STATUS_FAILED,
                            endedAtUtc = endedAtUtc,
                            durationMs = durationMs,
                            metadataFilePath = null,
                            notes = failedSession.notes
                        )
                    )
                } catch (_: Exception) {
                }
            }
            return failure(REASON_RECORDING_FAILED, "Failed to finalize recording: ${exception.message}")
        }
    }

    private fun buildAudioMetadata(
        paths: SessionCapturePaths,
        audioResult: AudioCaptureResult?,
        warnings: MutableList<String>
    ): AudioSessionMetadata? {
        if (audioResult == null) {
            paths.audioFile.delete()
            warnings.add(WARNING_AUDIO_CAPTURE_FAILED)
            return null
        }
        if (audioResult.sampleCount <= 0L) {
            paths.audioFile.delete()
            warnings.add(WARNING_AUDIO_EMPTY)
            return null
        }
        if (!audioResult.complete) {
            warnings.add(WARNING_AUDIO_INCOMPLETE)
        }
        return AudioSessionMetadata(
            path = paths.audioRelativePath,
            format = audioResult.container,
            codec = audioResult.encoding,
            sampleRateHz = audioResult.sampleRateHz,
            channelCount = audioResult.channelCount,
            bitsPerSample = audioResult.bitsPerSample,
            durationMs = audioResult.durationMs,
            sampleCount = audioResult.sampleCount,
            startElapsedRealtimeNanos = audioResult.startElapsedRealtimeNanos,
            complete = audioResult.complete
        )
    }

    private fun buildAccelerometerMetadata(
        paths: SessionCapturePaths,
        inertialResult: InertialCaptureResult?,
        warnings: MutableList<String>
    ): SensorSessionMetadata? {
        val stats = inertialResult?.accelerometer
        if (inertialResult == null || stats == null || stats.eventCount <= 0) {
            paths.accelerometerFile.delete()
            if (inertialResult == null) {
                warnings.add(WARNING_INERTIAL_CAPTURE_FAILED)
            } else if (!warnings.contains(WARNING_ACCELEROMETER_EMPTY)) {
                warnings.add(WARNING_ACCELEROMETER_EMPTY)
            }
            return null
        }
        if (!inertialResult.complete) {
            warnings.add(WARNING_INERTIAL_INCOMPLETE)
        }
        return SensorSessionMetadata(
            path = paths.accelerometerRelativePath,
            sensorName = inertialResult.accelerometerSensorName,
            unit = UNIT_ACCELEROMETER,
            requestedDelayUs = inertialResult.requestedDelayUs,
            eventCount = stats.eventCount,
            invalidEventCount = inertialResult.accelerometerInvalidEventCount,
            firstTimestampNs = stats.firstTimestampNs,
            lastTimestampNs = stats.lastTimestampNs,
            durationMs = stats.durationMs(),
            startElapsedRealtimeNanos = inertialResult.startElapsedRealtimeNanos,
            complete = inertialResult.complete,
            available = true
        )
    }

    private fun buildGyroscopeMetadata(
        paths: SessionCapturePaths,
        inertialResult: InertialCaptureResult?,
        warnings: MutableList<String>
    ): SensorSessionMetadata? {
        if (inertialResult == null) {
            paths.gyroscopeFile.delete()
            return null
        }
        if (!inertialResult.gyroscopeSensorPresent) {
            paths.gyroscopeFile.delete()
            if (!warnings.contains(WARNING_GYROSCOPE_UNAVAILABLE)) {
                warnings.add(WARNING_GYROSCOPE_UNAVAILABLE)
            }
            return null
        }
        val stats = inertialResult.gyroscope
        if (stats == null || stats.eventCount <= 0) {
            paths.gyroscopeFile.delete()
            if (!warnings.contains(WARNING_GYROSCOPE_UNAVAILABLE) &&
                !warnings.contains(WARNING_GYROSCOPE_EMPTY)
            ) {
                warnings.add(WARNING_GYROSCOPE_EMPTY)
            }
            return null
        }
        return SensorSessionMetadata(
            path = paths.gyroscopeRelativePath,
            sensorName = inertialResult.gyroscopeSensorName ?: "gyroscope",
            unit = UNIT_GYROSCOPE,
            requestedDelayUs = inertialResult.requestedDelayUs,
            eventCount = stats.eventCount,
            invalidEventCount = inertialResult.gyroscopeInvalidEventCount,
            firstTimestampNs = stats.firstTimestampNs,
            lastTimestampNs = stats.lastTimestampNs,
            durationMs = stats.durationMs(),
            startElapsedRealtimeNanos = inertialResult.startElapsedRealtimeNanos,
            complete = inertialResult.complete,
            available = true
        )
    }

    private fun resolveRecordingStatus(
        audioMeta: AudioSessionMetadata?,
        accelMeta: SensorSessionMetadata?
    ): String {
        return when {
            audioMeta != null && accelMeta != null && audioMeta.complete && accelMeta.complete ->
                RECORDING_STATUS_COMPLETED
            audioMeta != null || accelMeta != null -> RECORDING_STATUS_INCOMPLETE
            else -> RECORDING_STATUS_FAILED
        }
    }

    private fun SensorStreamStats.durationMs(): Long? {
        val first = firstTimestampNs ?: return null
        val last = lastTimestampNs ?: return null
        return ((last - first) / NANOS_PER_MILLI).coerceAtLeast(0L)
    }

    private fun <T> OperationResult<T>.valueOrNull(): T? {
        return when (this) {
            is OperationResult.Success -> value
            is OperationResult.Failure -> null
        }
    }

    private fun failure(reasonCode: String, message: String): OperationResult<Unit> {
        return OperationResult.Failure(reasonCode = reasonCode, message = message)
    }

    private data class ActiveCapture(
        val sessionId: String,
        val audio: AudioRecorder?,
        val inertial: InertialSensorRecorder?,
        val startedAtUtc: String?,
        val startedElapsedMs: Long,
        val startedElapsedRealtimeNanos: Long
    )

    private companion object {
        const val UNIT_ACCELEROMETER = "m/s^2"
        const val UNIT_GYROSCOPE = "rad/s"
        const val NANOS_PER_MILLI = 1_000_000L
        const val TIME_BASE_ELAPSED_REALTIME_NANOS = "elapsedRealtimeNanos+SensorEvent.timestamp_ns"
        const val ALIGNMENT_STATUS_ANCHORS_ONLY = "anchors_only_unverified"
        const val SYNCHRONIZATION_NOTES =
            "Raw sensor timestamps and per-stream elapsedRealtimeNanos anchors are recorded. " +
                "Cross-stream alignment must be validated on target hardware before synchronized features are used."

        const val RECORDING_STATUS_COMPLETED = "completed"
        const val RECORDING_STATUS_INCOMPLETE = "incomplete"
        const val RECORDING_STATUS_FAILED = "failed"

        const val WARNING_AUDIO_CAPTURE_FAILED = "AUDIO_CAPTURE_FAILED"
        const val WARNING_AUDIO_EMPTY = "AUDIO_EMPTY"
        const val WARNING_AUDIO_INCOMPLETE = "AUDIO_INCOMPLETE"
        const val WARNING_INERTIAL_CAPTURE_FAILED = "INERTIAL_CAPTURE_FAILED"
        const val WARNING_INERTIAL_INCOMPLETE = "INERTIAL_INCOMPLETE"
        const val WARNING_ACCELEROMETER_EMPTY = "ACCELEROMETER_EMPTY"
        const val WARNING_GYROSCOPE_UNAVAILABLE = "GYROSCOPE_UNAVAILABLE"
        const val WARNING_GYROSCOPE_EMPTY = "GYROSCOPE_EMPTY"
        const val WARNING_SENSOR_EVENTS_INVALID = "SENSOR_EVENTS_INVALID"

        const val REASON_SESSION_NOT_FOUND = "SESSION_NOT_FOUND"
        const val REASON_RECORDING_IN_PROGRESS = "RECORDING_IN_PROGRESS"
        const val REASON_RECORDING_INTERRUPTED = "RECORDING_INTERRUPTED"
        const val REASON_RECORDING_FAILED = "RECORDING_FAILED"
        const val REASON_MICROPHONE_PERMISSION_DENIED = "MICROPHONE_PERMISSION_DENIED"
        const val REASON_SENSOR_UNAVAILABLE = "SENSOR_UNAVAILABLE"
    }
}
