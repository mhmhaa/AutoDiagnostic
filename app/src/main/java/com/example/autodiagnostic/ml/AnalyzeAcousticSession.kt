package com.example.autodiagnostic.ml

import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.OperationResult
import com.example.autodiagnostic.domain.model.POLZA_PIPELINE
import com.example.autodiagnostic.sensors.AudioInputException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

internal enum class AudioAnalysisMethod(val title: String, val pipeline: String? = null) {
    MODEL("Нейросеть"),
    RHYTHM("Анализ ритма", EngineRhythm.PIPELINE),
    POLZA("Сторонняя проверка", POLZA_PIPELINE);

    fun matches(version: String?): Boolean =
        if (pipeline != null) version == pipeline
        else version != EngineRhythm.PIPELINE && version != POLZA_PIPELINE
}

internal class AnalyzeAcousticSession(
    private val repository: AutoDiagnosticRepository,
    private val model: LiteRtAcousticModel,
    private val filesDir: File,
    private val polza: PolzaDiagnosis? = null
) {
    suspend fun run(
        sessionId: String,
        method: AudioAnalysisMethod = AudioAnalysisMethod.MODEL
    ): OperationResult<String> = withContext(Dispatchers.IO) {
        val session = repository.getSession(sessionId)
            ?: return@withContext OperationResult.Failure("SESSION_NOT_FOUND", "Сеанс не найден.")
        if (!canAnalyze(session)) {
            return@withContext OperationResult.Failure("SIGNAL_QUALITY_INSUFFICIENT", "Сначала заверши запись.")
        }
        if (session.schemaVersion != AutoDiagnosticRepository.CURRENT_SESSION_SCHEMA_VERSION) {
            return@withContext saveFailure(
                sessionId, "UNSUPPORTED_SCHEMA_VERSION", AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA, method
            )
        }
        try {
            val source = File(checkNotNull(session.audioFilePath)).canonicalFile
            if (!source.toPath().startsWith(filesDir.canonicalFile.toPath())) {
                throw AudioInputException("SOURCE_FILE_MISSING", "Файл записи находится вне хранилища сеансов.")
            }
            when (method) {
                AudioAnalysisMethod.MODEL -> runModel(sessionId, source)
                AudioAnalysisMethod.RHYTHM -> runRhythm(sessionId, source)
                AudioAnalysisMethod.POLZA -> runPolza(sessionId, source)
            }
        } catch (error: ModelAssetException) {
            saveFailure(sessionId, error.reason, statusForModelFailure(error.reason), method)
        } catch (error: AudioInputException) {
            saveFailure(sessionId, error.reason, AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA, method)
        } catch (_: IOException) {
            saveFailure(
                sessionId, "SOURCE_FILE_CORRUPTED", AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA, method
            )
        }
    }

    private suspend fun runPolza(sessionId: String, source: File): OperationResult<String> {
        val gateway = polza
            ?: return OperationResult.Failure("POLZA_NOT_CONFIGURED", "Сторонняя проверка пока недоступна.")
        val manifest = model.manifest
        val windows = AcousticFrontend.extractThree(source, manifest.bandEdges)
        if (windows.size < 2) {
            return saveFailure(
                sessionId, "POLZA_NOT_ENOUGH_WINDOWS", AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA,
                AudioAnalysisMethod.POLZA
            )
        }
        val distributions = try {
            model.windowDistributions(windows)
        } catch (_: IllegalStateException) {
            return OperationResult.Failure("INFERENCE_FAILED", "Не удалось подготовить данные для сторонней проверки.")
        }
        return when (val inference = gateway.analyze(manifest, windows, distributions)) {
            is OperationResult.Failure -> inference
            is OperationResult.Success -> {
                val result = inference.value
                val label = model.className(result.classId)
                val status = if (label == null) AutoDiagnosticRepository.RESULT_STATUS_UNKNOWN
                    else AutoDiagnosticRepository.RESULT_STATUS_COMPLETED
                OperationResult.Success(repository.saveDiagnosticResult(
                    sessionId = sessionId,
                    status = status,
                    qualityStatus = "audio_checks_passed",
                    warning = result.explanation,
                    classId = result.classId.takeIf { label != null },
                    className = label,
                    modelId = result.model,
                    pipelineVersion = POLZA_PIPELINE
                ))
            }
        }
    }

    private suspend fun runRhythm(sessionId: String, source: File): OperationResult<String> {
        val scores = AcousticFrontend.rhythmScores(source)
        if (scores.isEmpty()) return saveFailure(
            sessionId, "RHYTHM_NO_VALID_WINDOWS", AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA,
            AudioAnalysisMethod.RHYTHM
        )
        val index = "%.4f".format(Locale.forLanguageTag("ru-RU"), scores.average())
        return OperationResult.Success(repository.saveDiagnosticResult(
            sessionId = sessionId,
            status = AutoDiagnosticRepository.RESULT_STATUS_UNKNOWN,
            qualityStatus = "audio_checks_passed",
            reasonCode = "RHYTHM_CUE_UNVALIDATED",
            pipelineVersion = EngineRhythm.PIPELINE,
            warning = "${EngineRhythm.WARNING} Спектральный индекс $index. Проверено фрагментов: ${scores.size}."
        ))
    }

    private suspend fun runModel(sessionId: String, source: File): OperationResult<String> {
        val manifest = model.manifest
        val windows = if (manifest.usesThreeWindows) AcousticFrontend.extractThree(source, manifest.bandEdges)
            else listOf(AcousticFrontend.extract(source, manifest.bandEdges))
        return when (val inference = model.predictWindows(windows)) {
            is OperationResult.Failure -> saveFailure(
                sessionId, inference.reasonCode, statusForModelFailure(inference.reasonCode), AudioAnalysisMethod.MODEL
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

    private suspend fun saveFailure(
        sessionId: String, reason: String, status: String, method: AudioAnalysisMethod
    ): OperationResult<String> =
        OperationResult.Success(repository.saveDiagnosticResult(
            sessionId = sessionId,
            status = status,
            qualityStatus = if (status == AutoDiagnosticRepository.RESULT_STATUS_INSUFFICIENT_DATA) {
                "audio_checks_failed"
            } else {
                "not_evaluated"
            },
            reasonCode = reason,
            pipelineVersion = method.pipeline,
            warning = when (method) {
                AudioAnalysisMethod.RHYTHM -> EngineRhythm.WARNING
                AudioAnalysisMethod.POLZA -> PolzaDiagnosis.WARNING
                AudioAnalysisMethod.MODEL -> LiteRtAcousticModel.WARNING
            }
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
