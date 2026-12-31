package com.copiloto.core.platform

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutoPlayRequest(
    val packageName: String,
    val query: String,
    val expiresAtMs: Long,
    val armedAtMs: Long = 0L,
    val targetActivity: String? = null,
    val intentAction: String? = null,
    val mimeType: String? = null,
)

/**
 * Estado en memoria del módulo opcional de accesibilidad (desactivado por defecto).
 * El `AccessibilityService` solo actúa si hay una petición vigente para su paquete y
 * consume la petición una única vez (nunca pulsa más de un resultado).
 */
object OptionalAccessibilityAutomator {
    private val _request = MutableStateFlow<AutoPlayRequest?>(null)
    val request: StateFlow<AutoPlayRequest?> = _request.asStateFlow()

    fun arm(
        packageName: String,
        query: String,
        nowMs: Long = SystemClock.uptimeMillis(),
        timeoutMs: Long = 15_000L,
        targetActivity: String? = null,
        intentAction: String? = null,
        mimeType: String? = null,
    ) {
        _request.value = AutoPlayRequest(
            packageName = packageName,
            query = query,
            expiresAtMs = nowMs + timeoutMs.coerceAtLeast(1000L),
            armedAtMs = nowMs,
            targetActivity = targetActivity,
            intentAction = intentAction,
            mimeType = mimeType,
        )
    }

    fun active(nowMs: Long = SystemClock.uptimeMillis()): AutoPlayRequest? {
        val current = _request.value ?: return null
        if (nowMs > current.expiresAtMs) {
            _request.value = null
            return null
        }
        return current
    }

    fun isArmed(nowMs: Long = SystemClock.uptimeMillis()): Boolean = active(nowMs) != null

    fun disarm() {
        _request.value = null
    }
}
