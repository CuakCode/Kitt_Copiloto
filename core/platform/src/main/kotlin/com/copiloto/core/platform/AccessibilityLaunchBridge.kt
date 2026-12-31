package com.copiloto.core.platform

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Petición puntual para que el AccessibilityService opcional lance una actividad (BAL fallback). */
data class AccessibilityLaunchRequest(
    val id: Long,
    val packageName: String?,
    val action: String?,
    val componentClass: String?,
    val mimeType: String?,
    val extraText: String?,
    val uri: String?,
    val flags: Int,
    val tag: String,
)

/**
 * Puente en memoria entre el servicio en primer plano y el AccessibilityService opcional.
 * Solo se usa si `startActivity` falla y la accesibilidad está activa; no guarda datos.
 */
object AccessibilityLaunchBridge {
    private val nextId = AtomicLong(0L)
    private val _request = MutableStateFlow<AccessibilityLaunchRequest?>(null)
    val request: StateFlow<AccessibilityLaunchRequest?> = _request.asStateFlow()

    fun delegate(
        packageName: String?,
        action: String?,
        componentClass: String?,
        mimeType: String?,
        extraText: String?,
        uri: String?,
        flags: Int,
        tag: String,
    ): Long {
        val id = nextId.incrementAndGet()
        _request.value = AccessibilityLaunchRequest(
            id = id,
            packageName = packageName,
            action = action,
            componentClass = componentClass,
            mimeType = mimeType,
            extraText = extraText,
            uri = uri,
            flags = flags,
            tag = tag,
        )
        return id
    }

    fun consume(id: Long) {
        if (_request.value?.id == id) _request.value = null
    }

    fun clear() {
        _request.value = null
    }
}
