package com.copiloto.feature.diagnostics

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.copiloto.core.audio.PcmAudioPlayer
import com.copiloto.core.audio.SnrGate
import com.copiloto.core.audio.WavFile
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.LogLevel
import com.copiloto.core.common.SessionSttAudioStore
import com.copiloto.core.config.ConfigRepository
import com.copiloto.core.database.TriggerLoadResult
import com.copiloto.core.database.TriggerRepository
import com.copiloto.core.domain.DrivingStatus
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.domain.TakeAnalysis
import com.copiloto.core.domain.TriggerEnrollmentUseCase
import com.copiloto.core.domain.TriggerSequenceScoring
import com.copiloto.core.ml.ModelCatalogStatusChecker
import com.copiloto.core.ml.OnnxTriggerDetector
import com.copiloto.core.ml.OpenWakeWordPipeline
import com.copiloto.core.ml.SttModelResolver
import com.copiloto.core.ml.ThermalGovernor
import com.copiloto.core.platform.NotificationBufferService
import com.copiloto.core.platform.PermissionUtils
import com.copiloto.core.platform.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PermissionItem(
    val label: String,
    val granted: Boolean,
    val action: String,
    val detail: String? = null,
)

data class DiagnosticsUiState(
    val logLevel: String = "INFO",
    val logs: List<String> = emptyList(),
    val status: DrivingStatus = DrivingStatus(),
    val permissions: List<PermissionItem> = emptyList(),
    val wavResult: String? = null,
    val wavBusy: Boolean = false,
    val message: String? = null,
    val pipelineReady: Boolean = false,
    val pipelineStatus: String = "",
    val pipelineMissing: List<String> = emptyList(),
    val sttSummary: String = "",
    val sttFallback: Boolean = false,
    val sttClipAvailable: Boolean = false,
    val sttClipDurationMs: Long = 0L,
    val sttClipSampleRate: Int = 16000,
)

class DiagnosticsViewModel(
    context: Context,
    private val configRepo: ConfigRepository,
    private val statusHolder: DrivingStatusHolder,
    private val logger: AppLogger,
    private val settingsStore: SettingsStore,
    private val statusChecker: ModelCatalogStatusChecker,
    private val triggerRepo: TriggerRepository,
    private val thermalGovernor: ThermalGovernor,
    private val sttAudioStore: SessionSttAudioStore,
    private val audioPlayer: PcmAudioPlayer,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(DiagnosticsUiState())
    val state: StateFlow<DiagnosticsUiState> = _state.asStateFlow()
    @Volatile private var preferredSttMode: String = SttModelResolver.MODE_AUTO

    init {
        viewModelScope.launch {
            logger.events.collect { events ->
                val lines = events.takeLast(300).reversed().map { it.toHumanLine() }
                _state.update { it.copy(logs = lines) }
            }
        }
        viewModelScope.launch {
            statusHolder.status.collect { status -> _state.update { it.copy(status = status) } }
        }
        viewModelScope.launch {
            settingsStore.logLevel.collect { level -> _state.update { it.copy(logLevel = level) } }
        }
        viewModelScope.launch {
            settingsStore.preferredSttMode.collect { mode ->
                preferredSttMode = SttModelResolver.normalizeMode(mode)
                refreshSttStatus()
            }
        }
        viewModelScope.launch {
            thermalGovernor.action.collect { _ -> refreshSttStatus() }
        }
        viewModelScope.launch {
            sttAudioStore.clip.collect { clip ->
                _state.update { current ->
                    current.copy(
                        sttClipAvailable = clip != null,
                        sttClipDurationMs = clip?.let { it.samples.size * 1000L / it.sampleRate.coerceAtLeast(1) } ?: 0L,
                        sttClipSampleRate = clip?.sampleRate ?: 16000,
                    )
                }
            }
        }
        refreshPermissions()
        refreshSttStatus()
    }

    private fun refreshSttStatus() {
        val thermalTier = thermalGovernor.action.value.sttModelTier
        val resolved = SttModelResolver.resolve(configRepo.modelsCatalog.value, statusChecker, preferredSttMode, thermalTier)
        _state.update { current ->
            when (resolved) {
                is AppResult.Success -> {
                    val r = resolved.value
                    val summary = if (r.fallback) {
                        "${r.modelId} · FALLBACK de ${r.requestedModelId} (térmico $thermalTier) · ${SttModelResolver.normalizeMode(r.preferredMode)}"
                    } else {
                        "${r.modelId} · ${SttModelResolver.normalizeMode(r.preferredMode)} · térmico $thermalTier"
                    }
                    current.copy(sttSummary = summary, sttFallback = r.fallback)
                }
                is AppResult.Failure -> current.copy(
                    sttSummary = "Sin modelo STT instalado (importa whisper_fast o whisper_accurate)",
                    sttFallback = false,
                )
            }
        }
    }

    fun refreshPermissions() {
        val power = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val accessibilityEnabled = Settings.Secure.getString(
            appContext.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )?.split(':')?.any { it.equals("${appContext.packageName}/com.copiloto.service.CopilotoAccessibilityService", ignoreCase = true) } == true
        val permissions = listOf(
            PermissionItem("Micrófono", PermissionUtils.hasRecordAudio(appContext), ACTION_APP),
            PermissionItem("Contactos", PermissionUtils.hasReadContacts(appContext), ACTION_APP),
            PermissionItem("Teléfono", PermissionUtils.hasCallPhone(appContext), ACTION_APP),
            PermissionItem(
                "Notificaciones",
                PermissionUtils.hasNotifications(appContext),
                ACTION_NOTIFICATIONS,
            ),
            PermissionItem("Bluetooth", PermissionUtils.hasBluetoothConnect(appContext), ACTION_BLUETOOTH),
            PermissionItem(
                "Acceso a notificaciones (búfer RAM)",
                PermissionUtils.isNotificationListenerEnabled(appContext) && NotificationBufferService.isConnected(),
                ACTION_LISTENER,
                detail = if (PermissionUtils.isNotificationListenerEnabled(appContext) && !NotificationBufferService.isConnected()) "Concedido pero el servicio no está conectado" else null,
            ),
            PermissionItem(
                "Accesibilidad opcional (autoplay YouTube)",
                accessibilityEnabled,
                ACTION_ACCESSIBILITY,
                detail = "Desactivado por defecto; solo pulsa el primer resultado tras una orden de YouTube",
            ),
            PermissionItem(
                "Aparecer sobre otras apps (lanzar apps desde 2.º plano)",
                PermissionUtils.hasOverlayPermission(appContext),
                ACTION_OVERLAY,
            ),
            PermissionItem(
                "Batería sin restricciones",
                power?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false,
                ACTION_BATTERY,
            ),
        )
        val pipeline = OpenWakeWordPipeline.status(statusChecker, configRepo.modelsCatalog.value)
        _state.update {
            it.copy(
                permissions = permissions,
                pipelineReady = pipeline.ready,
                pipelineStatus = pipeline.detail,
                pipelineMissing = pipeline.missingSlots,
            )
        }
        refreshSttStatus()
    }

    fun setLogLevel(level: String) {
        viewModelScope.launch {
            settingsStore.setLogLevel(level)
            logger.setLevel(LogLevel.entries.firstOrNull { it.name == level } ?: LogLevel.INFO)
        }
    }

    fun runWavTest(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(wavBusy = true, wavResult = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("No se pudo abrir el WAV")
                    val wav = when (val parsed = WavFile.read(bytes)) {
                        is AppResult.Failure -> return@withContext "WAV inválido: ${parsed.error.message}"
                        is AppResult.Success -> parsed.value
                    }
                    if (wav.samples.isEmpty()) return@withContext "WAV sin muestras"
                    val cfg = configRepo.audioDefaults.value
                    // La compuerta SNR es solo de decisión: se calcula sobre las muestras sin filtrarlas.
                    val frame = wav.sampleRate * 10 / 1000
                    val hop = (frame / 2).coerceAtLeast(1)
                    val gate = SnrGate(cfg.snrThresholdDb, cfg.snrNoiseFloorAlpha, hangoverFrames = 2)
                    var frames = 0
                    var open = 0
                    var maxSnr = -120.0
                    var pos = 0
                    while (pos + frame <= wav.samples.size) {
                        val reading = gate.update(SnrGate.rms(wav.samples, pos, frame))
                        frames++
                        if (reading.open) open++
                        if (reading.snrDb > maxSnr) maxSnr = reading.snrDb
                        pos += hop
                    }
                    val endpoint = when (val analysis = TriggerEnrollmentUseCase.analyzeTake(wav.samples, wav.sampleRate)) {
                        is TakeAnalysis.Accepted -> "endpointing OK (${analysis.durationMs} ms, ${"%.1f".format(analysis.rmsDb)} dBFS)"
                        is TakeAnalysis.Rejected -> "endpointing rechazado [${analysis.code}]"
                    }
                    val seconds = wav.samples.size.toDouble() / wav.sampleRate
                    val openPct = if (frames > 0) open * 100.0 / frames else 0.0
                    val base = "WAV ${wav.sampleRate} Hz · ${"%.2f".format(seconds)} s · tramas=$frames · SNR abiertas=$open (${"%.1f".format(openPct)}%) · SNR máx=${"%.1f".format(maxSnr)} dB · $endpoint"
                    if (wav.sampleRate != 16000) {
                        return@withContext "$base · openWakeWord requiere 16 kHz (no se ejecuta el pipeline)"
                    }
                    val catalog = configRepo.modelsCatalog.value
                    val models = when (val r = OpenWakeWordPipeline.resolve(statusChecker, catalog)) {
                        is AppResult.Failure -> return@withContext "$base · pipeline openWakeWord no listo: ${r.error.message}"
                        is AppResult.Success -> r.value
                    }
                    val detector = when (val d = OnnxTriggerDetector.create(models.melFile, models.melSpec, models.embeddingFile, models.embeddingSpec, 1, 1)) {
                        is AppResult.Failure -> return@withContext "$base · error cargando pipeline: ${d.error.message}"
                        is AppResult.Success -> d.value
                    }
                    detector.use { det ->
                        val pcm16 = FloatArray(wav.samples.size) { i -> wav.samples[i] * 32768f }
                        val t0 = System.nanoTime()
                        val sequence = when (val s = det.embedClipSequence(pcm16)) {
                            is AppResult.Failure -> return@withContext "$base · error openWakeWord: ${s.error.message}"
                            is AppResult.Success -> s.value
                        }
                        val totalMs = (System.nanoTime() - t0) / 1_000_000.0
                        val perStepMs = totalMs / sequence.size
                        val scoreText = when (val trig = triggerRepo.loadActive(OpenWakeWordPipeline.PIPELINE_ID, OpenWakeWordPipeline.EMBEDDING_DIM)) {
                            is TriggerLoadResult.Ready -> {
                                val templates = trig.signature.positiveSequences
                                val centroidTemplate = TriggerSequenceScoring.buildCentroidTemplate(templates)
                                val peak = TriggerSequenceScoring.peakScoreOverStream(sequence, templates, centroidTemplate)
                                "cosSim máx=${"%.3f".format(peak.score)} (plantilla=${"%.3f".format(peak.templateScore)}, centroide=${"%.3f".format(peak.centroidScore)})"
                            }
                            is TriggerLoadResult.Incompatible -> "plantilla incompatible: ${trig.reason}"
                            TriggerLoadResult.None -> "sin plantilla de disparador"
                        }
                        "$base · ${models.pipelineId} · embeddings=${sequence.size} en ${"%.0f".format(totalMs)} ms (${"%.2f".format(perStepMs)} ms/paso) · $scoreText"
                    }
                }.getOrElse { "Error procesando WAV: ${it.message}" }
            }
            _state.update { it.copy(wavBusy = false, wavResult = result) }
        }
    }

    fun exportLogs(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openOutputStream(uri)?.use { out -> logger.exportTo(out) }
                        ?: throw IllegalStateException("No se pudo abrir el archivo de destino")
                }
            }
            _state.update {
                it.copy(message = if (result.isSuccess) "Logs exportados en JSONL" else "Error exportando logs: ${result.exceptionOrNull()?.message}")
            }
        }
    }

    fun playLastSttAudio() {
        val clip = sttAudioStore.current()
        if (clip == null) {
            _state.update { it.copy(message = "No hay ningún audio STT en RAM") }
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { audioPlayer.play(clip.samples, clip.sampleRate) }
            _state.update {
                it.copy(
                    message = if (result is AppResult.Success) {
                        "Reproduciendo último audio STT (${clip.samples.size * 1000L / clip.sampleRate} ms, solo RAM)"
                    } else {
                        "No se pudo reproducir el audio STT: ${(result as AppResult.Failure).error.message}"
                    },
                )
            }
        }
    }

    fun clearSttAudio() {
        sttAudioStore.clear()
        _state.update { it.copy(message = "Audio STT en RAM borrado") }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    companion object {
        const val ACTION_APP = "app"
        const val ACTION_BLUETOOTH = "bluetooth"
        const val ACTION_NOTIFICATIONS = "notifications"
        const val ACTION_LISTENER = "listener"
        const val ACTION_ACCESSIBILITY = "accessibility"
        const val ACTION_BATTERY = "battery"
        const val ACTION_OVERLAY = "overlay"
    }
}
