package com.example.autodiagnostic.sensors

import android.content.Context
import java.io.File
import java.io.IOException

internal data class SessionCapturePaths(
    val sessionDirectory: File,
    val audioFile: File,
    val accelerometerFile: File,
    val gyroscopeFile: File,
    val metadataFile: File
) {
    val audioPath: String
        get() = audioFile.absolutePath

    val accelerometerPath: String
        get() = accelerometerFile.absolutePath

    val gyroscopePath: String
        get() = gyroscopeFile.absolutePath

    val metadataPath: String
        get() = metadataFile.absolutePath

    val audioRelativePath: String
        get() = "audio/original_audio.wav"

    val accelerometerRelativePath: String
        get() = "sensors/accelerometer.csv"

    val gyroscopeRelativePath: String
        get() = "sensors/gyroscope.csv"
}

internal object SessionCapturePathsFactory {
    fun create(context: Context, sessionId: String): SessionCapturePaths {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(sessionId.none { it == '/' || it == '\\' }) {
            "sessionId must not contain path separators"
        }

        val sessionsRoot = File(context.filesDir, "sessions")
        val sessionDirectory = File(sessionsRoot, sessionId)
        val audioDirectory = File(sessionDirectory, "audio")
        val sensorsDirectory = File(sessionDirectory, "sensors")

        if (!audioDirectory.exists() && !audioDirectory.mkdirs()) {
            throw IOException("Failed to create audio directory: ${audioDirectory.absolutePath}")
        }
        if (!sensorsDirectory.exists() && !sensorsDirectory.mkdirs()) {
            throw IOException("Failed to create sensors directory: ${sensorsDirectory.absolutePath}")
        }

        return forDirectory(sessionDirectory)
    }

    fun forDirectory(sessionDirectory: File): SessionCapturePaths =
        SessionCapturePaths(
            sessionDirectory = sessionDirectory,
            audioFile = File(sessionDirectory, "audio/original_audio.wav"),
            accelerometerFile = File(sessionDirectory, "sensors/accelerometer.csv"),
            gyroscopeFile = File(sessionDirectory, "sensors/gyroscope.csv"),
            metadataFile = File(sessionDirectory, "session_metadata.json")
        )
}
