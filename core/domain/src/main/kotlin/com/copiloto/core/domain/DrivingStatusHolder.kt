package com.copiloto.core.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class DrivingStatus(
    val state: DrivingState = DrivingState.Idle,
    val statusMessage: String = "En espera",
    val lastCid: String? = null,
    val lastCommandSummary: String? = null,
    val logLine: String? = null,
    val mutedUntilMs: Long = 0L,
    val muted: Boolean = false,
    val carName: String? = null,
    val bluetoothConnected: Boolean = false,
    val triggerConfigured: Boolean = false,
    /** Similitud coseno temporal (cosSim) del disparador openWakeWord. */
    val triggerScore: Double? = null,
    val snrDb: Double? = null,
    val melMs: Double? = null,
    val embMs: Double? = null,
    val pipelineId: String? = null,
    /** Último modelo Whisper usado y si fue por fallback respecto al preferido/térmico. */
    val sttModelId: String? = null,
    val sttRequestedModelId: String? = null,
    val sttFallback: Boolean = false,
    /** Última transcripción literal SOLO en RAM/UI (nunca se escribe en JSONL). */
    val lastTranscript: String = "",
    val lastTranscriptModelId: String = "",
    val lastTranscriptMs: Long = 0L,
    /** Resultado del parser sobre la última transcripción (p. ej. MATCH: PLAY_YOUTUBE / NO_MATCH). */
    val lastParseStatus: String = "",
    val lastParseDetail: String = "",
    val audioLevel: Float = 0f,
    val modelSummary: String = "",
    val lastError: String? = null,
)

/** Estado observable del servicio para la UI (mismo proceso). */
class DrivingStatusHolder {
    private val _status = MutableStateFlow(DrivingStatus())
    val status: StateFlow<DrivingStatus> = _status.asStateFlow()

    fun update(transform: (DrivingStatus) -> DrivingStatus) {
        _status.update(transform)
    }

    fun current(): DrivingStatus = _status.value
}
