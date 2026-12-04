package com.example.autodiagnostic.ml

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

internal class AudioInputException(val reason: String, message: String) : IOException(message)

internal object AcousticFrontend {
    const val VERSION = "acoustic-spectrum-v1"
    const val SAMPLE_RATE = 16_000
    const val PCM16_SCALE = 32_768
    const val FFT_SIZE = 1024
    const val HOP = 512
    const val LOG_FLOOR = 1e-8
    const val CLIP_FRACTION = 0.01
    private const val MIN_CENTERED_RMS = 0.005
    const val FEATURE_COUNT = 56
    private const val MAX_SOURCE_RATE = 192_000
    private const val RESAMPLE_RADIUS = 16
    private val hann = DoubleArray(FFT_SIZE) { 0.5 - 0.5 * cos(2 * PI * it / (FFT_SIZE - 1)) }

    fun extract(file: File, bandEdges: IntArray): FloatArray {
        val (sampleRate, windows) = readWindows(file, listOf(2))
        return extractWindow(sampleRate, windows.single(), bandEdges)
    }

    fun extractThree(file: File, bandEdges: IntArray): List<FloatArray> {
        val (sampleRate, windows) = readWindows(file, listOf(2, 1, 3))
        var firstFailure: AudioInputException? = null
        val accepted = windows.mapNotNull { window ->
            try {
                extractWindow(sampleRate, window, bandEdges)
            } catch (error: AudioInputException) {
                if (firstFailure == null) firstFailure = error
                null
            }
        }
        if (accepted.isEmpty()) throw checkNotNull(firstFailure)
        return accepted
    }

    private fun extractWindow(sampleRate: Int, pcm: ShortArray, bandEdges: IntArray): FloatArray {
        if (pcm.all { it == pcm.first() }) {
            throw AudioInputException("SIGNAL_EMPTY", "В центральном фрагменте нет изменяющегося сигнала.")
        }
        val clipped = pcm.count { it == Short.MIN_VALUE || it == Short.MAX_VALUE }
        if (clipped.toDouble() / pcm.size >= CLIP_FRACTION) {
            throw AudioInputException("SIGNAL_QUALITY_INSUFFICIENT", "Звук перегружен. Повтори запись.")
        }
        val samples = DoubleArray(pcm.size) { pcm[it].toDouble() / PCM16_SCALE }
        val mean = samples.average()
        val meanSquare = samples.sumOf { (it - mean) * (it - mean) } / samples.size
        if (meanSquare < MIN_CENTERED_RMS * MIN_CENTERED_RMS) {
            throw AudioInputException("SIGNAL_TOO_QUIET", "Уровень звука слишком низкий для анализа.")
        }
        val normalized = if (sampleRate == SAMPLE_RATE) samples else downsample(samples, sampleRate)
        return spectralFeatures(normalized, bandEdges)
    }

    private fun readWindows(file: File, quarters: List<Int>): Pair<Int, List<ShortArray>> {
        if (!file.isFile) throw AudioInputException("SOURCE_FILE_MISSING", "Файл аудиозаписи отсутствует.")
        try {
            RandomAccessFile(file, "r").use { wav ->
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
                            sampleRate !in SAMPLE_RATE.toLong()..MAX_SOURCE_RATE.toLong() ||
                            bytesPerSecond != 2 * sampleRate
                        ) unsupportedFormat()
                        rate = sampleRate.toInt()
                    } else if (chunk == DATA) {
                        val sampleRate = rate ?: throw EOFException()
                        if (length % 2 != 0L) throw EOFException()
                        val samples = length / 2
                        if (samples < sampleRate) {
                            throw AudioInputException("SIGNAL_QUALITY_INSUFFICIENT", "Нужна запись длиной не менее секунды.")
                        }
                        val bytes = ByteArray(2 * sampleRate)
                        val offsets = quarters.map { (samples - sampleRate) * it / 4 }.distinct()
                        return sampleRate to offsets.map { offset ->
                            wav.seek(start + 2 * offset)
                            wav.readFully(bytes)
                            val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            ShortArray(sampleRate).also { shorts.get(it) }
                        }
                    }
                    wav.seek(end + (length and 1L))
                }
                throw EOFException()
            }
        } catch (_: EOFException) {
            throw AudioInputException("SOURCE_FILE_CORRUPTED", "WAV повреждён или сохранён не полностью.")
        }
    }

    // Low-pass before reducing the sample rate; reuse coefficients for recurring sample phases.
    private fun downsample(samples: DoubleArray, sourceRate: Int): DoubleArray {
        val ratio = sourceRate.toDouble() / SAMPLE_RATE
        val radius = ceil(RESAMPLE_RADIUS * ratio).toInt()
        val cutoff = 0.5 / ratio
        val kernels = mutableMapOf<Int, DoubleArray>()
        return DoubleArray(SAMPLE_RATE) { index ->
            val position = index.toLong() * sourceRate
            val sourceIndex = (position / SAMPLE_RATE).toInt()
            val phase = (position % SAMPLE_RATE).toInt()
            val kernel = kernels[phase] ?: run {
                val fraction = phase.toDouble() / SAMPLE_RATE
                val weights = DoubleArray(2 * radius) { tap ->
                    val distance = tap - radius + 1 - fraction
                    val angle = 2 * PI * cutoff * distance
                    val sinc = if (angle == 0.0) 1.0 else sin(angle) / angle
                    sinc * (0.5 + 0.5 * cos(PI * distance / radius))
                }
                val sum = weights.sum()
                for (tap in weights.indices) weights[tap] /= sum
                if (kernels.size < 256) kernels[phase] = weights
                weights
            }
            var value = 0.0
            for (tap in kernel.indices) {
                val neighbor = (sourceIndex + tap - radius + 1).coerceIn(samples.indices)
                value += kernel[tap] * samples[neighbor]
            }
            value
        }
    }

    private fun spectralFeatures(samples: DoubleArray, edges: IntArray): FloatArray {
        val bandCount = edges.size - 1
        val real = DoubleArray(FFT_SIZE)
        val imaginary = DoubleArray(FFT_SIZE)
        val powers = DoubleArray(bandCount)
        val frameCount = (samples.size - FFT_SIZE) / HOP + 1
        val means = DoubleArray(bandCount)
        val sumsOfSquares = DoubleArray(bandCount)
        for (frame in 0 until frameCount) {
            val start = frame * HOP
            var mean = 0.0
            for (i in real.indices) mean += samples[start + i]
            mean /= FFT_SIZE
            for (i in real.indices) real[i] = (samples[start + i] - mean) * hann[i]
            imaginary.fill(0.0)
            fft(real, imaginary)
            for (band in powers.indices) {
                var power = 0.0
                for (bin in edges[band] until edges[band + 1]) {
                    power += real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
                }
                powers[band] = power
            }
            val total = powers.sum()
            for (band in powers.indices) {
                val relative = if (total > 0) powers[band] / total else 0.0
                val logged = ln(relative.coerceAtLeast(LOG_FLOOR))
                val delta = logged - means[band]
                means[band] += delta / (frame + 1)
                sumsOfSquares[band] += delta * (logged - means[band])
            }
        }
        return FloatArray(2 * bandCount) {
            if (it < bandCount) means[it].toFloat()
            else sqrt((sumsOfSquares[it - bandCount] / frameCount).coerceAtLeast(0.0)).toFloat()
        }
    }

    private fun fft(real: DoubleArray, imaginary: DoubleArray) {
        var reversed = 0
        for (index in 1 until real.size) {
            var bit = real.size shr 1
            while (reversed and bit != 0) {
                reversed = reversed xor bit
                bit = bit shr 1
            }
            reversed = reversed xor bit
            if (index < reversed) {
                val value = real[index]
                real[index] = real[reversed]
                real[reversed] = value
            }
        }
        var size = 2
        while (size <= real.size) {
            val half = size / 2
            for (offset in 0 until half) {
                val angle = -2 * PI * offset / size
                val cosine = cos(angle)
                val sine = sin(angle)
                for (left in offset until real.size step size) {
                    val right = left + half
                    val re = real[right] * cosine - imaginary[right] * sine
                    val im = real[right] * sine + imaginary[right] * cosine
                    real[right] = real[left] - re
                    imaginary[right] = imaginary[left] - im
                    real[left] += re
                    imaginary[left] += im
                }
            }
            size *= 2
        }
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
