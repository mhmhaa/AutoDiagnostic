package com.example.autodiagnostic.sensors

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal data class AudioSessionMetadata(
    val path: String,
    val format: String,
    val codec: String,
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val durationMs: Long,
    val sampleCount: Long,
    val startElapsedRealtimeNanos: Long?,
    val complete: Boolean
)

internal data class SensorSessionMetadata(
    val path: String,
    val sensorName: String,
    val unit: String,
    val requestedDelayUs: Int,
    val eventCount: Int,
    val invalidEventCount: Int,
    val firstTimestampNs: Long?,
    val lastTimestampNs: Long?,
    val durationMs: Long?,
    val startElapsedRealtimeNanos: Long?,
    val complete: Boolean,
    val available: Boolean
)

internal data class DeviceSessionMetadata(
    val manufacturer: String,
    val model: String,
    val androidSdkInt: Int,
    val androidRelease: String
)

internal data class SynchronizationMetadata(
    val timeBase: String,
    val sessionStartElapsedRealtimeNanos: Long?,
    val audioStartElapsedRealtimeNanos: Long?,
    val accelerometerStartElapsedRealtimeNanos: Long?,
    val gyroscopeStartElapsedRealtimeNanos: Long?,
    val audioSampleRateHz: Int?,
    val alignmentStatus: String,
    val notes: String
)

internal data class SessionMetadata(
    val schemaVersion: String,
    val sessionId: String,
    val createdAtUtc: String,
    val recordingStatus: String,
    val audio: AudioSessionMetadata?,
    val accelerometer: SensorSessionMetadata?,
    val gyroscope: SensorSessionMetadata?,
    val device: DeviceSessionMetadata,
    val synchronization: SynchronizationMetadata,
    val notes: String?,
    val warnings: List<String>
)

internal object SessionMetadataJson {
    fun write(file: File, metadata: SessionMetadata) {
        file.writeText(toJson(metadata), Charsets.UTF_8)
    }

    fun toJson(metadata: SessionMetadata): String {
        val root = JSONObject()
        root.put("schema_version", metadata.schemaVersion)
        root.put("session_id", metadata.sessionId)
        root.put("created_at_utc", metadata.createdAtUtc)
        root.put("recording_status", metadata.recordingStatus)
        root.put("audio", metadata.audio?.let(::audioToJson) ?: JSONObject.NULL)
        root.put("accelerometer", metadata.accelerometer?.let(::sensorToJson) ?: JSONObject.NULL)
        root.put("gyroscope", metadata.gyroscope?.let(::sensorToJson) ?: JSONObject.NULL)
        root.put("device", deviceToJson(metadata.device))
        root.put("synchronization", synchronizationToJson(metadata.synchronization))
        root.put("notes", metadata.notes ?: JSONObject.NULL)
        root.put("warnings", JSONArray().apply { metadata.warnings.forEach { put(it) } })
        return root.toString(2)
    }

    private fun audioToJson(audio: AudioSessionMetadata): JSONObject {
        return JSONObject()
            .put("path", audio.path)
            .put("format", audio.format)
            .put("codec", audio.codec)
            .put("sample_rate_hz", audio.sampleRateHz)
            .put("channel_count", audio.channelCount)
            .put("bits_per_sample", audio.bitsPerSample)
            .put("duration_ms", audio.durationMs)
            .put("sample_count", audio.sampleCount)
            .put("start_elapsed_realtime_nanos", audio.startElapsedRealtimeNanos ?: JSONObject.NULL)
            .put("complete", audio.complete)
    }

    private fun sensorToJson(sensor: SensorSessionMetadata): JSONObject {
        return JSONObject()
            .put("path", sensor.path)
            .put("sensor_name", sensor.sensorName)
            .put("unit", sensor.unit)
            .put("requested_delay_us", sensor.requestedDelayUs)
            .put("event_count", sensor.eventCount)
            .put("invalid_event_count", sensor.invalidEventCount)
            .put("first_timestamp_ns", sensor.firstTimestampNs ?: JSONObject.NULL)
            .put("last_timestamp_ns", sensor.lastTimestampNs ?: JSONObject.NULL)
            .put("duration_ms", sensor.durationMs ?: JSONObject.NULL)
            .put("start_elapsed_realtime_nanos", sensor.startElapsedRealtimeNanos ?: JSONObject.NULL)
            .put("complete", sensor.complete)
            .put("available", sensor.available)
    }

    private fun synchronizationToJson(synchronization: SynchronizationMetadata): JSONObject {
        return JSONObject()
            .put("time_base", synchronization.timeBase)
            .put(
                "session_start_elapsed_realtime_nanos",
                synchronization.sessionStartElapsedRealtimeNanos ?: JSONObject.NULL
            )
            .put(
                "audio_start_elapsed_realtime_nanos",
                synchronization.audioStartElapsedRealtimeNanos ?: JSONObject.NULL
            )
            .put(
                "accelerometer_start_elapsed_realtime_nanos",
                synchronization.accelerometerStartElapsedRealtimeNanos ?: JSONObject.NULL
            )
            .put(
                "gyroscope_start_elapsed_realtime_nanos",
                synchronization.gyroscopeStartElapsedRealtimeNanos ?: JSONObject.NULL
            )
            .put("audio_sample_rate_hz", synchronization.audioSampleRateHz ?: JSONObject.NULL)
            .put("alignment_status", synchronization.alignmentStatus)
            .put("notes", synchronization.notes)
    }

    private fun deviceToJson(device: DeviceSessionMetadata): JSONObject {
        return JSONObject()
            .put("manufacturer", device.manufacturer)
            .put("model", device.model)
            .put("android_sdk_int", device.androidSdkInt)
            .put("android_release", device.androidRelease)
    }
}
