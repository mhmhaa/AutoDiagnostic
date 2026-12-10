package com.example.autodiagnostic.ml

import com.example.autodiagnostic.sensors.AudioInputException
import com.example.autodiagnostic.sensors.Pcm16Wav
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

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
        val samples = checkedSamples(pcm)
        val normalized = if (sampleRate == SAMPLE_RATE) samples else downsample(samples, sampleRate)
        return spectralFeatures(normalized, bandEdges)
    }

    fun rhythmScores(file: File): List<Double> {
        val (sampleRate, windows) = readWindows(file, seconds = 2)
        return windows.mapNotNull { window ->
            try {
                EngineRhythm.score(checkedSamples(window), sampleRate)
            } catch (_: AudioInputException) {
                null
            }
        }
    }

    private fun checkedSamples(pcm: ShortArray): DoubleArray {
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
        return samples
    }

    private fun readWindows(
        file: File,
        quarters: List<Int>? = null,
        seconds: Int = 1
    ): Pair<Int, List<ShortArray>> = Pcm16Wav.read(file) { wav, header ->
        val windowSamples = header.sampleRate * seconds
        if (header.sampleCount < windowSamples) {
            val reason = if (seconds == 2) "RHYTHM_RECORDING_TOO_SHORT" else "SIGNAL_QUALITY_INSUFFICIENT"
            throw AudioInputException(reason, "Запись слишком короткая для анализа.")
        }
        val bytes = ByteArray(2 * windowSamples)
        val room = header.sampleCount - windowSamples
        val offsets = quarters?.map { room * it / 4 }?.distinct()
            ?: EngineRhythm.windowOffsets(room, windowSamples)
        header.sampleRate to offsets.map { offset ->
            wav.seek(header.dataOffset + 2 * offset)
            wav.readFully(bytes)
            val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            ShortArray(windowSamples).also { shorts.get(it) }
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
}
