package com.example.autodiagnostic.sensors

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityServiceInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.autodiagnostic.AutoDiagnosticApplication
import com.example.autodiagnostic.MainActivity
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RecordingFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as AutoDiagnosticApplication
    private val repository = app.repository

    @Test
    fun recordsSignalsThroughUiAndReopensTheSavedSession() = runBlocking<Unit> {
        app.awaitRecordingRecovery()
        val name = "000-QA-${UUID.randomUUID().toString().take(6)}"
        val carId = repository.addCar(name, "Проверка записи")
        val deniedBeforeStart = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        val requireFreshPermission = InstrumentationRegistry.getArguments().getString("qaPermission") == "fresh"
        if (requireFreshPermission) assertTrue("Start with microphone permission revoked", deniedBeforeStart)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithText("Автомобиль").performClick()
                awaitText("$name Проверка записи").assertIsDisplayed()
                compose.onNodeWithText("История").assertIsDisplayed()
                compose.onNodeWithText("Главная").performClick()
                compose.onNodeWithText("Начать диагностику").performClick()
                awaitText("$name Проверка записи").performScrollTo().performClick()
                compose.onNodeWithText("Создать сеанс").performClick()
                awaitText("Автомобиль: $name Проверка записи").assertIsDisplayed()
                val session = repository.getSessionHistoryForCar(carId).single()

                if (deniedBeforeStart) {
                    awaitText("Начать запись").performScrollTo().performClick()
                    tapPermissionButton("permission_deny_button")
                    awaitText("Нет разрешения на запись аудио").assertIsDisplayed()
                    val denied = checkNotNull(repository.getSession(session.id))
                    assertEquals("created", denied.status)
                    assertNull(denied.audioFilePath)
                    assertFalse(File(app.filesDir, "sessions/${session.id}").exists())
                }

                awaitText("Начать запись").performScrollTo().performClick()
                if (deniedBeforeStart) tapPermissionButton("permission_allow_foreground_only_button")
                awaitText("Остановить запись").performScrollTo().assertIsDisplayed()
                assertEquals(PackageManager.PERMISSION_GRANTED, app.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
                delay(1_600)
                compose.onNodeWithText("Остановить запись").performClick()
                val saved = awaitText("Анализировать звук").performScrollTo()
                saved.assertIsDisplayed()
                val recorded = checkNotNull(repository.getSession(session.id))
                verifyFiles(recorded, deniedBeforeStart)
            }

            val stored = repository.getSessionHistoryForCar(carId).single()
            val reopened = Room.databaseBuilder(app, AutoDiagnosticDatabase::class.java, AutoDiagnosticDatabase.DATABASE_NAME)
                .build()
            try {
                val reloaded = AutoDiagnosticRepository(reopened).getSessionHistoryForCar(carId).single()
                assertEquals(stored, reloaded)
            } finally {
                reopened.close()
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithText("История").performClick()
                awaitText("Фильтр по автомобилю").assertIsDisplayed()
                compose.onNodeWithText("Главная").assertIsDisplayed()
                val savedSession = hasText("$name Проверка записи") and hasText("Запись сохранена")
                compose.waitUntil(10_000) { compose.onAllNodes(savedSession).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(savedSession).performClick()
                awaitText("Анализировать звук").performScrollTo().assertIsDisplayed()
            }
        } finally {
            for (session in repository.getSessionHistoryForCar(carId)) {
                if (session.status == AutoDiagnosticRepository.SESSION_STATUS_RECORDING) {
                    app.signalCapture.stop(session.id)
                }
                repository.deleteSessionWithResults(session.id)
                File(app.filesDir, "sessions/${session.id}").deleteRecursively()
            }
            repository.deleteCarIfNoSessions(carId)
        }
    }

    private fun verifyFiles(session: DiagnosticSessionEntity, testedPermissionDialog: Boolean) {
        assertEquals("recorded", session.status)
        assertTrue(Instant.parse(session.endedAtUtc) >= Instant.parse(session.startedAtUtc))
        assertTrue(checkNotNull(session.durationMs) > 0)
        val metadata = JSONObject(File(checkNotNull(session.metadataFilePath)).readText())
        assertEquals(session.id, metadata.getString("session_id"))
        assertEquals("completed", metadata.getString("recording_status"))
        val audio = metadata.getJSONObject("audio")
        val bytes = File(checkNotNull(session.audioFilePath)).readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", bytes.decodeToString(0, 4))
        assertEquals("WAVE", bytes.decodeToString(8, 12))
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16, header.getShort(34).toInt())
        assertEquals(audio.getInt("sample_rate_hz"), header.getInt(24))
        assertTrue(audio.getBoolean("complete"))
        assertEquals(bytes.size - 44, header.getInt(40))
        assertEquals(header.getInt(40).toLong() / 2, audio.getLong("sample_count"))
        assertTrue(audio.getLong("sample_count") >= audio.getInt("sample_rate_hz"))

        val sync = metadata.getJSONObject("synchronization")
        val start = sync.getLong("session_start_elapsed_realtime_nanos")
        assertTrue(start > 0)
        assertTrue(sync.getLong("audio_start_elapsed_realtime_nanos") >= start)
        assertTrue(sync.getLong("accelerometer_start_elapsed_realtime_nanos") >= start)
        assertEquals("anchors_only_unverified", sync.getString("alignment_status"))
        val accel = verifySensor(metadata.getJSONObject("accelerometer"), checkNotNull(session.accelerometerFilePath), "m/s^2")
        val gyro = if (metadata.isNull("gyroscope")) {
            assertNull(session.gyroscopeFilePath)
            null
        } else {
            verifySensor(metadata.getJSONObject("gyroscope"), checkNotNull(session.gyroscopeFilePath), "rad/s")
        }
        Log.i(TAG, "Permission dialog=$testedPermissionDialog, audio Hz=${header.getInt(24)}, " +
            "PCM samples=${audio.getLong("sample_count")}, accelerometer=${accel.first} at ${accel.second} Hz, " +
            "gyroscope=${gyro?.let { "${it.first} at ${it.second} Hz" } ?: "absent"}")
    }

    private fun verifySensor(metadata: JSONObject, path: String, unit: String): Pair<Int, Double> {
        val lines = File(path).readLines()
        assertEquals("timestamp_ns,accuracy,x,y,z", lines.first())
        assertEquals(unit, metadata.getString("unit"))
        assertEquals(5_000, metadata.getInt("requested_delay_us"))
        val timestamps = lines.drop(1).map { line ->
            val columns = line.split(',')
            assertEquals(5, columns.size)
            assertTrue(columns.drop(2).all { it.toDouble().isFinite() })
            columns.first().toLong()
        }
        assertTrue(timestamps.size > 1)
        assertTrue(timestamps.first() >= 0 && timestamps.zipWithNext().all { (first, next) -> next > first })
        assertEquals(timestamps.size, metadata.getInt("event_count"))
        assertEquals(timestamps.first(), metadata.getLong("first_timestamp_ns"))
        assertEquals(timestamps.last(), metadata.getLong("last_timestamp_ns"))
        val durationNs = timestamps.last() - timestamps.first()
        assertEquals(durationNs / 1_000_000, metadata.getLong("duration_ms"))
        return timestamps.size to (timestamps.size - 1) * 1_000_000_000.0 / durationNs
    }

    private fun awaitText(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Не появился элемент $text\n${compose.onRoot().printToString()}", error)
        }
        return compose.onNodeWithText(text)
    }

    private fun tapPermissionButton(id: String) {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = info
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            val button = sequenceOf(root?.packageName?.toString(), "com.android.permissioncontroller")
                .filterNotNull().flatMap { pkg ->
                    root?.findAccessibilityNodeInfosByViewId("$pkg:id/$id").orEmpty().asSequence()
                }.firstOrNull()
            if (button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            SystemClock.sleep(100)
        }
        error("System permission button $id not found")
    }

    private companion object {
        const val TAG = "AutoDiagnosticCaptureQA"
    }
}
