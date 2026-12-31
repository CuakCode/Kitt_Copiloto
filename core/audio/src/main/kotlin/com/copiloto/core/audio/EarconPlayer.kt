package com.copiloto.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp

class EarconPlayer(
    private val sampleRate: Int = 16000,
) {
    /**
     * Reproduce el earcon en modo estático y espera a que termine. Debe invocarse fuera del
     * hilo principal (el orquestador lo ejecuta en Dispatchers.IO).
     */
    fun play(type: EarconType): AppResult<Unit> = runCatchingApp({ AppError.Audio("No se pudo reproducir earcon: ${it.message}", it) }) {
        val pcm = EarconSynthesizer.synthesize(type, sampleRate)
        val track = AudioTrack.Builder()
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
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = pcm.size * 1000L / sampleRate
            Thread.sleep(durationMs + 30)
        } finally {
            try {
                track.stop()
            } catch (_: IllegalStateException) {
                // El track pudo terminar por sí solo.
            }
            track.release()
        }
    }
}
