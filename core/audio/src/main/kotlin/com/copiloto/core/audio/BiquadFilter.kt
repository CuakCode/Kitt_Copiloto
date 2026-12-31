package com.copiloto.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Filtro biquad paso banda (RBJ cookbook, ganancia constante en el pico) en forma directa II
 * transpuesta. Opera in-place y no asigna memoria en [process]. Coeficientes inmutables.
 */
class BiquadFilter private constructor(
    private val b0: Float,
    private val b1: Float,
    private val b2: Float,
    private val a1: Float,
    private val a2: Float,
) {
    private var z1: Float = 0f
    private var z2: Float = 0f

    fun reset() {
        z1 = 0f
        z2 = 0f
    }

    fun processSample(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    fun processInPlace(samples: FloatArray, offset: Int = 0, count: Int = samples.size - offset) {
        var z1L = z1
        var z2L = z2
        val end = offset + count
        var i = offset
        while (i < end) {
            val x = samples[i]
            val y = b0 * x + z1L
            z1L = b1 * x - a1 * y + z2L
            z2L = b2 * x - a2 * y
            samples[i] = y
            i++
        }
        z1 = z1L
        z2 = z2L
    }

    companion object {
        /** Banda paso banda definida por frecuencias de corte (Hz) y Q opcional (si <= 0 se deriva de la banda). */
        fun bandPass(sampleRate: Int, lowHz: Double, highHz: Double, q: Double = 0.0): BiquadFilter {
            require(sampleRate > 0) { "sampleRate inválido" }
            val nyquist = sampleRate / 2.0
            val low = lowHz.coerceIn(10.0, nyquist * 0.95)
            val high = highHz.coerceIn(low + 1.0, nyquist * 0.98)
            val center = sqrt(low * high)
            val quality = if (q > 0.0) q else (center / (high - low)).coerceIn(0.3, 12.0)
            val w0 = 2.0 * PI * center / sampleRate
            val alpha = sin(w0) / (2.0 * quality)
            val cosW0 = cos(w0)
            val a0 = 1.0 + alpha
            val b0 = alpha / a0
            val b1 = 0.0
            val b2 = -alpha / a0
            val a1 = (-2.0 * cosW0) / a0
            val a2 = (1.0 - alpha) / a0
            return BiquadFilter(b0.toFloat(), b1.toFloat(), b2.toFloat(), a1.toFloat(), a2.toFloat())
        }

        /** Paso alto de primer orden para eliminar DC antes de la detección. */
        fun highPass(sampleRate: Int, cutoffHz: Double): BiquadFilter {
            val rc = 1.0 / (2.0 * PI * cutoffHz)
            val dt = 1.0 / sampleRate
            val alpha = rc / (rc + dt)
            return BiquadFilter(alpha.toFloat(), (-alpha).toFloat(), 0f, 0f, 0f)
        }
    }
}
