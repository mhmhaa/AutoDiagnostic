package com.example.autodiagnostic.sensors

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.example.autodiagnostic.domain.model.OperationResult
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal data class InertialCaptureInfo(
    val accelerometerSensorName: String,
    val gyroscopeSensorName: String?,
    val requestedDelayUs: Int,
    val startElapsedRealtimeNanos: Long,
    val gyroscopeSensorPresent: Boolean,
    val warnings: List<String>
)

internal data class InertialCaptureResult(
    val accelerometerSensorName: String,
    val gyroscopeSensorName: String?,
    val requestedDelayUs: Int,
    val startElapsedRealtimeNanos: Long,
    val accelerometer: SensorStreamStats,
    val gyroscope: SensorStreamStats?,
    val accelerometerInvalidEventCount: Int,
    val gyroscopeInvalidEventCount: Int,
    val gyroscopeSensorPresent: Boolean,
    val complete: Boolean,
    val warnings: List<String>
)

/**
 * Captures accelerometer and optional gyroscope events through [SensorManager].
 *
 * Samples are written to CSV with the raw Android sensor timestamp. The actual
 * event rate is not assumed: only delivered events are stored.
 */
internal class InertialSensorRecorder(
    private val sensorManager: SensorManager?,
    private val accelerometer: Sensor?,
    private val gyroscope: Sensor?,
    private val accelerometerFile: File,
    private val gyroscopeFile: File
) {
    private val accelerometerInvalidEvents = AtomicInteger(0)
    private val gyroscopeInvalidEvents = AtomicInteger(0)

    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var accelerometerWriter: SensorCsvWriter? = null
    private var gyroscopeWriter: SensorCsvWriter? = null
    private var accelerometerListener: SensorEventListener? = null
    private var gyroscopeListener: SensorEventListener? = null

    private var accelerometerSensorName: String = ""
    private var gyroscopeSensorName: String? = null
    private var startElapsedRealtimeNanos: Long = 0L
    private var gyroscopeSensorPresent: Boolean = false
    private var startWarnings: List<String> = emptyList()

    @Volatile
    private var running = false
    private val writeFailed = AtomicBoolean()

    fun start(): OperationResult<InertialCaptureInfo> {
        if (running) {
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_IN_PROGRESS,
                message = "Inertial capture is already running"
            )
        }
        val manager = sensorManager
            ?: return OperationResult.Failure(REASON_SENSOR_UNAVAILABLE, "SensorManager is unavailable")
        val accelSensor = accelerometer
            ?: return OperationResult.Failure(REASON_SENSOR_UNAVAILABLE, "Accelerometer is unavailable")

        val warnings = mutableListOf<String>()
        accelerometerInvalidEvents.set(0)
        gyroscopeInvalidEvents.set(0)
        writeFailed.set(false)

        try {
            val accelWriter = SensorCsvWriter(accelerometerFile)
            this.accelerometerWriter = accelWriter

            var gyroWriter: SensorCsvWriter? = null
            if (gyroscope != null) {
                gyroWriter = SensorCsvWriter(gyroscopeFile)
                this.gyroscopeWriter = gyroWriter
            }

            val thread = HandlerThread(THREAD_NAME).apply { start() }
            this.handlerThread = thread
            this.handler = Handler(thread.looper)

            val accelListener = createListener(accelWriter, accelerometerInvalidEvents)
            this.accelerometerListener = accelListener

            if (!manager.registerListener(
                    accelListener,
                    accelSensor,
                    REQUESTED_DELAY_US,
                    this.handler
                )
            ) {
                cleanupAfterStartFailure()
                return OperationResult.Failure(
                    reasonCode = REASON_RECORDING_FAILED,
                    message = "Failed to register accelerometer listener"
                )
            }

            var gyroRegistered = false
            if (gyroscope != null && gyroWriter != null) {
                val gyroListener = createListener(gyroWriter, gyroscopeInvalidEvents)
                this.gyroscopeListener = gyroListener
                if (manager.registerListener(
                        gyroListener,
                        gyroscope,
                        REQUESTED_DELAY_US,
                        this.handler
                    )
                ) {
                    gyroRegistered = true
                } else {
                    warnings.add(WARNING_GYROSCOPE_UNAVAILABLE)
                    closeWriterQuietly(gyroWriter)
                    this.gyroscopeWriter = null
                    this.gyroscopeListener = null
                    gyroscopeFile.delete()
                }
            }

            running = true
            accelerometerSensorName = accelSensor.name
            gyroscopeSensorName = if (gyroRegistered) gyroscope?.name else null
            gyroscopeSensorPresent = gyroRegistered
            startElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            startWarnings = warnings.toList()

            return OperationResult.Success(
                InertialCaptureInfo(
                    accelerometerSensorName = accelerometerSensorName,
                    gyroscopeSensorName = gyroscopeSensorName,
                    requestedDelayUs = REQUESTED_DELAY_US,
                    startElapsedRealtimeNanos = startElapsedRealtimeNanos,
                    gyroscopeSensorPresent = gyroscopeSensorPresent,
                    warnings = startWarnings
                )
            )
        } catch (exception: Exception) {
            cleanupAfterStartFailure()
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_FAILED,
                message = "Failed to start inertial capture: ${exception.message}"
            )
        }
    }

    fun stop(): OperationResult<InertialCaptureResult> {
        if (!running) {
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_INTERRUPTED,
                message = "Inertial capture is not running"
            )
        }
        running = false

        try {
            sensorManager?.unregisterListener(accelerometerListener)
        } catch (_: Exception) {
            // Listener may already be unregistered.
        }
        try {
            sensorManager?.unregisterListener(gyroscopeListener)
        } catch (_: Exception) {
            // Listener may already be unregistered.
        }
        shutdownHandlerThread()

        val accelStats = accelerometerWriter?.stats()
            ?: return OperationResult.Failure(
                reasonCode = REASON_RECORDING_FAILED,
                message = "Accelerometer writer is unavailable"
            )
        val gyroStats = gyroscopeWriter?.stats()
        val accelInvalid = accelerometerInvalidEvents.get()
        val gyroInvalid = gyroscopeInvalidEvents.get()

        val accelClosed = closeWriterQuietly(accelerometerWriter)
        val gyroClosed = closeWriterQuietly(gyroscopeWriter)
        val complete = accelClosed && gyroClosed && !writeFailed.get()

        val result = InertialCaptureResult(
            accelerometerSensorName = accelerometerSensorName,
            gyroscopeSensorName = gyroscopeSensorName,
            requestedDelayUs = REQUESTED_DELAY_US,
            startElapsedRealtimeNanos = startElapsedRealtimeNanos,
            accelerometer = accelStats,
            gyroscope = gyroStats,
            accelerometerInvalidEventCount = accelInvalid,
            gyroscopeInvalidEventCount = gyroInvalid,
            gyroscopeSensorPresent = gyroscopeSensorPresent,
            complete = complete,
            warnings = startWarnings
        )

        clearActiveState()
        return OperationResult.Success(result)
    }

    private fun createListener(
        writer: SensorCsvWriter,
        invalidEvents: AtomicInteger
    ): SensorEventListener {
        return object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (writeFailed.get()) return
                val values = event.values
                if (values.size < REQUIRED_VALUE_COUNT ||
                    event.timestamp < 0L ||
                    values[0].isNaN() || values[0].isInfinite() ||
                    values[1].isNaN() || values[1].isInfinite() ||
                    values[2].isNaN() || values[2].isInfinite()
                ) {
                    invalidEvents.incrementAndGet()
                    return
                }
                try {
                    writer.write(
                        timestampNs = event.timestamp,
                        accuracy = event.accuracy,
                        x = values[0].toDouble(),
                        y = values[1].toDouble(),
                        z = values[2].toDouble()
                    )
                } catch (_: IllegalArgumentException) {
                    invalidEvents.incrementAndGet()
                } catch (_: IOException) {
                    writeFailed.set(true)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
    }

    private fun cleanupAfterStartFailure() {
        try {
            sensorManager?.unregisterListener(accelerometerListener)
        } catch (_: Exception) {
        }
        try {
            sensorManager?.unregisterListener(gyroscopeListener)
        } catch (_: Exception) {
        }
        shutdownHandlerThread()
        closeWriterQuietly(accelerometerWriter)
        closeWriterQuietly(gyroscopeWriter)
        accelerometerFile.delete()
        gyroscopeFile.delete()
        clearActiveState()
    }

    private fun shutdownHandlerThread() {
        val thread = handlerThread
        handlerThread = null
        handler = null
        if (thread == null) return
        try {
            thread.quitSafely()
        } catch (_: Exception) {
        }
        try {
            thread.join(THREAD_JOIN_TIMEOUT_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun closeWriterQuietly(writer: SensorCsvWriter?): Boolean {
        return try {
            writer?.close()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun clearActiveState() {
        accelerometerWriter = null
        gyroscopeWriter = null
        accelerometerListener = null
        gyroscopeListener = null
        accelerometerSensorName = ""
        gyroscopeSensorName = null
        startElapsedRealtimeNanos = 0L
        gyroscopeSensorPresent = false
        startWarnings = emptyList()
        accelerometerInvalidEvents.set(0)
        gyroscopeInvalidEvents.set(0)
    }

    private companion object {
        const val THREAD_NAME = "AutoDiagnosticSensorCapture"
        // Android limits ordinary listener registration to 200 Hz.
        const val REQUESTED_DELAY_US = 5_000
        const val THREAD_JOIN_TIMEOUT_MS = 200L
        const val REQUIRED_VALUE_COUNT = 3
        const val WARNING_GYROSCOPE_UNAVAILABLE = "GYROSCOPE_UNAVAILABLE"
        const val REASON_SENSOR_UNAVAILABLE = "SENSOR_UNAVAILABLE"
        const val REASON_RECORDING_IN_PROGRESS = "RECORDING_IN_PROGRESS"
        const val REASON_RECORDING_INTERRUPTED = "RECORDING_INTERRUPTED"
        const val REASON_RECORDING_FAILED = "RECORDING_FAILED"
    }
}
