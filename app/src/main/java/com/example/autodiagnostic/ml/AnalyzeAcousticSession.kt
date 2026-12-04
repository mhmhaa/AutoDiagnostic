package com.example.autodiagnostic.ml

import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.OperationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal class AnalyzeAcousticSession(
    private val repository: AutoDiagnosticRepository,
    private val model: LiteRtAcousticModel,
    private val filesDir: File
) {
    suspend fun run(sessionId: String): OperationResult<String> = withContext(Dispatchers.IO) {
        val session = repository.getSession(sessionId)
            ?: return@withContext OperationResult.Failure("SESSION_NOT_FOUND", "Сеанс не найден.")
        if (!canAnalyze(session)) {
            return@withContext OperationResult.Failure("SIGNAL_QUALITY_INSUFFICIENT", "Сначала заверши запись.")
        }
        if (session.schemaVersion != AutoDiagnosticRepository.CURRENT_SESSION_SCHEMA_VERSION) {
            return@withContext saveFailure(
                sessionId, "UNSUPPORTED_SCHEMA_VERSION", AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA
            )
        }
        val manifest = try {
            model.manifest
        } catch (error: ModelAssetException) {
            return@withContext saveFailure(sessionId, error.reason, statusForModelFailure(error.reason))
        }
        val windows = try {
            val source = File(checkNotNull(session.audioFilePath)).canonicalFile
            if (!source.toPath().startsWith(filesDir.canonicalFile.toPath())) {
                throw AudioInputException("SOURCE_FILE_MISSING", "Файл записи находится вне хранилища сеансов.")
            }
            if (manifest.usesThreeWindows) AcousticFrontend.extractThree(source, manifest.bandEdges)
            else listOf(AcousticFrontend.extract(source, manifest.bandEdges))
        } catch (error: AudioInputException) {
            return@withContext saveFailure(sessionId, error.reason, AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA)
        } catch (_: IOException) {
            return@withContext saveFailure(
                sessionId, "SOURCE_FILE_CORRUPTED", AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA
            )
        }
        when (val inference = model.predictWindows(windows)) {
            is OperationResult.Failure -> saveFailure(
                sessionId, inference.reasonCode, statusForModelFailure(inference.reasonCode)
            )
            is OperationResult.Success -> {
                val result = inference.value
                val status = if (result.classId == null) AutoDiagnosticRepository.RESULT_STATUS_UNKNOWN
                    else AutoDiagnosticRepository.RESULT_STATUS_COMPLETED
                OperationResult.Success(repository.saveDiagnosticResult(
                    sessionId = sessionId,
                    status = status,
                    qualityStatus = result.qualityStatus,
                    warning = result.warning,
                    classId = result.classId,
                    className = result.className,
                    confidence = result.confidence,
                    reasonCode = result.reasonCode,
                    modelId = manifest.modelId,
                    modelVersion = manifest.modelVersion,
                    pipelineVersion = manifest.sessionPipelineVersion
                ))
            }
        }
    }

    private suspend fun saveFailure(sessionId: String, reason: String, status: String): OperationResult<String> =
        OperationResult.Success(repository.saveDiagnosticResult(
            sessionId = sessionId,
            status = status,
            qualityStatus = if (status == AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA) {
                "audio_checks_failed"
            } else {
                "not_evaluated"
            },
            reasonCode = reason,
            warning = LiteRtAcousticModel.WARNING
        ))

    private fun statusForModelFailure(reason: String): String =
        when (reason) {
            "MODEL_NOT_FOUND", "MODEL_VERSION_INCOMPATIBLE" -> AutoDiagnosticRepository.RESULT_STATUS_MODEL_UNAVAILABLE
            else -> AutoDiagnosticRepository.RESULT_STATUS_PROCESSING_ERROR
        }

    companion object {
        fun canAnalyze(session: DiagnosticSessionEntity): Boolean =
            !session.audioFilePath.isNullOrBlank() && when (session.status) {
                AutoDiagnosticRepository.SESSION_STATUS_RECORDED, AutoDiagnosticRepository.SESSION_STATUS_QUALITY_FAILED,
                AutoDiagnosticRepository.SESSION_STATUS_PROCESSED, AutoDiagnosticRepository.SESSION_STATUS_DIAGNOSED -> true
                else -> false
            }
    }
}
