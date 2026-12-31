package com.copiloto.core.audio

import com.copiloto.core.common.AppResult
import kotlinx.coroutines.delay

/** Resultado no sensible del chime dentro de una activación inicial. */
data class ActivationChimeOutcome(
    val playback: ChimePlaybackResult?,
    val skippedReason: String?,
    val chimeWaitMs: Long,
    val guardMs: Long,
)

data class ActivationListenOutcome(
    val chime: ActivationChimeOutcome,
    val cancelled: Boolean,
    val startResult: AppResult<Unit>?,
    val startedCapture: Boolean,
)

/**
 * Secuencia el arranque de una activación inicial (palabra disparadora o botón Mic):
 * `stopWakeWord -> playChime (drenado) -> postChimeGuard -> resetVadAndPreRoll -> startCaptureForSpeech`.
 *
 * El chime y su margen de eco siempre terminan antes de abrir el micrófono, de modo que
 * openWakeWord/Silero VAD/Whisper no reciben el tono ni se auto-disparan. Si la activación
 * se cancela durante el chime o el guard no se reinicia ni se inicia la captura.
 * La escucha secundaria de confirmación (sí/no) no usa este secuenciador.
 */
class ActivationListenSequencer(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    suspend fun run(
        enabled: Boolean,
        callActive: Boolean,
        postChimeGuardMs: Long,
        stopWakeWord: () -> Unit,
        playChime: suspend () -> ChimePlaybackResult,
        waitGuard: suspend (Long) -> Unit = { ms -> if (ms > 0L) delay(ms) },
        resetVadAndPreRoll: () -> Unit,
        startCaptureForSpeech: () -> AppResult<Unit>,
        isCancelled: () -> Boolean,
        onChimeFinished: (ActivationChimeOutcome) -> Unit = {},
    ): ActivationListenOutcome {
        stopWakeWord()
        val cancelledAtStart = isCancelled()
        val chime: ActivationChimeOutcome
        if (!TranscriptionChimePolicy.shouldPlay(enabled, cancelledAtStart, callActive)) {
            chime = ActivationChimeOutcome(
                playback = null,
                skippedReason = TranscriptionChimePolicy.reason(enabled, cancelledAtStart, callActive),
                chimeWaitMs = 0L,
                guardMs = 0L,
            )
            onChimeFinished(chime)
            if (cancelledAtStart) {
                return ActivationListenOutcome(chime, cancelled = true, startResult = null, startedCapture = false)
            }
        } else {
            val startedAt = nowMs()
            val playback = playChime()
            val chimeWaitMs = (nowMs() - startedAt).coerceAtLeast(0L)
            if (isCancelled()) {
                chime = ActivationChimeOutcome(playback, null, chimeWaitMs, 0L)
                onChimeFinished(chime)
                return ActivationListenOutcome(chime, cancelled = true, startResult = null, startedCapture = false)
            }
            val guardMs = if (playback.played) {
                postChimeGuardMs.coerceIn(0L, MAX_POST_CHIME_GUARD_MS)
            } else {
                0L
            }
            if (guardMs > 0L) waitGuard(guardMs)
            chime = ActivationChimeOutcome(playback, null, chimeWaitMs, guardMs)
            onChimeFinished(chime)
            if (isCancelled()) {
                return ActivationListenOutcome(chime, cancelled = true, startResult = null, startedCapture = false)
            }
        }
        if (isCancelled()) {
            return ActivationListenOutcome(chime, cancelled = true, startResult = null, startedCapture = false)
        }
        resetVadAndPreRoll()
        if (isCancelled()) {
            return ActivationListenOutcome(chime, cancelled = true, startResult = null, startedCapture = false)
        }
        val startResult = startCaptureForSpeech()
        return ActivationListenOutcome(
            chime = chime,
            cancelled = false,
            startResult = startResult,
            startedCapture = startResult is AppResult.Success,
        )
    }

    companion object {
        const val MAX_POST_CHIME_GUARD_MS = 300L
    }
}
