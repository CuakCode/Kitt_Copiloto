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
    val coldStartGuess: Boolean = false,
)

/**
 * Estado en memoria del módulo opcional de accesibilidad (desactivado por defecto).
 * El `AccessibilityService` solo actúa si hay una petición vigente para su paquete y
 * consume la petición una única vez (nunca pulsa más de un resultado).
 */
object OptionalAccessibilityAutomator {
    private val _request = MutableStateFlow<AutoPlayRequest?>(null)
    val request: StateFlow<AutoPlayRequest?> = _request.asStateFlow()

    @Volatile private var lastWindowPackage: String? = null
    @Volatile private var lastWindowAtMs: Long = 0L

    fun arm(
        packageName: String,
        query: String,
        nowMs: Long = SystemClock.uptimeMillis(),
        timeoutMs: Long = com.copiloto.core.domain.DeepLinkBuilder.AUTOPLAY_TIMEOUT_MS,
        targetActivity: String? = null,
        intentAction: String? = null,
        mimeType: String? = null,
        coldStartGuess: Boolean = false,
    ) {
        _request.value = AutoPlayRequest(
            packageName = packageName,
            query = query,
            expiresAtMs = nowMs + timeoutMs.coerceAtLeast(1000L),
            armedAtMs = nowMs,
            targetActivity = targetActivity,
            intentAction = intentAction,
            mimeType = mimeType,
            coldStartGuess = coldStartGuess,
        )
    }

    /** La ventana de accesibilidad del paquete se vio recientemente => arranque en caliente. */
    fun noteForegroundPackage(packageName: String, nowMs: Long = SystemClock.uptimeMillis()) {
        lastWindowPackage = packageName
        lastWindowAtMs = nowMs
    }

    fun isPackageWarm(
        packageName: String,
        nowMs: Long = SystemClock.uptimeMillis(),
        maxAgeMs: Long = 8_000L,
    ): Boolean {
        val last = lastWindowPackage ?: return false
        if (last != packageName) return false
        val age = nowMs - lastWindowAtMs
        return age in 0..maxAgeMs
    }

    fun clearWarmTrackingForTest() {
        lastWindowPackage = null
        lastWindowAtMs = 0L
    }

    @Synchronized
    fun extendTimeout(extraMs: Long) {
        if (extraMs <= 0L) return
        val current = _request.value ?: return
        _request.value = current.copy(expiresAtMs = current.expiresAtMs + extraMs)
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
