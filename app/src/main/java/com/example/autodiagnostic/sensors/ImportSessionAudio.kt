package com.example.autodiagnostic.sensors

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.OperationResult
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class ImportSessionAudio(
    private val context: Context,
    private val repository: AutoDiagnosticRepository
) {
    // Called with the recording lock held.
    suspend fun run(sessionId: String, uri: Uri): OperationResult<Unit> {
        val session = repository.getSession(sessionId)
        if (session == null || !AutoDiagnosticRepository.canStartRecording(session)) {
            return OperationResult.Failure("IMPORT_SESSION_UNAVAILABLE", "Для импорта нужен сеанс без записи.")
        }
        val sessions = File(context.filesDir, "sessions")
        val target = SessionCapturePathsFactory.forDirectory(File(sessions, session.id))
        var staging: File? = null
        try {
            if (target.sessionDirectory.exists()) {
                return OperationResult.Failure("IMPORT_SESSION_UNAVAILABLE", "В сеансе уже есть файлы. Создай новый сеанс.")
            }
            val started = Instant.now()
            Files.createDirectories(sessions.toPath())
            val temporaryDirectory = Files.createTempDirectory(sessions.toPath(), ".audio-import-").toFile()
                .also { staging = it }
            val temporary = SessionCapturePathsFactory.forDirectory(temporaryDirectory)
            Files.createDirectories(checkNotNull(temporary.audioFile.parentFile).toPath())
            copy(uri, temporary.audioFile)
            val header = Pcm16Wav.read(temporary.audioFile) { _, header -> header }
            if (header.sampleCount == 0L) {
                return OperationResult.Failure("SIGNAL_EMPTY", "В файле нет аудиоданных.")
            }
            saveMetadata(temporary, session, started, header)

            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                Files.move(temporaryDirectory.toPath(), target.sessionDirectory.toPath())
                var saved = false
                try {
                    saved = repository.updateSession(session.copy(
                        status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED,
                        startedAtUtc = started.toString(),
                        endedAtUtc = maxOf(started, Instant.now()).toString(),
                        durationMs = header.durationMs,
                        audioFilePath = target.audioPath,
                        metadataFilePath = target.metadataPath
                    ))
                    if (saved) OperationResult.Success(Unit)
                    else OperationResult.Failure("IMPORT_SESSION_UNAVAILABLE", "Сеанс больше недоступен.")
                } finally {
                    if (!saved) target.sessionDirectory.deleteRecursively()
                }
            }
        } catch (error: AudioInputException) {
            return OperationResult.Failure(error.reason, error.message.orEmpty())
        } catch (_: IOException) {
            return OperationResult.Failure("IMPORT_IO_ERROR", "Не удалось открыть или сохранить аудиофайл.")
        } catch (_: SecurityException) {
            return OperationResult.Failure("IMPORT_PERMISSION_DENIED", "Не удалось прочитать выбранный файл. Выбери его снова.")
        } finally {
            staging?.deleteRecursively()
        }
    }

    private suspend fun copy(uri: Uri, destination: File) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Expected a document URI")
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Document unavailable")
        input.use { source ->
            destination.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var size = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = source.read(buffer)
                    if (read < 0) break
                    size += read
                    if (size > MAX_BYTES) {
                        throw AudioInputException("IMPORT_FILE_TOO_LARGE", "Выбери WAV-файл размером до 100 МБ.")
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun saveMetadata(
        paths: SessionCapturePaths,
        session: DiagnosticSessionEntity,
        started: Instant,
        header: Pcm16WavHeader
    ) {
        SessionMetadataJson.write(paths.metadataFile, SessionMetadata(
            schemaVersion = session.schemaVersion,
            sessionId = session.id,
            createdAtUtc = started.toString(),
            recordingStatus = AutoDiagnosticRepository.SESSION_STATUS_RECORDED,
            audio = AudioSessionMetadata(
                path = paths.audioRelativePath,
                format = Pcm16Wav.CONTAINER,
                codec = Pcm16Wav.ENCODING,
                sampleRateHz = header.sampleRate,
                channelCount = 1,
                bitsPerSample = 16,
                durationMs = header.durationMs,
                sampleCount = header.sampleCount,
                startElapsedRealtimeNanos = null,
                complete = true
            ),
            accelerometer = null,
            gyroscope = null,
            device = DeviceSessionMetadata(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT, Build.VERSION.RELEASE),
            synchronization = SynchronizationMetadata(
                timeBase = "audio_samples",
                sessionStartElapsedRealtimeNanos = null,
                audioStartElapsedRealtimeNanos = null,
                accelerometerStartElapsedRealtimeNanos = null,
                gyroscopeStartElapsedRealtimeNanos = null,
                audioSampleRateHz = header.sampleRate,
                alignmentStatus = "audio_only_import",
                notes = "Указано устройство импорта. Исходное устройство и время записи неизвестны."
            ),
            notes = session.notes,
            warnings = listOf("Импортировано только аудио. Инерциальные данные отсутствуют.")
        ))
    }

    private companion object {
        const val MAX_BYTES = 100_000_000L
    }
}
