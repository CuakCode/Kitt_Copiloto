package com.copiloto.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * Perfil de salida compartido por Piper TTS y el chime STT. Mantener un único punto evita
 * divergencias de usage/contentType/canal/encoding/buffer entre ambos reproductores.
 */
internal object VoiceAudioOutput {
    const val USAGE_LABEL = "USAGE_ASSISTANCE_NAVIGATION_GUIDANCE"
    const val CONTENT_TYPE_LABEL = "CONTENT_TYPE_SPEECH"

    fun audioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun audioFormat(sampleRate: Int): AudioFormat = AudioFormat.Builder()
        .setSampleRate(sampleRate)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()

    fun minBufferBytes(sampleRate: Int): Int = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    ).coerceAtLeast(2 * sampleRate / 50)

    fun bufferBytes(sampleRate: Int): Int = maxOf(minBufferBytes(sampleRate), sampleRate / 5 * Short.SIZE_BYTES)
}
