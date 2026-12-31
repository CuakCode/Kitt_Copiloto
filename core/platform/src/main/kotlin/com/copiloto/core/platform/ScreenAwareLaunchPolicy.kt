package com.copiloto.core.platform

import com.copiloto.core.domain.NavApp

/** Estado de pantalla/bloqueo leído sin datos sensibles. */
data class ScreenState(
    val isInteractive: Boolean,
    val isKeyguardLocked: Boolean,
    val isDeviceLocked: Boolean,
) {
    val isUnlockedReady: Boolean get() = isInteractive && !isKeyguardLocked && !isDeviceLocked
}

fun ScreenState.toLogLabels(): Map<String, String> = mapOf(
    "isInteractive" to isInteractive.toString(),
    "isKeyguardLocked" to isKeyguardLocked.toString(),
    "isDeviceLocked" to isDeviceLocked.toString(),
)

interface ScreenStateProvider {
    fun current(): ScreenState
}

sealed interface ScreenLaunchDecision {
    data object LaunchImmediately : ScreenLaunchDecision
    data object WakeThenLaunch : ScreenLaunchDecision
    data object WakeAndQueueForUnlock : ScreenLaunchDecision
}

/**
 * Decide si se puede lanzar ya, si hay que despertar primero la pantalla o si hay un bloqueo
 * seguro que exige desbloqueo manual antes de ejecutar la acción.
 */
object ScreenAwareLaunchPolicy {
    fun decide(state: ScreenState): ScreenLaunchDecision = when {
        state.isDeviceLocked -> ScreenLaunchDecision.WakeAndQueueForUnlock
        !state.isInteractive || state.isKeyguardLocked -> ScreenLaunchDecision.WakeThenLaunch
        else -> ScreenLaunchDecision.LaunchImmediately
    }
}

/** Acción pendiente de desbloqueo; vive solo en RAM y nunca se registra en logs/disco. */
sealed interface PendingUnlockAction {
    val kind: String
    val promptText: String

    data class PlayYouTube(val query: String, val requestedApp: String?) : PendingUnlockAction {
        override val kind: String = "youtube"
        override val promptText: String = "Desbloquea la pantalla para iniciar la reproducción"
    }

    data class NavigateMaps(val destination: String, val navApp: NavApp) : PendingUnlockAction {
        override val kind: String = "maps"
        override val promptText: String = "Desbloquea la pantalla para iniciar la ruta en Maps"
    }
}

private data class PendingUnlockEntry(
    val action: PendingUnlockAction,
    val createdAtMs: Long,
    val expiresAtMs: Long,
)

/**
 * Cola de una única acción pendiente de desbloqueo (TTL 60 s). Todas las operaciones son
 * síncronas; el contenido (destino/query) no se persiste ni se loguea.
 */
class PendingUnlockQueue(
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private var entry: PendingUnlockEntry? = null

    @Synchronized
    fun enqueue(action: PendingUnlockAction, nowMs: Long): Boolean {
        entry = PendingUnlockEntry(action, nowMs, nowMs + ttlMs.coerceAtLeast(1L))
        return true
    }

    @Synchronized
    fun peek(nowMs: Long): PendingUnlockAction? {
        val current = entry ?: return null
        if (nowMs > current.expiresAtMs) {
            entry = null
            return null
        }
        return current.action
    }

    @Synchronized
    fun isExpired(nowMs: Long): Boolean {
        val current = entry ?: return false
        val expired = nowMs > current.expiresAtMs
        if (expired) entry = null
        return expired
    }

    @Synchronized
    fun isEmpty(): Boolean = entry == null

    /** Consume la acción una sola vez si la pantalla ya está interactiva y desbloqueada. */
    @Synchronized
    fun consumeIfUnlocked(nowMs: Long, state: ScreenState): PendingUnlockAction? {
        if (!state.isUnlockedReady) return null
        val action = peek(nowMs) ?: return null
        entry = null
        return action
    }

    @Synchronized
    fun cancel(): Boolean {
        val hadPending = entry != null
        entry = null
        return hadPending
    }

    @Synchronized
    fun clearAll() {
        entry = null
    }

    companion object {
        const val DEFAULT_TTL_MS = 60_000L
    }
}
