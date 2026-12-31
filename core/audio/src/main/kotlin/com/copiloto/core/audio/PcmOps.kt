package com.copiloto.core.audio

/** Conversión PCM16 <-> float sin asignaciones cuando se pasa el array de salida. */
object PcmOps {

    fun shortsToFloats(shorts: ShortArray, count: Int, out: FloatArray) {
        require(out.size >= count) { "out demasiado pequeño" }
        for (i in 0 until count) out[i] = shorts[i] / 32768f
    }

    /**
     * Revierte exactamente la conversión `shortsToFloats` (short / 32768f) a la escala int16
     * float32 (-32768..32767) que espera openWakeWord. No recorta ni filtra la señal.
     */
    fun floatsToInt16ScaleInPlace(samples: FloatArray, count: Int = samples.size) {
        for (i in 0 until count) samples[i] *= 32768f
    }

    /** Convierte directamente PCM16 a float32 en escala int16 (sin dividir por 32768). */
    fun shortsToInt16Floats(shorts: ShortArray, count: Int, out: FloatArray) {
        require(out.size >= count) { "out demasiado pequeño" }
        for (i in 0 until count) out[i] = shorts[i].toFloat()
    }

    fun floatsToShorts(floats: FloatArray, offset: Int, count: Int, out: ShortArray) {
        require(out.size >= count) { "out demasiado pequeño" }
        for (i in 0 until count) {
            val v = (floats[offset + i].coerceIn(-1f, 1f) * 32767f).toInt()
            out[i] = v.coerceIn(-32768, 32767).toShort()
        }
    }

    fun peak(shorts: ShortArray, count: Int = shorts.size): Float {
        var p = 0
        for (i in 0 until count) {
            val a = kotlin.math.abs(shorts[i].toInt())
            if (a > p) p = a
        }
        return p / 32768f
    }
}
