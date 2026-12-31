package com.copiloto.core.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Almacén volátil del último texto transcrito. Solo se rellena si el usuario activa
 * explícitamente "Guardar texto transcrito en RAM (solo sesión actual)". Nunca se escribe a disco
 * ni se envía a logs.
 */
class SessionTranscriptStore(enabled: Boolean = false) {
    private val _enabled = MutableStateFlow(enabled)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _lastTranscript = MutableStateFlow<String?>(null)
    val lastTranscript: StateFlow<String?> = _lastTranscript.asStateFlow()

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        if (!value) _lastTranscript.value = null
    }

    fun record(transcript: String) {
        if (_enabled.value) _lastTranscript.value = transcript
    }

    fun clear() {
        _lastTranscript.value = null
    }
}
