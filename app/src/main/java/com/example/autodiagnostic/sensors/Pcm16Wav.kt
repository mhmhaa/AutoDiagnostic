package com.example.autodiagnostic.sensors

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal class AudioInputException(val reason: String, message: String) : IOException(message)

internal data class Pcm16WavHeader(val sampleRate: Int, val sampleCount: Long, val dataOffset: Long) {
    val durationMs: Long get() = sampleCount * 1000 / sampleRate
}

internal object Pcm16Wav {
    const val ENCODING = "pcm_s16le"
    const val CONTAINER = "wav"

    fun <T> read(file: File, consume: (RandomAccessFile, Pcm16WavHeader) -> T): T {
        if (!file.isFile) throw AudioInputException("SOURCE_FILE_MISSING", "Файл аудиозаписи отсутствует.")
        try {
            return RandomAccessFile(file, "r").use { wav -> consume(wav, readHeader(wav)) }
        } catch (_: EOFException) {
            throw AudioInputException("SOURCE_FILE_CORRUPTED", "WAV повреждён или сохранён не полностью.")
        }
    }

    private fun readHeader(wav: RandomAccessFile): Pcm16WavHeader {
        if (wav.readInt() != RIFF) unsupportedFormat()
        val riffEnd = 8L + wav.readUnsignedIntLE()
        if (wav.readInt() != WAVE) unsupportedFormat()
        if (riffEnd !in 12..wav.length()) throw EOFException()
        var rate: Int? = null
        while (wav.filePointer + 8 <= riffEnd) {
            val chunk = wav.readInt()
            val length = wav.readUnsignedIntLE()
            val start = wav.filePointer
            val end = start + length
            if (end > riffEnd) throw EOFException()
            if (chunk == FORMAT) {
                if (length < 16) throw EOFException()
                val codec = wav.readUnsignedShortLE()
                val channels = wav.readUnsignedShortLE()
                val sampleRate = wav.readUnsignedIntLE()
                val bytesPerSecond = wav.readUnsignedIntLE()
                val blockLength = wav.readUnsignedShortLE()
                val bits = wav.readUnsignedShortLE()
                if (codec != 1 || channels != 1 || blockLength != 2 || bits != 16 ||
                    sampleRate !in 16_000L..192_000L || bytesPerSecond != 2 * sampleRate
                ) unsupportedFormat()
                rate = sampleRate.toInt()
            } else if (chunk == DATA) {
                val sampleRate = rate ?: throw EOFException()
                if (length % 2 != 0L) throw EOFException()
                return Pcm16WavHeader(sampleRate, length / 2, start)
            }
            wav.seek(end + (length and 1L))
        }
        throw EOFException()
    }

    private fun RandomAccessFile.readUnsignedIntLE(): Long =
        Integer.toUnsignedLong(Integer.reverseBytes(readInt()))

    private fun RandomAccessFile.readUnsignedShortLE(): Int =
        java.lang.Short.toUnsignedInt(java.lang.Short.reverseBytes(readShort()))

    private fun unsupportedFormat(): Nothing =
        throw AudioInputException("UNSUPPORTED_AUDIO_FORMAT", "Требуется моно WAV PCM16 с частотой от 16 до 192 кГц.")

    private const val RIFF = 0x52494646
    private const val WAVE = 0x57415645
    private const val FORMAT = 0x666d7420
    private const val DATA = 0x64617461
}
