package com.example.autodiagnostic.ml

import com.example.autodiagnostic.data.account.AccountAccess
import com.example.autodiagnostic.data.account.AccountApiException
import com.example.autodiagnostic.domain.model.OperationResult
import java.io.IOException
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

internal class PolzaDiagnosis(private val accounts: AccountAccess, private val accountId: String?) {
    fun analyze(
        manifest: AcousticModelManifest, features: List<FloatArray>, distributions: List<DoubleArray>
    ): OperationResult<PolzaDiagnosisResult> {
        val account = accounts.session.value?.takeIf { it.id == accountId }
            ?: return OperationResult.Failure("POLZA_LOGIN_REQUIRED", "Войди в профиль, чтобы использовать Polza.ai.")

        val edges = manifest.bandEdges
        val bandCount = edges.size - 1
        val frequencies = edges.map { (it * AcousticFrontend.SAMPLE_RATE.toDouble() / AcousticFrontend.FFT_SIZE).roundToInt() }
        val meanEnergy = (0 until bandCount).map { index ->
            val mean = features.sumOf { it[index].toDouble() } / features.size
            (mean * 100).roundToInt() / 100.0
        }
        val scores = distributions.map { distribution ->
            JSONObject(manifest.classes.zip(distribution.toList()).toMap())
        }
        val summary = JSONObject()
            .put("pipeline", "acoustic-summary-v1")
            .put("band_edges_hz", JSONArray(frequencies))
            .put("mean_log_relative_energy", JSONArray(meanEnergy))
            .put("window_scores", JSONArray(scores))
        return try {
            val response = accounts.api.analyzeWithPolza(account, summary)
            val classId = if (response.isNull("class_id")) null else response.getString("class_id")
            val model = response.getString("model")
            val explanation = response.getString("explanation").trim()
            if ((classId != null && classId !in manifest.classes) || explanation.isBlank() ||
                explanation.length > 360 || model.isBlank()
            ) {
                OperationResult.Failure("POLZA_INVALID_RESPONSE", "Ответ Polza.ai не удалось проверить.")
            } else {
                OperationResult.Success(PolzaDiagnosisResult(classId, explanation, model))
            }
        } catch (error: AccountApiException) {
            when (error.code) {
                401 -> OperationResult.Failure("POLZA_LOGIN_REQUIRED", "Войди в профиль заново, чтобы использовать Polza.ai.")
                404, 503 -> OperationResult.Failure("POLZA_NOT_CONFIGURED", "Polza.ai пока недоступна на сервере приложения.")
                429 -> OperationResult.Failure("POLZA_RATE_LIMIT", "Достигнут лимит запросов Polza.ai. Попробуй позже.")
                504 -> OperationResult.Failure("POLZA_TIMEOUT", "Polza.ai не ответила вовремя. Попробуй ещё раз.")
                else -> OperationResult.Failure("POLZA_PROVIDER_ERROR", "Polza.ai пока не смогла выполнить анализ.")
            }
        } catch (_: IOException) {
            OperationResult.Failure("POLZA_NETWORK_ERROR", "Не удалось связаться с сервером. Проверь интернет.")
        } catch (_: org.json.JSONException) {
            OperationResult.Failure("POLZA_INVALID_RESPONSE", "Ответ Polza.ai не удалось проверить.")
        }
    }

    companion object {
        const val WARNING = "Polza.ai интерпретирует числовые признаки и оценки локальной модели. Причина требует подтверждения."
    }
}

internal data class PolzaDiagnosisResult(val classId: String?, val explanation: String, val model: String)
