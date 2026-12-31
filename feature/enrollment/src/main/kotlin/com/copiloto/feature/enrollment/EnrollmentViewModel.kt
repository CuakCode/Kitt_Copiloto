package com.copiloto.feature.enrollment

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.copiloto.core.audio.PcmRecorder
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.fold
import com.copiloto.core.config.ConfigRepository
import com.copiloto.core.domain.EnrollmentOutcome
import com.copiloto.core.domain.EnrollmentPlan
import com.copiloto.core.domain.RejectionCode
import com.copiloto.core.domain.TakeAnalysis
import com.copiloto.core.domain.TriggerEnrollmentUseCase
import com.copiloto.core.ml.ModelCatalogStatusChecker
import com.copiloto.core.ml.ModelImporter
import com.copiloto.core.ml.OnnxTriggerDetector
import com.copiloto.core.ml.OpenWakeWordModels
import com.copiloto.core.ml.OpenWakeWordPipeline
import com.copiloto.core.platform.PermissionUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TakeUi(
    val index: Int,
    val summary: String,
    val accepted: Boolean,
    val durationMs: Int? = null,
    val message: String? = null,
    val warning: String? = null,
)

data class EnrollmentUiState(
    val pipelineReady: Boolean = false,
    val pipelineStatus: String = "",
    val missingSlots: List<String> = emptyList(),
    val modelDetail: String = "",
    val takes: List<TakeUi> = emptyList(),
    val acceptedCount: Int = 0,
    val isRecording: Boolean = false,
    val recordingLabel: String = "",
    val recordingProgress: Float = 0f,
    val negativeRecorded: Boolean = false,
    val negativeWindows: Int = 0,
    val plan: EnrollmentPlan? = null,
    val message: String? = null,
    val saving: Boolean = false,
    val saved: Boolean = false,
    val busy: Boolean = false,
)

private data class AcceptedTake(
    val sequence: List<FloatArray>,
    val probeStream: List<FloatArray>,
    val durationMs: Int,
    val rmsDb: Double,
)

/**
 * Enrollment del disparador openWakeWord: 3-5 tomas de una palabra/frase corta +
 * calibración negativa opcional de 10 s de música del coche. Cada toma se guarda como
 * secuencia L × 96 embeddings + resumen/centroide y el identificador `openwakeword_v1`.
 */
class EnrollmentViewModel(
    context: Context,
    private val configRepo: ConfigRepository,
    private val statusChecker: ModelCatalogStatusChecker,
    private val logger: AppLogger,
    private val saver: EnrollmentSaver,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val recorder = PcmRecorder(16000)
    private var detector: OnnxTriggerDetector? = null
    private var models: OpenWakeWordModels? = null
    private var modelShaEmbedding: String? = null
    private var modelShaMel: String? = null
    private val acceptedTakes = ArrayList<AcceptedTake>()
    private val negativeStream = ArrayList<FloatArray>()

    private val _state = MutableStateFlow(EnrollmentUiState())
    val state: StateFlow<EnrollmentUiState> = _state.asStateFlow()

    init {
        refreshModel()
    }

    fun refreshModel() {
        closeDetector()
        val catalog = configRepo.modelsCatalog.value
        val status = OpenWakeWordPipeline.status(statusChecker, catalog)
        val detail = if (status.ready) {
            val models = (OpenWakeWordPipeline.resolve(statusChecker, catalog) as? AppResult.Success)?.value
            if (models != null) {
                val melSpec = models.melSpec
                val embSpec = models.embeddingSpec
                val sr = melSpec.sampleRate ?: 16000
                val step = melSpec.chunkSamples ?: 1280
                val stepMs = step * 1000 / sr
                "openWakeWord v1 · embedding ${embSpec.embeddingDim}-d · ventana ${embSpec.frames}×${embSpec.numMels} · salto $step muestras ($sr Hz, $stepMs ms)"
            } else {
                status.detail
            }
        } else {
            status.detail
        }
        _state.update {
            it.copy(
                pipelineReady = status.ready,
                pipelineStatus = status.detail,
                missingSlots = status.missingSlots,
                modelDetail = detail,
            )
        }
    }

    private fun closeDetector() {
        detector?.close()
        detector = null
        models = null
    }

    private fun ensureDetector(): AppResult<OnnxTriggerDetector> {
        detector?.let { return AppResult.Success(it) }
        val catalog = configRepo.modelsCatalog.value
        val resolved = when (val r = OpenWakeWordPipeline.resolve(statusChecker, catalog)) {
            is AppResult.Failure -> return r
            is AppResult.Success -> r.value
        }
        return when (val created = OnnxTriggerDetector.create(
            melFile = resolved.melFile,
            melSpec = resolved.melSpec,
            embeddingFile = resolved.embeddingFile,
            embeddingSpec = resolved.embeddingSpec,
            intraOpThreads = 1,
            interOpThreads = 1,
        )) {
            is AppResult.Success -> {
                models = resolved
                modelShaMel = ModelImporter.sha256Of(resolved.melFile)
                modelShaEmbedding = ModelImporter.sha256Of(resolved.embeddingFile)
                detector = created.value
                created
            }
            is AppResult.Failure -> created
        }
    }

    private fun toInt16Scale(samples: FloatArray): FloatArray = FloatArray(samples.size) { i -> samples[i] * 32768f }

    fun recordTake() {
        val s = _state.value
        if (s.isRecording || s.busy) return
        if (s.acceptedCount >= TriggerEnrollmentUseCase.MAX_TAKES) {
            _state.update { it.copy(message = "Ya tienes ${TriggerEnrollmentUseCase.MAX_TAKES} tomas aceptadas (máximo). Puedes guardar o reiniciar.") }
            return
        }
        if (!s.pipelineReady) {
            refreshModel()
            _state.update { it.copy(message = "Pipeline openWakeWord incompleto: importa las dos ranuras en Ajustes > Modelos") }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isRecording = true,
                    recordingLabel = "Grabando toma (2,5 s)… di la palabra tras empezar",
                    recordingProgress = 0f,
                    message = null,
                    saved = false,
                )
            }
            val recording = recorder.record(
                durationMs = 2500,
                hasPermission = { PermissionUtils.hasRecordAudio(appContext) },
                onLevel = { level -> _state.update { it.copy(recordingProgress = level.coerceIn(0f, 1f)) } },
            )
            if (recording is AppResult.Failure) {
                logger.warn(
                    "ENROLL",
                    "TAKE_RECORDED",
                    "No se pudo grabar la toma: ${recording.error.message}",
                    metrics = mapOf("index" to (s.takes.size + 1).toDouble(), "durationMs" to 0.0, "speechMs" to 0.0, "embeddingCount" to 0.0, "accepted" to 0.0),
                    labels = mapOf("reason" to "record_error"),
                )
                _state.update { it.copy(isRecording = false, recordingLabel = "", recordingProgress = 0f, message = recording.error.message) }
                return@launch
            }
            val analysis = TriggerEnrollmentUseCase.analyzeTake((recording as AppResult.Success).value, 16000)
            when (analysis) {
                is TakeAnalysis.Rejected -> {
                    logger.warn(
                        "ENROLL",
                        "TAKE_RECORDED",
                        "Toma rechazada: ${analysis.message}",
                        metrics = mapOf(
                            "index" to (s.takes.size + 1).toDouble(),
                            "durationMs" to (analysis.durationMs ?: 0).toDouble(),
                            "speechMs" to (analysis.durationMs ?: 0).toDouble(),
                            "embeddingCount" to 0.0,
                            "accepted" to 0.0,
                        ),
                        labels = mapOf("reason" to analysis.code.name),
                    )
                    _state.update { current ->
                        current.copy(
                            isRecording = false,
                            recordingLabel = "",
                            recordingProgress = 0f,
                            message = analysis.message,
                            takes = current.takes + TakeUi(
                                index = current.takes.size + 1,
                                summary = "Rechazada",
                                accepted = false,
                                durationMs = analysis.durationMs,
                                message = analysis.message,
                            ),
                        )
                    }
                }
                is TakeAnalysis.Accepted -> {
                    val worked: AppResult<AcceptedTake> = withContext(Dispatchers.Default) {
                        val det = when (val d = ensureDetector()) {
                            is AppResult.Failure -> return@withContext d
                            is AppResult.Success -> d.value
                        }
                        val pcm16 = toInt16Scale(analysis.samples)
                        val probe = when (val full = det.embedClipSequence(pcm16)) {
                            is AppResult.Failure -> return@withContext full
                            is AppResult.Success -> full.value
                        }
                        val template = when (val word = det.embedWordTemplateSequence(pcm16, analysis.wordStartSample, analysis.wordEndSample)) {
                            is AppResult.Failure -> return@withContext word
                            is AppResult.Success -> word.value
                        }
                        if (template.size < TriggerEnrollmentUseCase.MIN_SEQUENCE_EMBEDDINGS) {
                            return@withContext AppResult.Failure(
                                AppError.InvalidInput(
                                    "Palabra demasiado corta para openWakeWord: solo ${template.size} tramas de 80 ms (mínimo ${TriggerEnrollmentUseCase.MIN_SEQUENCE_EMBEDDINGS}); pronúnciala con más claridad",
                                ),
                            )
                        }
                        AppResult.Success(AcceptedTake(template, probe, analysis.durationMs, analysis.rmsDb))
                    }
                    if (worked is AppResult.Failure) {
                        logger.warn(
                            "ENROLL",
                            "TAKE_RECORDED",
                            "Toma rechazada al calcular embeddings: ${worked.error.message}",
                            metrics = mapOf(
                                "index" to (_state.value.takes.size + 1).toDouble(),
                                "durationMs" to analysis.durationMs.toDouble(),
                                "speechMs" to analysis.durationMs.toDouble(),
                                "embeddingCount" to 0.0,
                                "accepted" to 0.0,
                            ),
                            labels = mapOf("reason" to "embedding_error"),
                        )
                        _state.update { current ->
                            current.copy(
                                isRecording = false,
                                recordingLabel = "",
                                recordingProgress = 0f,
                                message = worked.error.message,
                                takes = current.takes + TakeUi(
                                    index = current.takes.size + 1,
                                    summary = "Rechazada",
                                    accepted = false,
                                    durationMs = analysis.durationMs,
                                    message = worked.error.message,
                                ),
                            )
                        }
                        return@launch
                    }
                    val take = (worked as AppResult.Success).value
                    val previousCount = acceptedTakes.size
                    acceptedTakes.add(take)
                    val nextCount = acceptedTakes.size
                    val atypical = TriggerEnrollmentUseCase.atypicalTakeWarning(
                        acceptedTakes.map { it.durationMs },
                        acceptedTakes.size - 1,
                    )
                    logger.info(
                        "ENROLL",
                        "TAKE_RECORDED",
                        "Toma aceptada",
                        metrics = mapOf(
                            "index" to nextCount.toDouble(),
                            "durationMs" to take.durationMs.toDouble(),
                            "speechMs" to take.durationMs.toDouble(),
                            "embeddingCount" to take.sequence.size.toDouble(),
                            "accepted" to 1.0,
                        ),
                        labels = mapOf("reason" to if (atypical != null) "atypical_duration" else "ok"),
                    )
                    if (atypical != null) {
                        logger.warn(
                            "ENROLL",
                            "TAKE_ATYPICAL",
                            atypical,
                            metrics = mapOf("index" to nextCount.toDouble(), "durationMs" to take.durationMs.toDouble()),
                        )
                    }
                    _state.update { current ->
                        current.copy(
                            isRecording = false,
                            recordingLabel = "",
                            recordingProgress = 0f,
                            acceptedCount = nextCount,
                            message = if (take.sequence.size < TriggerEnrollmentUseCase.RECOMMENDED_MIN_SEQUENCE) {
                                "Toma aceptada pero muy corta (${take.sequence.size} tramas de 80 ms); para mejor precisión pronuncia la palabra algo más despacio"
                            } else null,
                            saved = false,
                            takes = current.takes + TakeUi(
                                index = previousCount + 1,
                                summary = "Aceptada · ${take.durationMs} ms · L=${take.sequence.size} · ${"%.1f".format(take.rmsDb)} dBFS",
                                accepted = true,
                                durationMs = take.durationMs,
                                warning = atypical,
                            ),
                        )
                    }
                    refreshTakeWarnings()
                    recomputePlan()
                }
            }
        }
    }

    fun recordNegative() {
        val s = _state.value
        if (s.isRecording || s.busy) return
        if (!s.pipelineReady) {
            refreshModel()
            _state.update { it.copy(message = "Pipeline openWakeWord incompleto: importa las dos ranuras en Ajustes > Modelos") }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isRecording = true,
                    recordingLabel = "Grabando 10 s de música del coche…",
                    recordingProgress = 0f,
                    message = null,
                    saved = false,
                )
            }
            val recording = recorder.record(
                durationMs = TriggerEnrollmentUseCase.NEGATIVE_CALIBRATION_MS,
                hasPermission = { PermissionUtils.hasRecordAudio(appContext) },
                onLevel = { level -> _state.update { it.copy(recordingProgress = level.coerceIn(0f, 1f)) } },
            )
            if (recording is AppResult.Failure) {
                logger.warn(
                    "ENROLL",
                    "NEGATIVE_RECORDED",
                    "No se pudo grabar la calibración musical: ${recording.error.message}",
                    metrics = mapOf(
                        "durationMs" to TriggerEnrollmentUseCase.NEGATIVE_CALIBRATION_MS.toDouble(),
                        "embeddingCount" to 0.0,
                        "accepted" to 0.0,
                    ),
                    labels = mapOf("reason" to "record_error"),
                )
                _state.update { it.copy(isRecording = false, recordingLabel = "", recordingProgress = 0f, message = recording.error.message) }
                return@launch
            }
            val audio = (recording as AppResult.Success).value
            val extraction: AppResult<List<FloatArray>> = withContext(Dispatchers.Default) {
                val det = when (val d = ensureDetector()) {
                    is AppResult.Failure -> return@withContext d
                    is AppResult.Success -> d.value
                }
                when (val embedded = det.embedClipSequence(toInt16Scale(audio))) {
                    is AppResult.Failure -> embedded
                    is AppResult.Success -> AppResult.Success(embedded.value)
                }
            }
            if (extraction is AppResult.Failure) {
                logger.warn(
                    "ENROLL",
                    "NEGATIVE_RECORDED",
                    "No se calcularon embeddings de la calibración musical: ${extraction.error.message}",
                    metrics = mapOf(
                        "durationMs" to TriggerEnrollmentUseCase.NEGATIVE_CALIBRATION_MS.toDouble(),
                        "embeddingCount" to 0.0,
                        "accepted" to 0.0,
                    ),
                    labels = mapOf("reason" to "embedding_error"),
                )
                _state.update { it.copy(isRecording = false, recordingLabel = "", recordingProgress = 0f, message = extraction.error.message) }
                return@launch
            }
            val stream = (extraction as AppResult.Success).value
            negativeStream.clear()
            negativeStream.addAll(stream)
            logger.info(
                "ENROLL",
                "NEGATIVE_RECORDED",
                "Calibración musical procesada",
                metrics = mapOf(
                    "durationMs" to TriggerEnrollmentUseCase.NEGATIVE_CALIBRATION_MS.toDouble(),
                    "embeddingCount" to stream.size.toDouble(),
                    "accepted" to if (stream.isNotEmpty()) 1.0 else 0.0,
                ),
                labels = mapOf("reason" to if (stream.isNotEmpty()) "ok" else "empty"),
            )
            _state.update {
                it.copy(
                    isRecording = false,
                    recordingLabel = "",
                    recordingProgress = 0f,
                    negativeRecorded = stream.isNotEmpty(),
                    negativeWindows = stream.size,
                    message = if (stream.isEmpty()) "No se pudieron calcular embeddings de la calibración musical" else null,
                )
            }
            recomputePlan()
        }
    }

    private fun recomputePlan() {
        val spec = models?.embeddingSpec ?: configRepo.modelsCatalog.value.models[configRepo.modelsCatalog.value.activeProfile.embeddingExtractor]
        val defaultThreshold = spec?.defaultThreshold ?: TriggerEnrollmentUseCase.DEFAULT_THRESHOLD
        val minConsecutive = spec?.minConsecutiveWindows ?: 2
        val outcome = TriggerEnrollmentUseCase.buildPlan(
            positiveSequences = acceptedTakes.map { it.sequence },
            positiveProbeStreams = acceptedTakes.map { it.probeStream },
            negativeStream = negativeStream,
            defaultThreshold = defaultThreshold,
            minConsecutiveWindows = minConsecutive,
            pipelineId = OpenWakeWordPipeline.PIPELINE_ID,
            embeddingDim = OpenWakeWordPipeline.EMBEDDING_DIM,
        )
        when (outcome) {
            is EnrollmentOutcome.Ready -> {
                _state.update {
                    it.copy(
                        plan = outcome.plan,
                        acceptedCount = acceptedTakes.size,
                        message = if (acceptedTakes.size < TriggerEnrollmentUseCase.MIN_TAKES) {
                            "Graba al menos ${TriggerEnrollmentUseCase.MIN_TAKES} tomas válidas"
                        } else null,
                        saved = false,
                    )
                }
            }
            is EnrollmentOutcome.Invalid -> {
                _state.update {
                    it.copy(
                        plan = null,
                        acceptedCount = acceptedTakes.size,
                        message = if (outcome.code == RejectionCode.FEW_TAKES) null else outcome.message,
                        saved = false,
                    )
                }
            }
        }
    }

    private fun refreshTakeWarnings() {
        val durations = acceptedTakes.map { it.durationMs }
        _state.update { current ->
            var ordinal = -1
            val updated = current.takes.map { take ->
                if (!take.accepted) {
                    take
                } else {
                    ordinal++
                    take.copy(warning = TriggerEnrollmentUseCase.atypicalTakeWarning(durations, ordinal))
                }
            }
            current.copy(takes = updated)
        }
    }

    fun removeLastTake() {
        if (_state.value.isRecording || _state.value.busy) return
        if (acceptedTakes.isEmpty()) return
        acceptedTakes.removeAt(acceptedTakes.size - 1)
        negativeStream.clear()
        _state.update { current ->
            val remaining = current.takes.toMutableList()
            val lastAcceptedIndex = remaining.indexOfLast { it.accepted }
            if (lastAcceptedIndex >= 0) remaining.removeAt(lastAcceptedIndex)
            current.copy(
                takes = remaining,
                acceptedCount = acceptedTakes.size,
                negativeRecorded = false,
                negativeWindows = 0,
                saved = false,
            )
        }
        refreshTakeWarnings()
        recomputePlan()
    }

    fun resetAll() {
        if (_state.value.isRecording || _state.value.busy) return
        acceptedTakes.clear()
        negativeStream.clear()
        _state.update {
            EnrollmentUiState(
                pipelineReady = it.pipelineReady,
                pipelineStatus = it.pipelineStatus,
                missingSlots = it.missingSlots,
                modelDetail = it.modelDetail,
            )
        }
        refreshModel()
    }

    fun save() {
        val s = _state.value
        if (s.saving) return
        val catalog = configRepo.modelsCatalog.value
        val spec = models?.embeddingSpec ?: catalog.models[catalog.activeProfile.embeddingExtractor]
        val defaultThreshold = spec?.defaultThreshold ?: TriggerEnrollmentUseCase.DEFAULT_THRESHOLD
        val thresholdText = "%.2f".format(defaultThreshold).replace('.', ',')
        val noNegativeWarning =
            "Guardado sin calibración de música. Se usará el umbral por defecto ($thresholdText). Graba 10 s de música más adelante si notas falsos positivos."

        fun rejectSaving(reason: String, message: String) {
            logger.info(
                "ENROLL",
                "SAVE_START",
                "Intento de guardado rechazado",
                metrics = mapOf(
                    "takes" to acceptedTakes.size.toDouble(),
                    "hasNegative" to if (negativeStream.isNotEmpty()) 1.0 else 0.0,
                ),
            )
            saver.reject(reason, message)
            _state.update { it.copy(message = message, saved = false) }
        }

        val plan = s.plan
        if (plan == null) {
            val msg = if (acceptedTakes.size < TriggerEnrollmentUseCase.MIN_TAKES) {
                "No se puede guardar: graba al menos ${TriggerEnrollmentUseCase.MIN_TAKES} tomas válidas (hay ${acceptedTakes.size})"
            } else {
                s.message?.takeIf { it.isNotBlank() } ?: "No hay un plan de enrollment válido; revisa las tomas"
            }
            rejectSaving("plan_no_valido", msg)
            return
        }
        if (acceptedTakes.size < TriggerEnrollmentUseCase.MIN_TAKES) {
            rejectSaving(
                "tomas_insuficientes",
                "No se puede guardar: se necesitan al menos ${TriggerEnrollmentUseCase.MIN_TAKES} tomas válidas (hay ${acceptedTakes.size})",
            )
            return
        }
        val resolvedModels = models
        if (resolvedModels == null) {
            rejectSaving("pipeline_no_cargado", "Vuelve a abrir la pantalla para cargar el pipeline openWakeWord")
            return
        }
        val takesSnapshot = acceptedTakes.map { take -> EnrollmentSaveTake(take.sequence, take.durationMs, take.rmsDb) }
        val hasNegative = negativeStream.isNotEmpty() && plan.calibratedWithNegative
        viewModelScope.launch {
            _state.update { it.copy(saving = true, message = null) }
            val request = EnrollmentSaveRequest(
                plan = plan,
                takes = takesSnapshot,
                pipelineId = resolvedModels.pipelineId,
                embeddingDim = OpenWakeWordPipeline.EMBEDDING_DIM,
                modelId = catalog.activeProfile.embeddingExtractor,
                modelSha256 = modelShaEmbedding,
                melModelSha256 = modelShaMel,
                hasNegative = hasNegative,
            )
            val outcome = withContext(Dispatchers.IO) { saver.save(request) }
            outcome.fold(
                onSuccess = {
                    val warning = if (hasNegative) "" else " $noNegativeWarning"
                    _state.update { current ->
                        current.copy(
                            saving = false,
                            saved = true,
                            message = "Disparador openWakeWord guardado (umbral ${"%.2f".format(plan.threshold)} · ${takesSnapshot.size} tomas · ${plan.pipelineId}).$warning",
                        )
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            saving = false,
                            saved = false,
                            message = "No se pudo guardar: ${error.message}",
                        )
                    }
                },
            )
        }
    }

    override fun onCleared() {
        closeDetector()
        super.onCleared()
    }
}
