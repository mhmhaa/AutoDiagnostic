package com.example.autodiagnostic.sensors

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SignalCaptureFilesTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun wavWriterWritesValidHeaderAndPayload() {
        val file = File(temporaryFolder.root, "original_audio.wav")
        val payload = byteArrayOf(0x01, 0x02, 0x03, 0x04)

        WavWriter(file, sampleRateHz = 48_000).use { writer ->
            writer.writePcm(payload, payload.size)
        }

        val bytes = file.readBytes()
        assertEquals(48, bytes.size)
        assertEquals("RIFF", bytes.decodeToString(0, 4))
        assertEquals(40, readIntLittleEndian(bytes, 4))
        assertEquals("WAVE", bytes.decodeToString(8, 12))
        assertEquals("fmt ", bytes.decodeToString(12, 16))
        assertEquals(16, readIntLittleEndian(bytes, 16))
        assertEquals(1, readShortLittleEndian(bytes, 20))
        assertEquals(1, readShortLittleEndian(bytes, 22))
        assertEquals(48_000, readIntLittleEndian(bytes, 24))
        assertEquals(96_000, readIntLittleEndian(bytes, 28))
        assertEquals(2, readShortLittleEndian(bytes, 32))
        assertEquals(16, readShortLittleEndian(bytes, 34))
        assertEquals("data", bytes.decodeToString(36, 40))
        assertEquals(4, readIntLittleEndian(bytes, 40))
        assertTrue(payload.contentEquals(bytes.copyOfRange(44, 48)))
    }

    @Test
    fun sensorCsvWriterWritesRawEventsAndStats() {
        val file = File(temporaryFolder.root, "accelerometer.csv")

        val stats = SensorCsvWriter(file).use { writer ->
            writer.write(timestampNs = 1_000L, accuracy = 3, x = 1.0, y = 2.5, z = -3.0)
            writer.write(timestampNs = 2_500L, accuracy = 3, x = -1.0, y = 0.0, z = 9.5)
            writer.stats()
        }

        assertEquals(
            listOf(
                "timestamp_ns,accuracy,x,y,z",
                "1000,3,1.0,2.5,-3.0",
                "2500,3,-1.0,0.0,9.5"
            ),
            file.readLines()
        )
        assertEquals(2, stats.eventCount)
        assertEquals(1_000L, stats.firstTimestampNs)
        assertEquals(2_500L, stats.lastTimestampNs)
    }

    @Test
    fun sensorCsvWriterRejectsRepeatedAndReorderedTimestamps() {
        val file = File(temporaryFolder.root, "accelerometer.csv")
        SensorCsvWriter(file).use { writer ->
            writer.write(2_000L, 3, 0.0, 0.0, 9.8)
            for (timestamp in listOf(2_000L, 1_999L)) {
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                    writer.write(timestamp, 3, 0.0, 0.0, 9.8)
                }
            }
            writer.write(2_001L, 3, 0.0, 0.0, 9.8)
            assertEquals(2, writer.stats().eventCount)
        }
        assertEquals(listOf("2000", "2001"), file.readLines().drop(1).map { it.substringBefore(',') })
    }

    @Test
    fun sessionMetadataJsonContainsContractFields() {
        val file = File(temporaryFolder.root, "session_metadata.json")
        val metadata = SessionMetadata(
            schemaVersion = "1.0",
            sessionId = "session-1",
            createdAtUtc = "2026-12-01T10:00:00Z",
            recordingStatus = "completed",
            audio = AudioSessionMetadata(
                path = "audio/original_audio.wav",
                format = "wav",
                codec = "pcm_s16le",
                sampleRateHz = 48_000,
                channelCount = 1,
                bitsPerSample = 16,
                durationMs = 1_000L,
                sampleCount = 48_000L,
                startElapsedRealtimeNanos = 1_000_000_000L,
                complete = true
            ),
            accelerometer = null,
            gyroscope = null,
            device = DeviceSessionMetadata(
                manufacturer = "Google",
                model = "sdk_gphone64_x86_64",
                androidSdkInt = 34,
                androidRelease = "14"
            ),
            synchronization = SynchronizationMetadata(
                timeBase = "elapsedRealtimeNanos+SensorEvent.timestamp_ns",
                sessionStartElapsedRealtimeNanos = 900_000_000L,
                audioStartElapsedRealtimeNanos = 1_000_000_000L,
                accelerometerStartElapsedRealtimeNanos = 1_001_000_000L,
                gyroscopeStartElapsedRealtimeNanos = null,
                audioSampleRateHz = 48_000,
                alignmentStatus = "anchors_only_unverified",
                notes = "test"
            ),
            notes = null,
            warnings = listOf("GYROSCOPE_UNAVAILABLE")
        )

        SessionMetadataJson.write(file, metadata)
        val json = JSONObject(file.readText())

        assertEquals("1.0", json.getString("schema_version"))
        assertEquals("session-1", json.getString("session_id"))
        assertEquals("completed", json.getString("recording_status"))
        assertEquals(48_000, json.getJSONObject("audio").getInt("sample_rate_hz"))
        assertTrue(json.isNull("accelerometer"))
        assertTrue(json.isNull("gyroscope"))
        assertTrue(json.isNull("notes"))
        assertEquals("Google", json.getJSONObject("device").getString("manufacturer"))
        val synchronization = json.getJSONObject("synchronization")
        assertEquals("anchors_only_unverified", synchronization.getString("alignment_status"))
        assertEquals(1_001_000_000L, synchronization.getLong("accelerometer_start_elapsed_realtime_nanos"))
        assertTrue(synchronization.isNull("gyroscope_start_elapsed_realtime_nanos"))
        assertEquals("GYROSCOPE_UNAVAILABLE", json.getJSONArray("warnings").getString(0))
    }

    @Test
    fun sessionCapturePathsUseInternalSessionLayout() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val paths = SessionCapturePathsFactory.create(context, "session-1")

        assertTrue(paths.audioFile.absolutePath.contains("sessions"))
        assertTrue(paths.audioFile.absolutePath.endsWith("original_audio.wav"))
        assertTrue(paths.accelerometerFile.absolutePath.endsWith("accelerometer.csv"))
        assertTrue(paths.gyroscopeFile.absolutePath.endsWith("gyroscope.csv"))
        assertTrue(paths.metadataFile.absolutePath.endsWith("session_metadata.json"))
        assertEquals("audio/original_audio.wav", paths.audioRelativePath)
        assertEquals("sensors/accelerometer.csv", paths.accelerometerRelativePath)
        assertEquals("sensors/gyroscope.csv", paths.gyroscopeRelativePath)

        try {
            SessionCapturePathsFactory.create(context, "bad/session")
            fail("Expected path separator rejection")
        } catch (expected: IllegalArgumentException) {
            assertNotNull(expected.message)
        }
    }

    private fun readIntLittleEndian(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readShortLittleEndian(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }
}
