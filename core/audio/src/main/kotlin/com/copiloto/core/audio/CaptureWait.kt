package com.copiloto.core.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

sealed interface CaptureWaitResult {
    data object Ready : CaptureWaitResult
    data object Cancelled : CaptureWaitResult
    data object TimedOut : CaptureWaitResult
}

/**
 * Espera cancelable a que haya una ventana de audio disponible para VAD/captura.
 *
 * - Respeta la cancelación del coroutine (`ensureActive`) y `delay`.
 * - Si [shouldStop] pasa a true (p. ej. el estado salió de LISTENING por ACTION_CANCEL),
 *   devuelve [CaptureWaitResult.Cancelled] sin esperar al timeout.
 * - Solo devuelve [CaptureWaitResult.TimedOut] si de verdad se alcanzó [deadlineNanos]
 *   sin datos ni cancelación.
 */
suspend fun awaitCaptureWindow(
    deadlineNanos: Long,
    pollMs: Long = 16L,
    hasWindow: () -> Boolean,
    shouldStop: () -> Boolean = { false },
    nowNanos: () -> Long = { System.nanoTime() },
): CaptureWaitResult {
    while (true) {
        currentCoroutineContext().ensureActive()
        if (shouldStop()) return CaptureWaitResult.Cancelled
        if (hasWindow()) return CaptureWaitResult.Ready
        if (nowNanos() >= deadlineNanos) return CaptureWaitResult.TimedOut
        delay(pollMs.coerceAtLeast(1L))
    }
}

/** Cancela la espera lanzando CancellationException para no convertirla en ACTIVATION_FAILED. */
fun captureCancelled(): Nothing = throw CancellationException("Captura de voz cancelada")
