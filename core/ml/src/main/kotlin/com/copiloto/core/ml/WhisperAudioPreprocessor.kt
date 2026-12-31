package com.copiloto.core.ml

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class PreparedWhisperAudio(
    val samples: FloatArray,
    /** RMS en dBFS del audio tras HPF y quitar DC (escala [-1,1]). */
    val rmsDb: Double,
    /** Pico del audio tras HPF y quitar DC (escala [-1,1]). */
    val peak: Float,
    val gainApplied: Float,
    val clippedSamples: Int,
    val hpfEnabled: Boolean = true,
    val hpfCutoffHz: Double = WhisperAudioPreprocessor.DEFAULT_HPF_CUTOFF_HZ,
)

/**
 * Normalización suave y filtro paso alto EXCLUSIVOS para la copia enviada a whisper.cpp:
 *  - filtro paso alto Butterworth de 2.º orden (~110 Hz) para retumbe de motor/rodadura;
 *  - elimina componente DC;
 *  - aplica ganancia para acercar el pico a [targetPeak] con máximo [maxGain], limitada
 *    cuando la energía media está cerca del suelo para no hinchar ruido estacionario;
 *  - no amplifica silencio puro (RMS < [silenceRmsThreshold]).
 *
 * NO se aplica a la señal de openWakeWord, que sigue recibiendo PCM int16 crudo.
 */
object WhisperAudioPreprocessor {
    const val DEFAULT_TARGET_PEAK = 0.85f
    const val DEFAULT_MAX_GAIN = 6f
    const val DEFAULT_SILENCE_RMS = 0.002f
    const val DEFAULT_HPF_CUTOFF_HZ = 110.0
    const val DEFAULT_NOISE_GATE_RMS = 0.006f
    const val DEFAULT_NOISE_MAX_GAIN = 2.0f
    const val DEFAULT_SAMPLE_RATE = 16000

    fun prepare(
        samples: FloatArray,
        targetPeak: Float = DEFAULT_TARGET_PEAK,
        maxGain: Float = DEFAULT_MAX_GAIN,
        silenceRmsThreshold: Float = DEFAULT_SILENCE_RMS,
        hpfCutoffHz: Double = DEFAULT_HPF_CUTOFF_HZ,
        noiseGateRms: Float = DEFAULT_NOISE_GATE_RMS,
        noiseMaxGain: Float = DEFAULT_NOISE_MAX_GAIN,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): PreparedWhisperAudio {
        if (samples.isEmpty()) {
            return PreparedWhisperAudio(FloatArray(0), -120.0, 0f, 1f, 0, hpfCutoffHz > 0.0, hpfCutoffHz)
        }
        var sum = 0.0
        for (v in samples) sum += v.toDouble()
        val dc = (sum / samples.size).toFloat()
        val hpfEnabled = hpfCutoffHz > 0.0 && sampleRate > 0
        val out = if (hpfEnabled) removeMean(highPass(samples, dc, sampleRate, hpfCutoffHz)) else removeDc(samples, dc)
        var sumSq = 0.0
        var peak = 0f
        for (v in out) {
            sumSq += v.toDouble() * v
            val a = abs(v)
            if (a > peak) peak = a
        }
        val rms = sqrt(sumSq / out.size)
        val rmsDb = if (rms > 0.0) 20.0 * log10(rms) else -120.0
        val effectiveMaxGain = when {
            rms < silenceRmsThreshold || peak < 1e-6f -> 1f
            rms < noiseGateRms -> minOf(maxGain, noiseMaxGain)
            else -> maxGain
        }
        val gain = when {
            rms < silenceRmsThreshold || peak < 1e-6f -> 1f
            else -> (targetPeak / peak).coerceIn(0.25f, effectiveMaxGain.coerceAtLeast(1f))
        }
        var clipped = 0
        if (gain != 1f) {
            for (i in out.indices) {
                val v = out[i] * gain
                if (abs(v) >= 0.999f) clipped++
                out[i] = v.coerceIn(-1f, 1f)
            }
        } else {
            for (v in out) {
                if (abs(v) >= 0.999f) clipped++
            }
        }
        val roundedGain = (gain * 1000f).roundToInt() / 1000f
        return PreparedWhisperAudio(
            samples = out,
            rmsDb = rmsDb,
            peak = peak,
            gainApplied = roundedGain,
            clippedSamples = clipped,
            hpfEnabled = hpfEnabled,
            hpfCutoffHz = hpfCutoffHz,
        )
    }

    private fun removeDc(samples: FloatArray, dc: Float): FloatArray =
        FloatArray(samples.size) { i -> samples[i] - dc }

    private fun removeMean(samples: FloatArray): FloatArray {
        var sum = 0.0
        for (v in samples) sum += v
        val mean = (sum / samples.size).toFloat()
        if (abs(mean) < 1e-7f) return samples
        for (i in samples.indices) samples[i] -= mean
        return samples
    }

    /** Butterworth de 2.º orden (Q = 1/√2) en forma directa II transpuesta. */
    private fun highPass(samples: FloatArray, dc: Float, sampleRate: Int, cutoffHz: Double): FloatArray {
        val w0 = 2.0 * PI * cutoffHz.coerceAtMost(sampleRate * 0.45) / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * DEFAULT_Q)
        val a0 = 1.0 + alpha
        val b0 = ((1.0 + cosW0) / 2.0) / a0
        val b1 = (-(1.0 + cosW0)) / a0
        val b2 = ((1.0 + cosW0) / 2.0) / a0
        val a1 = (-2.0 * cosW0) / a0
        val a2 = (1.0 - alpha) / a0
        val out = FloatArray(samples.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in samples.indices) {
            val x0 = (samples[i] - dc).toDouble()
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            out[i] = y0.toFloat()
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
        return out
    }

    private const val DEFAULT_Q = 0.7071067811865476
}
