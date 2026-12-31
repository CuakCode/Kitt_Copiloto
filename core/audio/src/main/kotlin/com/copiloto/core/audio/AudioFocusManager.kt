package com.copiloto.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.copiloto.core.common.AppLogger

/**
 * Gestiona el foco de audio para hacer ducking de la música del coche mientras
 * escuchamos, hablamos o reproducimos TTS.
 */
class AudioFocusManager(
    context: Context,
    private val logger: AppLogger,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val lock = Any()
    private var focusRequest: AudioFocusRequest? = null
    private var held: Boolean = false

    private val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        logger.debug("AUDIO", "FOCUS_CHANGE", "Cambio de foco de audio: $change")
    }

    fun requestDuck(): Boolean = synchronized(lock) {
        if (held) {
            logger.debug(
                "AUDIO",
                "FOCUS_REQUEST",
                "Ducking ya activo",
                metrics = mapOf("granted" to 1.0, "alreadyHeld" to 1.0),
            )
            return true
        }
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(listener)
            .build()
        val result = audioManager.requestAudioFocus(request)
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) {
            focusRequest = request
            held = true
        }
        logger.debug(
            "AUDIO",
            "FOCUS_REQUEST",
            "Ducking solicitado",
            metrics = mapOf("granted" to if (granted) 1.0 else 0.0, "alreadyHeld" to 0.0),
        )
        granted
    }

    fun abandon() = synchronized(lock) {
        val request = focusRequest
        if (request != null) {
            audioManager.abandonAudioFocusRequest(request)
        }
        focusRequest = null
        held = false
    }

    fun isHeld(): Boolean = synchronized(lock) { held }
}
