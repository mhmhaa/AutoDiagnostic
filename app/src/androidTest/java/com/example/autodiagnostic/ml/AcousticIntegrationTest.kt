package com.example.autodiagnostic.ml

import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.MainActivity
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.model.ModelInput
import com.example.autodiagnostic.domain.model.OperationResult
import com.example.autodiagnostic.sensors.WavWriter
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AcousticIntegrationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val fixtures = instrumentation.context.assets

    @Test
    fun androidMatchesPythonOnHeldOutWavs() {
        val reference = reference()
        val model = LiteRtAcousticModel(app.assets)
        var featureDifference = 0.0
        var logitDifference = 0.0
        var confidenceDifference = 0.0
        var rejections = 0
        val categories = (0 until reference.length()).map { reference.getJSONObject(it).getString("group") }.toSet()
        assertEquals(setOf("validation", "test", "derived_44100", "derived_48000"), categories)
        val predictedClasses = mutableSetOf<String>()
        val wav = File.createTempFile("acoustic-parity-", ".wav", app.cacheDir)
        try {
            for (index in 0 until reference.length()) {
                val expected = reference.getJSONObject(index)
                val source = expected.getString("wav")
                copyFixture(source, wav)
                val features = AcousticFrontend.extract(wav, model.manifest.bandEdges)
                val logits = model.logits(features)
                featureDifference = maxOf(
                    featureDifference, assertVector(source, expected.getJSONArray("features"), features, 2e-5)
                )
                logitDifference = maxOf(
                    logitDifference, assertVector(source, expected.getJSONArray("logits"), logits, 1e-4)
                )
                val result = model.decision(logits)
                val confidence = checkNotNull(result.confidence)
                assertEquals(source, expected.getDouble("confidence"), confidence, 1e-5)
                confidenceDifference = maxOf(confidenceDifference, abs(confidence - expected.getDouble("confidence")))
                assertEquals(source, classId(expected), result.classId)
                result.classId?.let {
                    assertNotNull("Missing display name for $it", result.className)
                    predictedClasses.add(it)
                }
                if (result.classId == null) rejections++
                if (model.manifest.usesThreeWindows) {
                    val windows = AcousticFrontend.extractThree(wav, model.manifest.bandEdges)
                    assertEquals(source, expected.getInt("session_windows"), windows.size)
                    val combined = (model.predictWindows(windows) as OperationResult.Success).value
                    assertEquals(source, classId(expected, "session_class_id"), combined.classId)
                    assertEquals(source, expected.getDouble("session_confidence"), checkNotNull(combined.confidence), 1e-5)
                }
            }
        } finally {
            wav.delete()
        }
        if (model.manifest.threshold == 0.0) {
            assertEquals(0, rejections)
        } else {
            assertTrue(rejections >= 1)
        }
        assertEquals(model.manifest.classes.toSet(), predictedClasses)
        Log.i(TAG, "${reference.length()} WAV; max features=$featureDifference, logits=$logitDifference, " +
            "confidence=$confidenceDifference; rejections=$rejections")
    }

    @Test
    fun sessionAnalysisSavesRealPredictionAndHandlesBadAudioAndMissingModel() = runBlocking {
        val expected = reference().getJSONObject(0)
        val wav = File.createTempFile("acoustic-session-", ".wav", app.filesDir)
        val db = Room.inMemoryDatabaseBuilder(app, AutoDiagnosticDatabase::class.java).build()
        try {
            copyFixture(expected.getString("wav"), wav)
            val repository = AutoDiagnosticRepository(db)
            val carId = repository.addCar("KweriMoto", "Тест на опубликованной записи")
            val time = Instant.now().toString()
            val sessionId = repository.createSession(
                carId = carId,
                startedAtUtc = time,
                endedAtUtc = time,
                status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED,
                audioFilePath = wav.absolutePath
            )
            val model = LiteRtAcousticModel(app.assets)
            val analyzer = AnalyzeAcousticSession(repository, model, app.filesDir)
            val resultId = (analyzer.run(sessionId) as OperationResult.Success).value
            val result = checkNotNull(repository.getResult(resultId))
            val expectedClass = sessionClassId(expected, model)
            val expectedStatus = if (expectedClass == null) "unknown" else "completed"
            assertEquals(expectedStatus, result.status)
            assertEquals(expectedClass, result.classId)
            assertEquals(sessionConfidence(expected, model), checkNotNull(result.confidence), 1e-5)
            assertEquals(model.manifest.sessionPipelineVersion, result.pipelineVersion)
            assertNotNull(result.modelId)

            val noModel = AnalyzeAcousticSession(repository, LiteRtAcousticModel(fixtures), app.filesDir)
            val missingModelId = (noModel.run(sessionId) as OperationResult.Success).value
            val unavailable = checkNotNull(repository.getResult(missingModelId))
            assertEquals("model_unavailable", unavailable.status)
            assertEquals("MODEL_NOT_FOUND", unavailable.reasonCode)
            assertNull(unavailable.classId)

            wav.writeBytes(wav.readBytes().copyOf(60))
            val invalidId = (analyzer.run(sessionId) as OperationResult.Success).value
            val invalid = checkNotNull(repository.getResult(invalidId))
            assertEquals("insufficient_data", invalid.status)
            assertEquals("SOURCE_FILE_CORRUPTED", invalid.reasonCode)
            assertNull(invalid.classId)

            assertTrue(wav.delete())
            val missingAudioId = (analyzer.run(sessionId) as OperationResult.Success).value
            assertEquals("SOURCE_FILE_MISSING", repository.getResult(missingAudioId)?.reasonCode)
        } finally {
            wav.delete()
            db.close()
        }
    }

    @Test
    fun localizedOverloadKeepsOtherWindowsAvailable() {
        val source = reference().getJSONObject(0).getString("wav")
        val model = LiteRtAcousticModel(app.assets)
        val bytes = fixtures.open(source).use { it.readBytes() }
        assertEquals("data", bytes.decodeToString(36, 40))
        val rate = AcousticFrontend.SAMPLE_RATE
        val raw = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val sampleCount = raw.remaining()
        assumeTrue("Fixture needs three spaced windows", sampleCount >= rate * 5)
        val center = (sampleCount - rate) / 2
        for (index in center until center + rate / 4) raw.put(index, Short.MAX_VALUE)
        val wav = File.createTempFile("acoustic-center-overload-", ".wav", app.cacheDir)
        try {
            wav.writeBytes(bytes)
            val error = runCatching { AcousticFrontend.extract(wav, model.manifest.bandEdges) }.exceptionOrNull()
            assertEquals("SIGNAL_QUALITY_INSUFFICIENT", (error as AudioInputException).reason)
            val usable = AcousticFrontend.extractThree(wav, model.manifest.bandEdges)
            assertEquals(2, usable.size)
            assertTrue(model.predictWindows(usable) is OperationResult.Success)
        } finally {
            wav.delete()
        }
    }

    @Test
    fun incompatibleInputNeverReturnsAClass() = runBlocking {
        val model = LiteRtAcousticModel(app.assets)
        val actual = model.predict(ModelInput("test", AcousticFrontend.VERSION, byteArrayOf()))
        assertTrue(actual is OperationResult.Failure)
        assertEquals("PREPROCESSING_FAILED", (actual as OperationResult.Failure).reasonCode)
    }

    @Test
    fun qualityFailuresDoNotSaveAClassOrConfidence() = runBlocking {
        val source = reference().getJSONObject(0).getString("wav")
        val bytes = fixtures.open(source).use { it.readBytes() }
        assertEquals("data", bytes.decodeToString(36, 40))
        val raw = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val original = ShortArray(raw.remaining()).also { raw.get(it) }
        val wav = File.createTempFile("acoustic-quality-", ".wav", app.filesDir)
        val db = Room.inMemoryDatabaseBuilder(app, AutoDiagnosticDatabase::class.java).build()
        try {
            val repository = AutoDiagnosticRepository(db)
            val carId = repository.addCar("KweriMoto", "Проверка качества")
            val sessionId = repository.createSession(
                carId = carId, status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED, audioFilePath = wav.absolutePath
            )
            val analyze = AnalyzeAcousticSession(repository, LiteRtAcousticModel(app.assets), app.filesDir)
            val cases = listOf(
                "SIGNAL_QUALITY_INSUFFICIENT" to original.copyOf(AcousticFrontend.SAMPLE_RATE / 2),
                "SIGNAL_EMPTY" to ShortArray(AcousticFrontend.SAMPLE_RATE),
                "SIGNAL_TOO_QUIET" to ShortArray(original.size) { (original[it] / 100).toShort() },
                "SIGNAL_QUALITY_INSUFFICIENT" to ShortArray(original.size) {
                    if (original[it] >= 0) Short.MAX_VALUE else Short.MIN_VALUE
                }
            )
            for ((reason, signal) in cases) {
                val pcm = ByteBuffer.allocate(signal.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                signal.forEach { pcm.putShort(it) }
                WavWriter(wav, AcousticFrontend.SAMPLE_RATE).use { it.writePcm(pcm.array(), pcm.capacity()) }
                val shaBefore = MessageDigest.getInstance("SHA-256").digest(wav.readBytes())
                val id = (analyze.run(sessionId) as OperationResult.Success).value
                val result = checkNotNull(repository.getResult(id))
                assertEquals(reason, result.reasonCode)
                assertEquals("insufficient_data", result.status)
                assertNull(result.classId)
                assertNull(result.confidence)
                assertTrue(shaBefore.contentEquals(MessageDigest.getInstance("SHA-256").digest(wav.readBytes())))
            }
        } finally {
            db.close()
            wav.delete()
        }
    }

    @Test
    fun realInferenceIsReachableFromSessionScreen() = runBlocking {
        val cases = reference()
        val model = LiteRtAcousticModel(app.assets)
        val exercisesExhaustLeak = "exhaust_leak" in model.manifest.classes
        val expected = if (exercisesExhaustLeak) {
            (0 until cases.length()).map(cases::getJSONObject).first { sessionClassId(it, model) == "exhaust_leak" }
        } else {
            cases.getJSONObject(0)
        }
        val wav = File.createTempFile("acoustic-ui-", ".wav", app.filesDir)
        val repository = (app.applicationContext as AutoDiagnosticApplication).repository
        val carId = repository.addCar("KweriMoto", wav.nameWithoutExtension)
        var sessionId: String? = null
        try {
            copyFixture(expected.getString("wav"), wav)
            val time = Instant.now().toString()
            val savedSessionId = repository.createSession(
                carId = carId,
                startedAtUtc = time,
                endedAtUtc = time,
                status = AutoDiagnosticRepository.SESSION_STATUS_RECORDED,
                audioFilePath = wav.absolutePath
            )
            sessionId = savedSessionId
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithText("Ещё").performClick()
                awaitText("Разрешения приложения").assertIsDisplayed()
                Espresso.pressBack()
                compose.onNodeWithText("История").performClick()
                val savedSession = hasText("KweriMoto ${wav.nameWithoutExtension}") and hasText("Запись сохранена")
                compose.waitUntil(10_000) { compose.onAllNodes(savedSession).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(savedSession).performClick()
                awaitText("Анализировать звук").performScrollTo().performClick()
                awaitText("Что делать").assertIsDisplayed()
                compose.onNodeWithText("Открыть последний результат").assertDoesNotExist()
                compose.onNodeWithText("Качество записи").assertDoesNotExist()
                if (exercisesExhaustLeak) {
                    awaitText("Возможная утечка выхлопа").assertIsDisplayed()
                    awaitText("Когда действовать срочно").assertIsDisplayed()
                }
                awaitText("Технические детали").performScrollTo().performClick()
                awaitText("Анализов в сеансе · 1").performScrollTo().assertIsDisplayed()
                awaitText("Качество записи").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText(LiteRtAcousticModel.WARNING, substring = true).performScrollTo().assertIsDisplayed()
                if (exercisesExhaustLeak) {
                    compose.onNodeWithText(LiteRtAcousticModel.NO_CONFIDENCE_REJECTION, substring = true)
                        .performScrollTo().assertIsDisplayed()
                }
                val saved = repository.getResultsForSession(savedSessionId).single()
                assertEquals(sessionClassId(expected, model), saved.classId)
                assertEquals(sessionConfidence(expected, model), checkNotNull(saved.confidence), 1e-5)
                if (exercisesExhaustLeak) {
                    Espresso.pressBack()
                    val fault = hasText("Возможная утечка выхлопа")
                    val faultCard = hasText("KweriMoto ${wav.nameWithoutExtension}") and fault
                    compose.waitUntil(10_000) { compose.onAllNodes(faultCard).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(faultCard).assertIsDisplayed().performClick()

                    // This test owns the recording. A real retry on an unreadable WAV must clear the old label.
                    wav.writeBytes(wav.readBytes().copyOf(12))
                    awaitText("Повторить анализ").performScrollTo().performClick()
                    awaitText("Недостаточно данных").assertIsDisplayed()
                    Espresso.pressBack()
                    compose.waitUntil(10_000) { compose.onAllNodes(savedSession).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(savedSession).assertIsDisplayed()
                    compose.onNode(faultCard).assertDoesNotExist()
                }
            }
        } finally {
            sessionId?.let { repository.deleteSessionWithResults(it) }
            repository.deleteCarIfNoSessions(carId)
            wav.delete()
        }
    }

    private fun awaitText(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(text)
    }

    private fun reference(): JSONArray {
        assumeTrue("Generate the local parity fixtures first", fixtures.list("")?.contains("reference.json") == true)
        return fixtures.open("reference.json").bufferedReader().use { JSONArray(it.readText()) }
    }

    private fun copyFixture(name: String, destination: File) {
        fixtures.open(name).use { input -> destination.outputStream().use { input.copyTo(it) } }
    }

    private fun classId(json: JSONObject, field: String = "class_id"): String? =
        if (json.isNull(field)) null else json.getString(field)

    private fun sessionClassId(json: JSONObject, model: LiteRtAcousticModel): String? =
        classId(json, if (model.manifest.usesThreeWindows) "session_class_id" else "class_id")

    private fun sessionConfidence(json: JSONObject, model: LiteRtAcousticModel): Double =
        json.getDouble(if (model.manifest.usesThreeWindows) "session_confidence" else "confidence")

    private fun assertVector(name: String, expected: JSONArray, actual: FloatArray, tolerance: Double): Double {
        assertEquals(name, expected.length(), actual.size)
        var maximum = 0.0
        for (index in actual.indices) {
            val target = expected.getDouble(index)
            assertEquals("$name [$index]", target, actual[index].toDouble(), tolerance)
            maximum = maxOf(maximum, abs(target - actual[index]))
        }
        return maximum
    }

    private companion object {
        const val TAG = "AutoDiagnosticParity"
    }
}
