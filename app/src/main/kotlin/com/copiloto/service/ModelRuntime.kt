package com.copiloto.service

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.ModelsCatalogConfig
import com.copiloto.core.ml.ModelCatalogStatusChecker
import com.copiloto.core.ml.OnnxTriggerDetector
import com.copiloto.core.ml.OpenWakeWordPipeline
import com.copiloto.core.ml.PiperTtsEngine
import com.copiloto.core.ml.LoggingSttResolver
import com.copiloto.core.ml.SileroVadDetector
import com.copiloto.core.ml.SttEngine
import com.copiloto.core.ml.SttModelResolver
import com.copiloto.core.ml.TtsEngine
import com.copiloto.core.ml.TtsModelLayout
import com.copiloto.core.ml.WhisperCppSttEngine
import java.io.File

/**
 * Propiedad única de los recursos nativos pesados (ONNX embedding, Silero VAD, Whisper, Piper).
 * Todos los motores se cargan de forma perezosa y se liberan explícitamente con [releaseAll]
 * (al desarmar, desconectar el coche, pausar por llamada/calor o destruir el servicio).
 */
class ModelRuntime(
    private val modelsRoot: File,
    private val catalogProvider: () -> ModelsCatalogConfig,
    private val logger: AppLogger,
) : AutoCloseable {

    private val checker = ModelCatalogStatusChecker(modelsRoot)
    private val lock = Any()
    private val sttResolver = LoggingSttResolver(logger)

    private var detector: OnnxTriggerDetector? = null
    private var detectorKey: String? = null
    private var vad: SileroVadDetector? = null
    private val sttEngines = HashMap<String, SttEngine>()
    private var ttsEngine: TtsEngine? = null
    private var ttsModelId: String? = null

    /**
     * Carga perezosa del pipeline openWakeWord completo (melspectrogram + embedding).
     * Solo se invoca al armar el servicio con Bluetooth autorizado; cualquier fallo indica
     * exactamente qué ranura falta importar.
     */
    fun triggerDetector(intraOpThreads: Int = 1): AppResult<OnnxTriggerDetector> = synchronized(lock) {
        val catalog = catalogProvider()
        val key = "${catalog.activeProfile.melExtractor}:${catalog.activeProfile.embeddingExtractor}:$intraOpThreads"
        detector?.let { cached ->
            if (detectorKey == key) return AppResult.Success(cached)
            cached.close()
            detector = null
            detectorKey = null
        }
        val models = when (val resolved = OpenWakeWordPipeline.resolve(checker, catalog)) {
            is AppResult.Failure -> return resolved
            is AppResult.Success -> resolved.value
        }
        when (val created = OnnxTriggerDetector.create(
            melFile = models.melFile,
            melSpec = models.melSpec,
            embeddingFile = models.embeddingFile,
            embeddingSpec = models.embeddingSpec,
            intraOpThreads = intraOpThreads,
            interOpThreads = 1,
        )) {
            is AppResult.Success -> {
                detector = created.value
                detectorKey = key
                logger.info(
                    "MODEL",
                    "OWW_PIPELINE_LOADED",
                    "Pipeline openWakeWord cargado",
                    metrics = mapOf("dim" to created.value.embeddingDim.toDouble(), "stepMs" to created.value.stepMs.toDouble()),
                )
                created
            }
            is AppResult.Failure -> created
        }
    }

    /** True solo cuando melspectrogram.onnx y embedding_model.onnx están importados y presentes. */
    fun triggerPipelineReady(): Boolean =
        OpenWakeWordPipeline.status(checker, catalogProvider()).ready

    fun vad(): AppResult<SileroVadDetector> = synchronized(lock) {
        vad?.let { return AppResult.Success(it) }
        val catalog = catalogProvider()
        val modelId = catalog.activeProfile.vad
        val spec = catalog.models[modelId]
            ?: return AppResult.Failure(AppError.NotFound("Modelo VAD '$modelId' no está en el catálogo"))
        val file = checker.primaryFile(modelId, spec)
            ?: return AppResult.Failure(AppError.NotFound("Importa el modelo Silero VAD en Ajustes > Modelos"))
        when (val created = SileroVadDetector.create(file, spec, 1)) {
            is AppResult.Success -> {
                vad = created.value
                logger.info("MODEL", "VAD_LOADED", "Silero VAD cargado")
                created
            }
            is AppResult.Failure -> created
        }
    }

    /** Resuelve el Whisper efectivo (preferencia del usuario + estado térmico + fallback). */
    fun resolveStt(
        preferredMode: String = SttModelResolver.MODE_AUTO,
        thermalTier: String = "ACCURATE",
    ): AppResult<SttModelResolver.Resolution> =
        sttResolver.resolve(catalogProvider(), checker, preferredMode, thermalTier)

    fun stt(resolution: SttModelResolver.Resolution): AppResult<SttEngine> = synchronized(lock) {
        val modelId = resolution.modelId
        val catalog = catalogProvider()
        sttEngines[modelId]?.let { return AppResult.Success(it) }
        val spec = catalog.models[modelId]
            ?: return AppResult.Failure(AppError.NotFound("Modelo Whisper '$modelId' no está en el catálogo"))
        val file = checker.primaryFile(modelId, spec)
            ?: return AppResult.Failure(AppError.NotFound("Importa el modelo Whisper ($modelId) en Ajustes > Modelos"))
        val engine = WhisperCppSttEngine(
            modelFile = file,
            modelId = modelId,
            logger = logger,
            beamSize = spec.beamSize ?: 1,
            useDynamicAudioCtx = spec.useDynamicAudioCtx ?: true,
            minAudioCtx = spec.minAudioCtx ?: 256,
            maxAudioCtx = spec.maxAudioCtx ?: 1500,
        )
        sttEngines[modelId] = engine
        logger.info(
            "MODEL",
            "STT_ENGINE_READY",
            "Motor Whisper preparado para carga perezosa",
            labels = mapOf(
                "modelId" to modelId,
                "requested" to resolution.requestedModelId,
                "fallback" to resolution.fallback.toString(),
                "preferredMode" to resolution.preferredMode,
                "thermalTier" to resolution.thermalTier,
            ),
        )
        AppResult.Success(engine)
    }

    fun stt(
        thermalTier: String,
        preferredMode: String = SttModelResolver.MODE_AUTO,
    ): AppResult<SttEngine> {
        val resolution = when (val r = resolveStt(preferredMode, thermalTier)) {
            is AppResult.Failure -> return r
            is AppResult.Success -> r.value
        }
        return stt(resolution)
    }

    fun sttModelId(
        thermalTier: String = "ACCURATE",
        preferredMode: String = SttModelResolver.MODE_AUTO,
    ): String = when (val r = resolveStt(preferredMode, thermalTier)) {
        is AppResult.Success -> r.value.modelId
        is AppResult.Failure -> ""
    }

    /** Id del STT efectivo que se muestra en Inicio ("" si no hay ningún Whisper instalado). */
    fun effectiveSttModelId(
        preferredMode: String = SttModelResolver.MODE_AUTO,
        thermalTier: String = "ACCURATE",
    ): String = sttModelId(thermalTier = thermalTier, preferredMode = preferredMode)

    fun tts(): AppResult<TtsEngine> = synchronized(lock) {
        val catalog = catalogProvider()
        val modelId = catalog.activeProfile.tts
        ttsEngine?.let { if (ttsModelId == modelId) return AppResult.Success(it) else { it.close(); ttsEngine = null; ttsModelId = null } }
        val spec = catalog.models[modelId]
            ?: return AppResult.Failure(AppError.NotFound("Modelo Piper '$modelId' no está en el catálogo"))
        val modelDir = checker.modelDir(modelId)
        val layout = TtsModelLayout.resolve(modelDir, spec)
            ?: return AppResult.Failure(AppError.NotFound("El catálogo Piper no define los archivos requeridos"))
        if (!layout.model.isFile || !layout.tokens.isFile || !File(layout.dataDir, "phontab").isFile) {
            return AppResult.Failure(AppError.NotFound("Importa el paquete Piper español en Ajustes > Modelos"))
        }
        val engine = PiperTtsEngine(
            modelDir = modelDir,
            modelFileName = layout.model.name,
            tokensFileName = layout.tokens.name,
            dataDirName = layout.dataDir.name,
            speakerId = spec.speakerId ?: 0,
            speed = (spec.speed ?: 1.0).toFloat(),
            threads = 1,
            engineId = modelId,
            logger = logger,
        )
        ttsEngine = engine
        ttsModelId = modelId
        logger.info("MODEL", "TTS_ENGINE_READY", "Motor Piper preparado para carga perezosa", metrics = mapOf("engine" to 1.0))
        AppResult.Success(engine)
    }

    fun releaseAll() {
        synchronized(lock) {
            detector?.close()
            detector = null
            detectorKey = null
            vad?.close()
            vad = null
            sttEngines.values.forEach { it.close() }
            sttEngines.clear()
            ttsEngine?.close()
            ttsEngine = null
            ttsModelId = null
        }
        logger.info("MODEL", "MODELS_RELEASED", "Modelos nativos descargados de RAM")
    }

    fun loadedSummary(): String = synchronized(lock) {
        val parts = ArrayList<String>()
        detector?.let { parts.add("oww:${it.pipelineId}") }
        if (vad != null) parts.add("vad")
        if (sttEngines.isNotEmpty()) parts.add("stt:${sttEngines.keys.joinToString(",")}")
        ttsEngine?.let { parts.add("tts:$ttsModelId") }
        parts.joinToString(" ").ifEmpty { "sin modelos en RAM" }
    }

    override fun close() = releaseAll()
}
