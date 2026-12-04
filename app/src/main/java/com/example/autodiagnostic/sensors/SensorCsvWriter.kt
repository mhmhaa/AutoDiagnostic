package com.example.autodiagnostic.sensors

import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

internal data class SensorStreamStats(
    val eventCount: Int,
    val firstTimestampNs: Long?,
    val lastTimestampNs: Long?
)

/**
 * Writes inertial sensor samples as CSV.
 *
 * [timestampNs] is the raw Android [android.hardware.SensorEvent.timestamp]
 * value. It is stored unchanged so preprocessing can choose the time base.
 */
internal class SensorCsvWriter(file: File) : Closeable {
    private val writer = BufferedWriter(
        OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8)
    )
    private var eventCount = 0
    private var firstTimestampNs: Long? = null
    private var lastTimestampNs: Long? = null

    init {
        writer.write("timestamp_ns,accuracy,x,y,z\n")
    }

    @Synchronized
    fun write(timestampNs: Long, accuracy: Int, x: Double, y: Double, z: Double) {
        require(timestampNs >= 0L) { "timestampNs must not be negative" }
        require(lastTimestampNs?.let { timestampNs > it } != false) { "Sensor timestamp must increase" }
        require(!x.isNaN() && !x.isInfinite() && !y.isNaN() && !y.isInfinite() && !z.isNaN() && !z.isInfinite()) {
            "Sensor values must be finite"
        }

        writer.write("$timestampNs,$accuracy,$x,$y,$z\n")

        eventCount += 1
        if (firstTimestampNs == null) firstTimestampNs = timestampNs
        lastTimestampNs = timestampNs
        if (eventCount % FLUSH_INTERVAL == 0) writer.flush()
    }

    fun stats(): SensorStreamStats = SensorStreamStats(
        eventCount = eventCount,
        firstTimestampNs = firstTimestampNs,
        lastTimestampNs = lastTimestampNs
    )

    @Synchronized
    override fun close() {
        writer.flush()
        writer.close()
    }

    private companion object {
        const val FLUSH_INTERVAL = 64
    }
}
