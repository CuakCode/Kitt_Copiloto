package com.copiloto.core.ml

import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Plan de decodificación Whisper calculado en Kotlin antes de llamar a JNI.
 * El encoder de Whisper usa 50 frames de audio_ctx por segundo (1500 = 30 s).
 */
data class WhisperDecodePlan(
    val audioCtx: Int,
    val beamSize: Int,
    val temperatureIncrement: Float = 0.0f,
    val singleSegment: Boolean = true,
    val noContext: Boolean = true,
    val noTimestamps: Boolean = true,
    val tokenTimestamps: Boolean = false,
)

object WhisperDecodePlanner {
    const val FRAMES_PER_SECOND = 50
    const val MIN_AUDIO_CTX = 256
    const val MAX_AUDIO_CTX = 1500
    const val AUDIO_CTX_MULTIPLE = 64
    const val DEFAULT_SAFETY_MARGIN_SEC = 1.5
    const val TEMPERATURE_INCREMENT = 0.0f

    /**
     * `audio_ctx = ceil(((duracionSec + 1.5) * 50) / 64) * 64`, acotado a [minAudioCtx, maxAudioCtx].
     * El margen de 1.5 s evita cortar el ataque o la cola de la orden; el mínimo de 256
     * equivale a ~5,12 s de contexto de encoder.
     */
    fun resolveAudioCtx(
        sampleCount: Int,
        sampleRate: Int,
        useDynamic: Boolean = true,
        minAudioCtx: Int = MIN_AUDIO_CTX,
        maxAudioCtx: Int = MAX_AUDIO_CTX,
    ): Int {
        val safeMin = minAudioCtx.coerceIn(128, MAX_AUDIO_CTX)
        val safeMax = maxAudioCtx.coerceIn(safeMin, MAX_AUDIO_CTX)
        if (!useDynamic) return safeMax
        val rate = sampleRate.coerceAtLeast(1)
        val durationSec = sampleCount.coerceAtLeast(0).toDouble() / rate
        val raw = (durationSec + DEFAULT_SAFETY_MARGIN_SEC) * FRAMES_PER_SECOND
        val rounded = (ceil(raw / AUDIO_CTX_MULTIPLE).toInt() * AUDIO_CTX_MULTIPLE)
            .coerceAtLeast(AUDIO_CTX_MULTIPLE)
        return rounded.coerceIn(safeMin, safeMax)
    }

    fun resolve(
        sampleCount: Int,
        sampleRate: Int,
        beamSize: Int = 1,
        useDynamicAudioCtx: Boolean = true,
        minAudioCtx: Int = MIN_AUDIO_CTX,
        maxAudioCtx: Int = MAX_AUDIO_CTX,
        noTimestamps: Boolean = true,
    ): WhisperDecodePlan = WhisperDecodePlan(
        audioCtx = resolveAudioCtx(sampleCount, sampleRate, useDynamicAudioCtx, minAudioCtx, maxAudioCtx),
        beamSize = beamSize.coerceIn(1, 5),
        temperatureIncrement = TEMPERATURE_INCREMENT,
        noTimestamps = noTimestamps,
    )
}

/** Elimina repeticiones alucinadas exactas de una frase corta sobre ruido puro. */
object WhisperTranscriptSanitizer {
    fun clean(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size < 6) return trimmed
        for (period in 1..tokens.size / 3) {
            if (tokens.size % period != 0) continue
            val repeated = (0 until tokens.size).all { idx ->
                tokens[idx].equals(tokens[idx % period], ignoreCase = true)
            }
            if (repeated) return tokens.take(period).joinToString(" ")
        }
        return trimmed
    }
}
