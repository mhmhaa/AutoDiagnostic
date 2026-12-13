package com.example.autodiagnostic.ml

import android.content.res.AssetManager
import com.example.autodiagnostic.domain.model.ModelInput
import com.example.autodiagnostic.domain.model.ModelOutput
import com.example.autodiagnostic.domain.model.OperationResult
import com.example.autodiagnostic.domain.ports.DiagnosticModel
import org.json.JSONObject
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.exp

internal class ModelAssetException(val reason: String, message: String, cause: Throwable? = null) :
    IOException(message, cause)

internal data class AcousticModelManifest(
    val modelId: String,
    val modelVersion: String,
    val bandEdges: IntArray,
    val classes: List<String>,
    val threshold: Double
) {
    val usesThreeWindows: Boolean get() = modelVersion in THREE_WINDOW_VERSIONS
    val sessionPipelineVersion: String
        get() = if (usesThreeWindows) "acoustic-spectrum-three-window-v1" else AcousticFrontend.VERSION

    private companion object {
        val THREE_WINDOW_VERSIONS = setOf("3.0-pilot", "3.1-playback-pilot")
    }
}

internal class LiteRtAcousticModel(private val assets: AssetManager) : DiagnosticModel {
    private val bundle by lazy(::loadBundle)
    val manifest: AcousticModelManifest get() = bundle.first

    override suspend fun predict(input: ModelInput): OperationResult<ModelOutput> {
        if (input.pipelineVersion != AcousticFrontend.VERSION ||
            input.payload.size != AcousticFrontend.FEATURE_COUNT * Float.SIZE_BYTES
        ) return OperationResult.Failure("PREPROCESSING_FAILED", "Вход модели не соответствует манифесту.")

        val features = FloatArray(AcousticFrontend.FEATURE_COUNT)
        ByteBuffer.wrap(input.payload).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(features)
        return predictWindows(listOf(features))
    }

    fun predictWindows(windows: List<FloatArray>): OperationResult<ModelOutput> =
        try {
            val distributions = windowDistributions(windows)
            val average = DoubleArray(manifest.classes.size) { index ->
                distributions.sumOf { it[index] } / distributions.size
            }
            OperationResult.Success(decisionFromProbabilities(average))
        } catch (error: ModelAssetException) {
            OperationResult.Failure(error.reason, error.message.orEmpty())
        } catch (_: Exception) {
            OperationResult.Failure("INFERENCE_FAILED", "LiteRT не смог обработать запись.")
        }

    fun logits(features: FloatArray): FloatArray = logitsForWindows(listOf(features)).single()

    fun windowDistributions(windows: List<FloatArray>): List<DoubleArray> =
        logitsForWindows(windows).map(::probabilities)

    fun className(classId: String?): String? = CLASS_NAMES[classId]

    private fun logitsForWindows(windows: List<FloatArray>): List<FloatArray> {
        val settings = manifest
        require(windows.isNotEmpty() && windows.all { window ->
            window.size == AcousticFrontend.FEATURE_COUNT && window.all(Float::isFinite)
        })
        val interpreter = try {
            val buffer = bundle.second.asReadOnlyBuffer().order(ByteOrder.nativeOrder())
            Interpreter(buffer, Interpreter.Options().setNumThreads(1))
        } catch (error: LinkageError) {
            throw ModelAssetException("MODEL_VERSION_INCOMPATIBLE", "LiteRT недоступен на этом устройстве.", error)
        } catch (error: Exception) {
            throw ModelAssetException("MODEL_VERSION_INCOMPATIBLE", "LiteRT не смог загрузить модель.", error)
        }
        interpreter.use { model ->
            if (model.inputTensorCount != 1 || model.outputTensorCount != 1 ||
                !model.getInputTensor(0).shape().contentEquals(intArrayOf(1, AcousticFrontend.FEATURE_COUNT)) ||
                !model.getOutputTensor(0).shape().contentEquals(intArrayOf(1, settings.classes.size)) ||
                model.getInputTensor(0).dataType() != DataType.FLOAT32 ||
                model.getOutputTensor(0).dataType() != DataType.FLOAT32
            ) {
                throw ModelAssetException("MODEL_VERSION_INCOMPATIBLE", "Размеры или типы тензоров не совпадают.")
            }
            return windows.map { window ->
                val output = arrayOf(FloatArray(settings.classes.size))
                model.run(arrayOf(window), output)
                output.single().also { check(it.all(Float::isFinite)) }
            }
        }
    }

    fun decision(logits: FloatArray): ModelOutput = decisionFromProbabilities(probabilities(logits))

    private fun probabilities(logits: FloatArray): DoubleArray {
        require(logits.size == manifest.classes.size && logits.all(Float::isFinite))
        val peak = logits.max().toDouble()
        val values = DoubleArray(logits.size) { exp(logits[it] - peak) }
        val denominator = values.sum()
        return DoubleArray(logits.size) { values[it] / denominator }
    }

    private fun decisionFromProbabilities(scores: DoubleArray): ModelOutput {
        val settings = manifest
        val index = scores.indices.maxByOrNull { scores[it] } ?: error("No model classes")
        val confidence = scores[index]
        val classId = settings.classes[index].takeIf { confidence >= settings.threshold }
        return ModelOutput(
            classId = classId,
            className = CLASS_NAMES[classId],
            confidence = confidence,
            qualityStatus = "audio_checks_passed",
            reasonCode = if (classId == null) "LOW_CONFIDENCE" else null,
            warning = if (settings.threshold == 0.0) "$WARNING $NO_CONFIDENCE_REJECTION" else WARNING
        )
    }

    private fun loadBundle(): Pair<AcousticModelManifest, ByteBuffer> {
        val manifestText = try {
            assets.open("manifest.json").bufferedReader().use { it.readText() }
        } catch (error: IOException) {
            throw ModelAssetException("MODEL_NOT_FOUND", "Манифест модели отсутствует в приложении.", error)
        }
        val modelBytes = try {
            assets.openFd(MODEL_FILE).use { descriptor ->
                require(descriptor.length in 1..MAX_MODEL_BYTES)
                descriptor.createInputStream().use { it.readBytes() }
            }
        } catch (error: IOException) {
            throw ModelAssetException("MODEL_NOT_FOUND", "Файл модели недоступен в приложении.", error)
        } catch (error: IllegalArgumentException) {
            throw ModelAssetException("MODEL_VERSION_INCOMPATIBLE", "Неверный размер модели.", error)
        }
        return try {
            val json = JSONObject(manifestText)
            require(json.getString("schema_version") == "1.0")
            require(json.getString("use") == "exploratory_audio_only")
            require(json.getString("model") == MODEL_FILE)
            require(json.getInt("model_bytes") == modelBytes.size)
            val actualHash = MessageDigest.getInstance("SHA-256").digest(modelBytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(json.getString("model_sha256") == actualHash)
            require(json.getString("pipeline_id") == "acoustic_spectrum")
            require(json.getString("pipeline_version") == AcousticFrontend.VERSION)
            checkTensor(json.getJSONObject("input"), "spectral_features", AcousticFrontend.FEATURE_COUNT)
            val modelId = json.getString("model_id")
            val version = json.getString("model_version")
            val labels = json.getJSONArray("classes")
            val classes = List(labels.length()) { labels.getString(it) }
            require(classes == SUPPORTED_MODELS[modelId to version])
            checkTensor(json.getJSONObject("output"), "logits", classes.size)

            val frontend = json.getJSONObject("frontend")
            require(frontend.getString("version") == AcousticFrontend.VERSION)
            require(frontend.getInt("sample_rate_hz") == AcousticFrontend.SAMPLE_RATE)
            require(frontend.getInt("window_samples") == AcousticFrontend.SAMPLE_RATE)
            require(frontend.getInt("mono_pcm16_scale") == AcousticFrontend.PCM16_SCALE)
            require(frontend.getInt("fft_size") == AcousticFrontend.FFT_SIZE)
            require(frontend.getInt("hop_samples") == AcousticFrontend.HOP)
            require(frontend.getDouble("log_floor") == AcousticFrontend.LOG_FLOOR)
            require(frontend.getDouble("fail_at_clipped_fraction") == AcousticFrontend.CLIP_FRACTION)
            require(json.getString("normalization") == "included in the exported first layer")
            val bins = frontend.getJSONArray("band_fft_bin_edges")
            val edges = IntArray(bins.length()) { bins.getInt(it) }
            require(edges.size == AcousticFrontend.FEATURE_COUNT / 2 + 1)
            require(edges.first() == 1 && edges.last() == AcousticFrontend.FFT_SIZE / 2 + 1)
            require((1 until edges.size).all { edges[it] > edges[it - 1] })
            val decision = json.getJSONObject("decision")
            val threshold = decision.getDouble("threshold")
            require(threshold.isFinite() && threshold >= 0.0)
            require(decision.getString("below_threshold") == "unknown")
            require(decision.getString("invalid_or_poor_input") == "insufficient_data")
            val buffer = ByteBuffer.allocateDirect(modelBytes.size).order(ByteOrder.nativeOrder())
            buffer.put(modelBytes)
            buffer.rewind()
            AcousticModelManifest(modelId, version, edges, classes, threshold) to buffer
        } catch (error: Exception) {
            throw ModelAssetException("MODEL_VERSION_INCOMPATIBLE", "Модель или её манифест несовместимы.", error)
        }
    }

    private fun checkTensor(tensor: JSONObject, name: String, size: Int) {
        val shape = tensor.getJSONArray("shape")
        require(tensor.getString("name") == name && tensor.getString("dtype") == "float32")
        require(shape.length() == 2 && shape.getInt(0) == 1 && shape.getInt(1) == size)
    }

    companion object {
        private const val MODEL_FILE = "model.tflite"
        private const val MAX_MODEL_BYTES = 64L * 1024
        private val PILOT_CLASSES =
            listOf("healthy", "misfire", "tappet_issue", "belt_issue", "intake_air_leak", "exhaust_leak")
        private val SUPPORTED_MODELS = mapOf(
            ("kwerimoto_acoustic_classifier" to "1.0") to listOf("healthy", "misfire"),
            ("rashmi_acoustic_classifier" to "2.0-experimental") to
                listOf("healthy", "misfire", "tappet_issue", "belt_issue"),
            ("fault_expansion_acoustic_classifier" to "3.0-pilot") to PILOT_CLASSES,
            ("fault_expansion_acoustic_classifier" to "3.1-playback-pilot") to PILOT_CLASSES
        )
        private val CLASS_NAMES = mapOf(
            "healthy" to "Признаки штатной работы по звуку",
            "misfire" to "Признаки пропусков воспламенения",
            "tappet_issue" to "Возможная проблема с клапанными толкателями",
            "belt_issue" to "Возможная проблема с приводным ремнём",
            "intake_air_leak" to "Возможный подсос воздуха во впуске",
            "exhaust_leak" to "Возможная утечка выхлопа"
        )
        const val WARNING = "Экспериментальная оценка по звуку. Вибрация в оценке не учитывалась. " +
            "Для технического диагноза нужна проверка специалистом."
        const val NO_CONFIDENCE_REJECTION = "В этом пилоте класс показывается даже при низкой оценке модели."
    }
}
