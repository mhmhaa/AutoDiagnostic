package com.example.autodiagnostic.sensors

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Writes a minimal PCM 16-bit little-endian mono WAV file.
 *
 * The header is written with placeholder sizes first and patched on [close]
 * after the actual PCM payload size is known.
 */
internal class WavWriter(
    private val file: File,
    private val sampleRateHz: Int
) : Closeable {
    private val randomAccessFile = RandomAccessFile(file, "rw")
    private var dataBytes = 0L

    init {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        randomAccessFile.setLength(0)
        writeHeader(dataBytes)
    }

    @Synchronized
    fun writePcm(bytes: ByteArray, length: Int) {
        require(length >= 0 && length <= bytes.size) { "Invalid PCM length" }
        if (length == 0) return
        randomAccessFile.seek(randomAccessFile.length())
        randomAccessFile.write(bytes, 0, length)
        dataBytes += length
    }

    @Synchronized
    override fun close() {
        if (dataBytes > Int.MAX_VALUE - RIFF_CHUNK_SIZE_BASE) {
            throw IOException("WAV payload is too large for 32-bit RIFF sizes")
        }
        writeHeader(dataBytes)
        randomAccessFile.close()
    }

    private fun writeHeader(dataSize: Long) {
        randomAccessFile.seek(0)
        randomAccessFile.writeBytes("RIFF")
        writeIntLittleEndian(RIFF_CHUNK_SIZE_BASE + dataSize)
        randomAccessFile.writeBytes("WAVE")

        randomAccessFile.writeBytes("fmt ")
        writeIntLittleEndian(FMT_CHUNK_SIZE.toLong())
        writeShortLittleEndian(PCM_AUDIO_FORMAT.toLong())
        writeShortLittleEndian(CHANNEL_COUNT.toLong())
        writeIntLittleEndian(sampleRateHz.toLong())
        writeIntLittleEndian((sampleRateHz * CHANNEL_COUNT * BITS_PER_SAMPLE / 8).toLong())
        writeShortLittleEndian((CHANNEL_COUNT * BITS_PER_SAMPLE / 8).toLong())
        writeShortLittleEndian(BITS_PER_SAMPLE.toLong())

        randomAccessFile.writeBytes("data")
        writeIntLittleEndian(dataSize)
    }

    private fun writeIntLittleEndian(value: Long) {
        randomAccessFile.write(((value shr 0) and 0xFFL).toInt())
        randomAccessFile.write(((value shr 8) and 0xFFL).toInt())
        randomAccessFile.write(((value shr 16) and 0xFFL).toInt())
        randomAccessFile.write(((value shr 24) and 0xFFL).toInt())
    }

    private fun writeShortLittleEndian(value: Long) {
        randomAccessFile.write(((value shr 0) and 0xFFL).toInt())
        randomAccessFile.write(((value shr 8) and 0xFFL).toInt())
    }

    private companion object {
        const val RIFF_HEADER_SIZE = 44L
        const val RIFF_CHUNK_SIZE_BASE = 36L
        const val FMT_CHUNK_SIZE = 16
        const val PCM_AUDIO_FORMAT = 1
        const val CHANNEL_COUNT = 1
        const val BITS_PER_SAMPLE = 16
    }
}
