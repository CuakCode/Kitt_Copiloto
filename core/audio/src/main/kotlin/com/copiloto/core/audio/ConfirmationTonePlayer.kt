package com.copiloto.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object ConfirmationToneGenerator {
    const val SAMPLE_RATE = 16000
    const val DURATION_MS = 120
    /** Amplitud pico ~30 % para ser audible sin sobresaltar en conducción. */
    const val AMPLITUDE = 0.30

    fun synthesize(sampleRate: Int = SAMPLE_RATE): ShortArray {
        val rate = sampleRate.coerceAtLeast(8000)
        val total = rate * DURATION_MS / 1000
        val out = ShortArray(total)
        val firstSamples = rate * 55 / 1000
        val secondSamples = total - firstSamples
        writeNote(out, 0, firstSamples, 880.0, rate)
        writeNote(out, firstSamples, secondSamples, 1320.0, rate)
        return out
    }

    private fun writeNote(out: ShortArray, offset: Int, count: Int, freqHz: Double, rate: Int) {
        if (count <= 0) return
        val fade = min(rate * 8 / 1000, count / 2).coerceAtLeast(1)
        for (i in 0 until count) {
            val fadeIn = min(1.0, i.toDouble() / fade)
            val fadeOut = min(1.0, (count - 1 - i).toDouble() / fade)
            val env = min(fadeIn, fadeOut).coerceIn(0.0, 1.0)
            val value = sin(2.0 * PI * freqHz * i / rate) * env * AMPLITUDE
            if (offset + i < out.size) {
                out[offset + i] = (value.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).roundToInt().toShort()
            }
        }
    }
}

/** Decide si debe sonar el chime al iniciar la transcripción (lógica pura testeable). */
object TranscriptionChimePolicy {
    fun shouldPlay(
        enabled: Boolean,
        cancelled: Boolean,
        callActive: Boolean,
        hadSpeech: Boolean,
    ): Boolean = enabled && !cancelled && !callActive && hadSpeech

    fun reason(
        enabled: Boolean,
        cancelled: Boolean,
        callActive: Boolean,
        hadSpeech: Boolean,
    ): String = when {
        !enabled -> "disabled"
        cancelled -> "cancelled"
        callActive -> "call_active"
        !hadSpeech -> "no_speech"
        else -> "ok"
    }
}

/**
 * Reproduce un chime PCM16 local con AudioTrack estático (USAGE_ASSISTANCE_SONIFICATION).
 * Libera siempre el AudioTrack y nunca propaga excepciones de hardware a la orden.
 */
class ConfirmationTonePlayer(
    private val sampleRate: Int = ConfirmationToneGenerator.SAMPLE_RATE,
) {
    fun play(): Boolean {
        var track: AudioTrack? = null
        return try {
            val pcm = ConfirmationToneGenerator.synthesize(sampleRate)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(pcm.size * Short.SIZE_BYTES)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(ConfirmationToneGenerator.DURATION_MS + 25L)
            true
        } catch (_: Throwable) {
            false
        } finally {
            try {
                track?.stop()
            } catch (_: Throwable) {
            }
            try {
                track?.release()
            } catch (_: Throwable) {
            }
        }
    }
}
