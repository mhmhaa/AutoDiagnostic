package com.example.autodiagnostic.sensors

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.example.autodiagnostic.domain.model.OperationResult
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class AudioCaptureInfo(
    val sampleRateHz: Int,
    val channelCount: Int,
    val encoding: String,
    val container: String,
    val bitsPerSample: Int,
    val startElapsedRealtimeNanos: Long,
    val bufferSizeBytes: Int,
    val minBufferSizeBytes: Int
)

internal data class AudioCaptureResult(
    val sampleRateHz: Int,
    val channelCount: Int,
    val encoding: String,
    val container: String,
    val bitsPerSample: Int,
    val startElapsedRealtimeNanos: Long,
    val endElapsedRealtimeNanos: Long,
    val durationMs: Long,
    val sampleCount: Long,
    val pcmBytesWritten: Long,
    val complete: Boolean,
    val failureReason: String?,
    val bufferSizeBytes: Int,
    val minBufferSizeBytes: Int
)

/**
 * Records microphone audio as PCM 16-bit little-endian mono WAV.
 *
 * The sample rate is taken from the Android audio policy property and verified
 * with [AudioRecord.getMinBufferSize]. No fallback sample rate is assumed.
 */
internal class AudioRecorder(
    context: Context,
    private val outputFile: File
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var job: Job? = null
    private var audioRecord: AudioRecord? = null
    private var wavWriter: WavWriter? = null

    private var sampleRateHz = 0
    private var bufferSizeBytes = 0
    private var minBufferSizeBytes = 0

    @Volatile
    private var running = false

    @Volatile
    private var pcmBytesWritten = 0L

    @Volatile
    private var failureReason: String? = null

    @Volatile
    private var startElapsedRealtimeNanos = 0L

    fun start(): OperationResult<AudioCaptureInfo> {
        if (running) {
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_IN_PROGRESS,
                message = "Audio capture is already running"
            )
        }

        val sampleRate = resolveSampleRate()
            ?: return OperationResult.Failure(
                reasonCode = REASON_UNSUPPORTED_AUDIO_FORMAT,
                message = "No supported audio sample rate is available"
            )
        val minBufferSize = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferSize == AudioRecord.ERROR_BAD_VALUE || minBufferSize <= 0) {
            return OperationResult.Failure(
                reasonCode = REASON_UNSUPPORTED_AUDIO_FORMAT,
                message = "AudioRecord does not support PCM16 mono at $sampleRate Hz"
            )
        }

        var bufferSize = maxOf(minBufferSize, MIN_CAPTURE_BUFFER_BYTES)
        if (bufferSize % BYTES_PER_SAMPLE != 0) bufferSize += 1

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (exception: Exception) {
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_FAILED,
                message = "Failed to create AudioRecord: ${exception.message}"
            )
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_FAILED,
                message = "AudioRecord failed to initialize"
            )
        }

        val actualSampleRate = record.sampleRate
        if (actualSampleRate <= 0 || record.channelCount != CHANNEL_COUNT ||
            record.audioFormat != AudioFormat.ENCODING_PCM_16BIT
        ) {
            record.release()
            return OperationResult.Failure(
                reasonCode = REASON_UNSUPPORTED_AUDIO_FORMAT,
                message = "Устройство не предоставило поддерживаемый вход PCM16 моно."
            )
        }
        val writer = try {
            WavWriter(outputFile, actualSampleRate)
        } catch (exception: Exception) {
            record.release()
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_FAILED,
                message = "Failed to create WAV file: ${exception.message}"
            )
        }

        try {
            record.startRecording()
        } catch (exception: Exception) {
            writer.close()
            record.release()
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_FAILED,
                message = "Failed to start AudioRecord: ${exception.message}"
            )
        }

        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            writer.close()
            record.release()
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_FAILED,
                message = "AudioRecord did not enter recording state"
            )
        }

        sampleRateHz = actualSampleRate
        minBufferSizeBytes = minBufferSize
        bufferSizeBytes = bufferSize
        pcmBytesWritten = 0L
        failureReason = null
        startElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        running = true

        this.audioRecord = record
        this.wavWriter = writer
        val readBuffer = ByteArray(bufferSize)
        job = scope.launch {
            captureLoop(record, writer, readBuffer)
        }

        return OperationResult.Success(
            AudioCaptureInfo(
                sampleRateHz = actualSampleRate,
                channelCount = CHANNEL_COUNT,
                encoding = ENCODING_PCM_S16LE,
                container = CONTAINER_WAV,
                bitsPerSample = BITS_PER_SAMPLE,
                startElapsedRealtimeNanos = startElapsedRealtimeNanos,
                bufferSizeBytes = bufferSize,
                minBufferSizeBytes = minBufferSize
            )
        )
    }

    suspend fun stop(): OperationResult<AudioCaptureResult> {
        val record = audioRecord
        if (record == null) {
            return OperationResult.Failure(
                reasonCode = REASON_RECORDING_INTERRUPTED,
                message = "Audio capture is not running"
            )
        }
        running = false

        try {
            record.stop()
        } catch (exception: Exception) {
            failureReason = failureReason ?: "AudioRecord.stop failed: ${exception.message}"
        }

        val captureJob = job
        if (captureJob != null) {
            val finished = withTimeoutOrNull(STOP_TIMEOUT_MS) { captureJob.join() } != null
            if (!finished) {
                captureJob.cancel()
                failureReason = failureReason ?: "Audio capture did not stop cleanly"
            }
        }

        try {
            wavWriter?.close()
        } catch (exception: Exception) {
            failureReason = failureReason ?: "Failed to finalize WAV file: ${exception.message}"
        }

        try {
            record.release()
        } catch (_: Exception) {
        }

        val endElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        val durationMs = if (startElapsedRealtimeNanos > 0L) {
            ((endElapsedRealtimeNanos - startElapsedRealtimeNanos) / NANOS_PER_MILLI).coerceAtLeast(0L)
        } else {
            0L
        }
        val sampleCount = pcmBytesWritten / BYTES_PER_SAMPLE
        val complete = failureReason == null && sampleCount > 0L

        val result = AudioCaptureResult(
            sampleRateHz = sampleRateHz,
            channelCount = CHANNEL_COUNT,
            encoding = ENCODING_PCM_S16LE,
            container = CONTAINER_WAV,
            bitsPerSample = BITS_PER_SAMPLE,
            startElapsedRealtimeNanos = startElapsedRealtimeNanos,
            endElapsedRealtimeNanos = endElapsedRealtimeNanos,
            durationMs = durationMs,
            sampleCount = sampleCount,
            pcmBytesWritten = pcmBytesWritten,
            complete = complete,
            failureReason = failureReason,
            bufferSizeBytes = bufferSizeBytes,
            minBufferSizeBytes = minBufferSizeBytes
        )

        audioRecord = null
        wavWriter = null
        job = null
        scope.cancel()
        return OperationResult.Success(result)
    }

    private fun captureLoop(record: AudioRecord, writer: WavWriter, readBuffer: ByteArray) {
        try {
            while (running) {
                val read = record.read(readBuffer, 0, readBuffer.size)
                if (read > 0) {
                    val alignedLength = read - (read % BYTES_PER_SAMPLE)
                    if (alignedLength > 0) {
                        writer.writePcm(readBuffer, alignedLength)
                        pcmBytesWritten += alignedLength
                    }
                } else if (read < 0 && running) {
                    failureReason = "AudioRecord.read failed with code $read"
                    running = false
                }
            }
        } catch (exception: IOException) {
            failureReason = "Audio file write failed: ${exception.message}"
            running = false
        } catch (exception: Exception) {
            if (running) failureReason = "Audio capture failed: ${exception.message}"
            running = false
        }
    }

    private fun resolveSampleRate(): Int? {
        val propertyRate = audioManager
            ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
        if (propertyRate != null && propertyRate > 0 && isSampleRateSupported(propertyRate)) {
            return propertyRate
        }
        return null
    }

    private fun isSampleRateSupported(sampleRate: Int): Boolean {
        val minBufferSize = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        return minBufferSize != AudioRecord.ERROR_BAD_VALUE && minBufferSize > 0
    }

    private companion object {
        const val CHANNEL_COUNT = 1
        const val BITS_PER_SAMPLE = 16
        const val BYTES_PER_SAMPLE = 2
        const val ENCODING_PCM_S16LE = "pcm_s16le"
        const val CONTAINER_WAV = "wav"
        const val MIN_CAPTURE_BUFFER_BYTES = 4096
        const val STOP_TIMEOUT_MS = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L
        const val REASON_RECORDING_IN_PROGRESS = "RECORDING_IN_PROGRESS"
        const val REASON_RECORDING_INTERRUPTED = "RECORDING_INTERRUPTED"
        const val REASON_RECORDING_FAILED = "RECORDING_FAILED"
        const val REASON_UNSUPPORTED_AUDIO_FORMAT = "UNSUPPORTED_AUDIO_FORMAT"
    }
}
