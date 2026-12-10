package com.example.autodiagnostic.ml

import com.example.autodiagnostic.domain.model.EXPERIMENTAL_RHYTHM_PIPELINE
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

internal object EngineRhythm {
    const val PIPELINE = EXPERIMENTAL_RHYTHM_PIPELINE
    const val WARNING = "Экспериментальная проверка ритма для четырёхцилиндрового двигателя на холостом ходу. " +
        "По этому признаку пока нельзя оценить вероятность пропуска воспламенения."
    private const val ENVELOPE_RATE = 200
    private const val FRAMES = 2 * ENVELOPE_RATE
    private const val MAX_WINDOWS = 12
    private val hann = DoubleArray(FRAMES) { 0.5 - 0.5 * cos(2 * PI * it / (FRAMES - 1)) }

    fun windowOffsets(room: Long, windowSamples: Int): List<Long> {
        val count = (1 + (room + windowSamples - 1) / windowSamples).coerceAtMost(MAX_WINDOWS.toLong()).toInt()
        return if (count == 1) listOf(0L) else List(count) { room * it / (count - 1) }
    }

    fun score(samples: DoubleArray, sampleRate: Int): Double {
        val envelope = DoubleArray(FRAMES) { frame ->
            val start = frame * sampleRate / ENVELOPE_RATE
            val end = (frame + 1) * sampleRate / ENVELOPE_RATE
            var energy = 0.0
            for (index in start until end) {
                val delta = samples[index] - samples[(index - 1).coerceAtLeast(0)]
                energy += delta * delta
            }
            sqrt(energy / (end - start))
        }
        val mean = envelope.average()
        val tapered = DoubleArray(FRAMES) { (envelope[it] - mean) * hann[it] }
        val dc = tapered.sum()
        val nyquist = tapered.indices.sumOf { (if (it % 2 == 0) 1 else -1) * tapered[it] }
        val total = (FRAMES * tapered.sumOf { it * it } - dc * dc + nyquist * nyquist) / 2
        if (total <= 0.0) return 0.0

        // A four-stroke, four-cylinder engine at 600–1200 RPM has a 5–10 Hz
        // cycle rate and a nominal firing rate four times higher.
        return (10..20).maxOf { bin -> sqrt(power(tapered, bin) * power(tapered, 4 * bin)) / total }
    }

    private fun power(signal: DoubleArray, bin: Int): Double {
        val coefficient = 2 * cos(2 * PI * bin / signal.size)
        var previous = 0.0
        var beforePrevious = 0.0
        for (sample in signal) {
            val current = sample + coefficient * previous - beforePrevious
            beforePrevious = previous
            previous = current
        }
        return (previous * previous + beforePrevious * beforePrevious - coefficient * previous * beforePrevious)
            .coerceAtLeast(0.0)
    }
}
