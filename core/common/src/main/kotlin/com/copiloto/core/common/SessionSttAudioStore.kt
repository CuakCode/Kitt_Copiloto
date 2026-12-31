package com.copiloto.core.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SttAudioClip(
    val samples: FloatArray,
    val sampleRate: Int,
    val capturedAtMs: Long,
)

/**
 * Último clip (ya normalizado solo para Whisper) en RAM para depuración desde Diagnóstico.
 * Nunca se escribe a disco/logs; se sustituye en cada transcripción y se limpia al destruir
 * el servicio o pulsando «Limpiar audio STT».
 */
class SessionSttAudioStore {
    private val _clip = MutableStateFlow<SttAudioClip?>(null)
    val clip: StateFlow<SttAudioClip?> = _clip.asStateFlow()

    fun store(samples: FloatArray, sampleRate: Int, nowMs: Long = System.currentTimeMillis()) {
        _clip.value = SttAudioClip(samples.copyOf(), sampleRate, nowMs)
    }

    fun clear() {
        _clip.value = null
    }

    fun current(): SttAudioClip? = _clip.value
}
