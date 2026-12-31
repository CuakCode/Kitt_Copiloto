package com.copiloto.core.audio

import android.media.AudioTrack
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp

/** Reproduce muestras float mono (TTS Piper) con AudioTrack en modo streaming. */
class PcmAudioPlayer {
    fun play(samples: FloatArray, sampleRate: Int): AppResult<Unit> = runCatchingApp({
        AppError.Audio("No se pudo reproducir el audio TTS: ${it.message}", it)
    }) {
        if (samples.isEmpty()) return@runCatchingApp
        val pcm = ShortArray(samples.size)
        for (i in samples.indices) {
            pcm[i] = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        val minBuffer = VoiceAudioOutput.minBufferBytes(sampleRate)
        val bufferBytes = VoiceAudioOutput.bufferBytes(sampleRate)
        val track = AudioTrack.Builder()
            .setAudioAttributes(VoiceAudioOutput.audioAttributes())
            .setAudioFormat(VoiceAudioOutput.audioFormat(sampleRate))
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            runCatching { track.setVolume(1f) }
            track.play()
            val chunk = sampleRate / 10
            var offset = 0
            while (offset < pcm.size) {
                val count = minOf(chunk, pcm.size - offset)
                val written = track.write(pcm, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) throw IllegalStateException("AudioTrack.write devolvió $written")
                if (written == 0) break
                offset += written
            }
            // Espera a que se reproduzca el último bloque antes de liberar.
            val tailMs = (minBuffer * 1000L) / (sampleRate * 2L)
            Thread.sleep(tailMs.coerceIn(30L, 300L))
        } finally {
            try {
                track.stop()
            } catch (_: IllegalStateException) {
                // El track pudo no estar reproduciendo.
            }
            track.release()
        }
    }
}
