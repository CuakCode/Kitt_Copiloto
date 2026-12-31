package com.copiloto.core.audio

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class EarconType {
    LISTENING,
    UNDERSTOOD,
    CONFIRM,
    ERROR,
    TRIGGER,
}

/**
 * Sintetiza señales acústicas locales (PCM 16-bit) sin recursos externos.
 * Cada nota lleva envolvente lineal de ataque/liberación para evitar clics.
 */
object EarconSynthesizer {

    fun synthesize(type: EarconType, sampleRate: Int): ShortArray {
        val notes: List<Note> = when (type) {
            EarconType.LISTENING -> listOf(
                Note(880.0, 70, 0.22),
                Note(0.0, 25, 0.0),
                Note(1320.0, 95, 0.22),
            )
            EarconType.UNDERSTOOD -> listOf(
                Note(1175.0, 90, 0.20),
                Note(1568.0, 70, 0.16),
            )
            EarconType.CONFIRM -> listOf(
                Note(660.0, 65, 0.20),
                Note(880.0, 65, 0.20),
                Note(1320.0, 80, 0.22),
            )
            EarconType.ERROR -> listOf(
                Note(330.0, 140, 0.25),
                Note(0.0, 30, 0.0),
                Note(220.0, 170, 0.25),
            )
            EarconType.TRIGGER -> listOf(
                Note(1500.0, 45, 0.20),
                Note(0.0, 25, 0.0),
                Note(1500.0, 55, 0.20),
            )
        }
        val totalSamples = notes.sumOf { (it.durationMs * sampleRate / 1000) }
        val out = ShortArray(totalSamples)
        var cursor = 0
        val fadeSamples = (sampleRate * 5 / 1000).coerceAtLeast(1)
        for (note in notes) {
            val n = note.durationMs * sampleRate / 1000
            if (note.freqHz > 0.0) {
                val freq = note.freqHz
                for (i in 0 until n) {
                    val fadeIn = min(1.0, i.toDouble() / fadeSamples)
                    val fadeOut = min(1.0, (n - 1 - i).toDouble() / fadeSamples)
                    val env = min(fadeIn, fadeOut).coerceIn(0.0, 1.0)
                    val s = sin(2.0 * PI * freq * i / sampleRate) * env * note.amplitude
                    out[cursor + i] = (s.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).roundToInt().toShort()
                }
            }
            cursor += n
        }
        return out
    }

    private data class Note(val freqHz: Double, val durationMs: Int, val amplitude: Double)
}
