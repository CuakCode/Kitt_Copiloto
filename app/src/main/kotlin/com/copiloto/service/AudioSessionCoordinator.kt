package com.copiloto.service

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.MediaRecorder
import com.copiloto.core.audio.AudioCaptureSpec
import com.copiloto.core.audio.AudioRecordController
import com.copiloto.core.audio.AudioRingBuffer
import com.copiloto.core.audio.CaptureWaitResult
import com.copiloto.core.audio.MicRoutingManager
import com.copiloto.core.audio.awaitCaptureWindow
import com.copiloto.core.audio.captureCancelled
import com.copiloto.core.audio.PcmOps
import com.copiloto.core.audio.PcmSource
import com.copiloto.core.audio.SnrGate
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.AudioDefaultsConfig
import com.copiloto.core.ml.OnnxTriggerDetector
import com.copiloto.core.ml.SileroVadDetector
import com.copiloto.core.ml.TriggerVoter
import com.copiloto.core.ml.VadSegmenter
import com.copiloto.core.platform.AudioMode
import com.copiloto.core.platform.PermissionUtils
import com.copiloto.core.database.TriggerSignature
import com.copiloto.core.domain.EmbeddingRing
import com.copiloto.core.domain.TriggerSequenceScoring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * Único dueño de AudioRecord y de los búferes PCM del servicio.
 *
 * Hilo de audio (callback de AudioRecordController): conversión PCM16->float, escritura en
 * el ring buffer sin filtrar y compuerta SNR paralela, todo sobre arrays preasignados
 * (cero heap). Hilo de detección/captura (corrutinas): lee el ring buffer, ejecuta el
 * pipeline openWakeWord (mel siempre, embedding condicionado por la SNR) y VAD.
 */
class AudioSessionCoordinator(
    private val context: Context,
    private val configProvider: () -> AudioDefaultsConfig,
    private val logger: AppLogger,
    private val micRouting: MicRoutingManager,
    private val preferredMicIdProvider: () -> String?,
    private val onCaptureError: (AppError) -> Unit,
    private val audioModeProvider: () -> AudioMode = { AudioMode.STANDARD },
) : AutoCloseable {

    private val sampleRate = 16000
    private val config = configProvider()
    private val frameSamples = sampleRate * config.frameMs / 1000
    private val ringCapacity = (sampleRate * config.ringBufferSeconds).toInt().coerceIn(sampleRate, sampleRate * 10)

    private val rawRing = AudioRingBuffer(ringCapacity)

    // Buffers del hilo de audio (asignados una sola vez).
    private val rawFrame = FloatArray(frameSamples)
    private val snrGate = SnrGate(config.snrThresholdDb, config.snrNoiseFloorAlpha, hangoverFrames = 2)

    // Bloque PCM en escala int16 float32 para openWakeWord (el hilo de detección lo reutiliza).
    private val owwChunk = FloatArray(config.triggerStepSamples.coerceAtLeast(160))

    // Buffer de captura de voz (maxListenMs + margen).
    private val captureBuffer = FloatArray(sampleRate * ((config.maxListenMs + 1200).coerceAtMost(16000).toInt()) / 1000)

    private val lock = Any()
    private var source: PcmSource? = null

    @Volatile
    private var lastGateOpenSeq: Long = 0L

    @Volatile
    private var lastRmsLinear: Float = 0f

    @Volatile
    private var lastSnrDb: Double = 0.0

    @Volatile
    private var activeAudioSourceName: String = config.captureAudioSource

    @Volatile
    private var activeAudioModeName: String = AudioMode.STANDARD.id

    @Volatile
    private var activeNoiseSuppressor: Boolean = false

    @Volatile
    private var activeEchoCanceler: Boolean = false

    private val frameListener: (ShortArray, Int) -> Unit = { shorts, count ->
        // HILO DE AUDIO: sin asignaciones de heap. La señal se guarda SIN filtrar y en escala
        // [-1,1] (VAD/Whisper); openWakeWord recibe la reversión exacta a escala int16 al leer.
        // SnrGate es una compuerta paralela de solo lectura: no modifica las muestras.
        val n = minOf(count, frameSamples)
        PcmOps.shortsToFloats(shorts, n, rawFrame)
        rawRing.write(rawFrame, 0, n)
        val rms = SnrGate.rms(rawFrame, 0, n)
        snrGate.updateInPlace(rms)
        lastRmsLinear = rms.toFloat()
        lastSnrDb = snrGate.lastSnrDb
        if (snrGate.lastOpen) lastGateOpenSeq = rawRing.totalWritten()
    }

    private val errorListener: (AppError) -> Unit = { error ->
        logger.error("AUDIO", "CAPTURE_ERROR", "Error de captura: ${error.message}")
        onCaptureError(error)
    }

    /**
     * Captura base para el bucle openWakeWord: PCM crudo, sin efectos de voz.
     * openWakeWord nunca usa NoiseSuppressor/AcousticEchoCanceler ni el HPF de Whisper.
     */
    fun startCapture(): AppResult<Unit> = startCaptureInternal(forSpeech = false)

    /**
     * Captura de la orden (LISTENING/confirmación): reinicia AudioRecord con el modo de audio
     * seleccionado (HPF se aplica en Whisper; NS/AEC se adjuntan solo a esta captura).
     */
    fun startCaptureForSpeech(): AppResult<Unit> {
        stopCapture()
        return startCaptureInternal(forSpeech = true)
    }

    private fun startCaptureInternal(forSpeech: Boolean): AppResult<Unit> = synchronized(lock) {
        if (source != null) return AppResult.Success(Unit)
        val cfg = configProvider()
        snrGate.setThreshold(cfg.snrThresholdDb)
        snrGate.reset()
        rawRing.clear()
        lastGateOpenSeq = 0L
        val mode = if (forSpeech) audioModeProvider() else AudioMode.STANDARD
        val requestedSource = when {
            forSpeech && mode == AudioMode.SPEAKER_MUSIC -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            forSpeech -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            cfg.captureAudioSource.equals("MIC", ignoreCase = true) -> MediaRecorder.AudioSource.MIC
            else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val enableNs = forSpeech && mode != AudioMode.STANDARD
        val enableAec = forSpeech && mode == AudioMode.SPEAKER_MUSIC
        val controller = AudioRecordController(
            spec = AudioCaptureSpec(
                sampleRate = sampleRate,
                frameMs = cfg.frameMs.coerceIn(10, 40),
                audioSource = requestedSource,
                enableNoiseSuppressor = enableNs,
                enableEchoCanceler = enableAec,
            ),
            hasPermission = { PermissionUtils.hasRecordAudio(context) },
            preferredDeviceProvider = {
                val preferred: AudioDeviceInfo? = micRouting.selectPreferredInput(preferredMicIdProvider(), preferBluetoothSco = false)
                preferred
            },
        )
        when (val started = controller.start(frameListener, errorListener)) {
            is AppResult.Success -> {
                source = controller
                activeAudioSourceName = audioSourceName(controller.activeAudioSource)
                activeAudioModeName = mode.id
                activeNoiseSuppressor = controller.noiseSuppressorActive
                activeEchoCanceler = controller.echoCancelerActive
                val hpfEnabled = cfg.hpfCutoffHz > 0.0
                logger.info(
                    "AUDIO",
                    "CAPTURE_STARTED",
                    "Captura de micrófono iniciada",
                    metrics = mapOf(
                        "frameMs" to cfg.frameMs.toDouble(),
                        "hpfCutoffHz" to cfg.hpfCutoffHz,
                        "hpfEnabled" to if (hpfEnabled) 1.0 else 0.0,
                        "nsActive" to if (activeNoiseSuppressor) 1.0 else 0.0,
                        "aecActive" to if (activeEchoCanceler) 1.0 else 0.0,
                    ),
                    labels = mapOf(
                        "audioSource" to activeAudioSourceName,
                        "requestedAudioSource" to audioSourceName(requestedSource),
                        "audioMode" to activeAudioModeName,
                        "hpfEnabled" to hpfEnabled.toString(),
                        "nsActive" to activeNoiseSuppressor.toString(),
                        "aecActive" to activeEchoCanceler.toString(),
                    ),
                )
                AppResult.Success(Unit)
            }
            is AppResult.Failure -> {
                controller.stop()
                started
            }
        }
    }

    fun stopCapture() {
        val current: PcmSource?
        synchronized(lock) {
            current = source
            source = null
        }
        current?.stop()
        activeNoiseSuppressor = false
        activeEchoCanceler = false
        logger.debug("AUDIO", "CAPTURE_STOPPED", "Captura detenida")
    }

    /**
     * Limpia el estado de Silero VAD y el búfer circular (pre-roll) antes de abrir la
     * captura de la orden. Se invoca tras el chime de activación y su margen de eco.
     */
    fun resetSpeechState(vad: SileroVadDetector? = null) {
        vad?.reset()
        synchronized(lock) {
            rawRing.clear()
            snrGate.reset()
            lastGateOpenSeq = 0L
        }
    }

    fun isCapturing(): Boolean = synchronized(lock) { source != null }

    fun currentSnrDb(): Double = lastSnrDb

    fun currentLevel(): Float = lastRmsLinear

    fun totalWritten(): Long = rawRing.totalWritten()

    private fun audioSourceName(source: Int): String = when (source) {
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        MediaRecorder.AudioSource.MIC -> "MIC"
        else -> "SOURCE_$source"
    }

    private fun gateOpenRecently(): Boolean {
        val total = rawRing.totalWritten()
        return total - lastGateOpenSeq <= sampleRate / 10L
    }

    data class TriggerMetrics(
        val score: Double,
        val templateScore: Double,
        val centroidScore: Double,
        val snrDb: Double,
        val level: Float,
        val melMs: Double,
        val embMs: Double,
        val evaluated: Boolean,
        val pipelineId: String,
    )

    sealed interface TriggerWaitResult {
        data class Detected(
            val score: Double,
            val snrDb: Double,
            val templateScore: Double,
            val centroidScore: Double,
            val melMs: Double,
            val embMs: Double,
        ) : TriggerWaitResult

        data object Cancelled : TriggerWaitResult
        data class Failed(val error: AppError) : TriggerWaitResult
    }

    /**
     * Espera al disparador mientras el servicio está armado con el pipeline openWakeWord.
     *
     * - `melspectrogram.onnx` se ejecuta SIEMPRE cada 1280 muestras (80 ms) para no romper la
     *   continuidad de las 76 tramas Mel, incluso si la compuerta SNR está cerrada.
     * - `embedding_model.onnx` solo se ejecuta cuando la compuerta SNR está abierta (ahorro de
     *   CPU en silencio/ruido plano) y cada `evalEverySteps` pasos según el perfil térmico.
     * - La puntuación es la media coseno temporal alineada contra las secuencias plantilla y
     *   el centroide, con votación de `minConsecutiveWindows` ventanas consecutivas.
     */
    suspend fun awaitTrigger(
        detector: OnnxTriggerDetector,
        signature: TriggerSignature,
        threshold: Double,
        evalEverySteps: Int,
        shouldStop: () -> Boolean,
        onMetrics: (TriggerMetrics) -> Unit,
    ): TriggerWaitResult = withContext(Dispatchers.Default) {
        val templates = signature.positiveSequences
        if (templates.isEmpty()) {
            return@withContext TriggerWaitResult.Failed(AppError.InvalidInput("Plantilla de disparador vacía"))
        }
        val centroidTemplate = TriggerSequenceScoring.buildCentroidTemplate(templates)
        val maxTemplateLen = maxOf(templates.maxOf { it.size }, centroidTemplate.size)
        val tolerancia = TriggerSequenceScoring.DEFAULT_SHIFT_TOLERANCE
        val ring = EmbeddingRing(
            capacity = maxOf(64, maxTemplateLen + 2 * tolerancia + 2),
            dim = detector.embeddingDim,
        )
        val outEmbedding = FloatArray(detector.embeddingDim)
        val stepSamples = detector.chunkSamples
        if (owwChunk.size < stepSamples) {
            return@withContext TriggerWaitResult.Failed(AppError.Model("Búfer PCM openWakeWord insuficiente (${owwChunk.size} < $stepSamples)"))
        }
        val voter = TriggerVoter(
            minConsecutive = detector.spec.minConsecutiveWindows ?: 2,
            releaseThreshold = threshold * 0.8,
        )
        val stride = evalEverySteps.coerceAtLeast(1)
        detector.reset()
        var nextSeq = rawRing.totalWritten()
        var melErrors = 0
        var embErrors = 0
        var stepIndex = 0L
        while (currentCoroutineContext().isActive && !shouldStop()) {
            if (rawRing.totalWritten() - nextSeq < stepSamples) {
                delay(10)
                continue
            }
            val read = rawRing.readRange(nextSeq, owwChunk, 0, stepSamples)
            if (read < stepSamples) {
                delay(5)
                continue
            }
            nextSeq += stepSamples
            // Reversión exacta a escala int16 float32 (-32768..32767): openWakeWord no usa [-1,1].
            PcmOps.floatsToInt16ScaleInPlace(owwChunk, stepSamples)

            val tMel = System.nanoTime()
            when (val mel = detector.processMelStep(owwChunk, 0, stepSamples)) {
                is AppResult.Failure -> {
                    melErrors++
                    logger.warn("TRIGGER", "MEL_ERROR", "Fallo en melspectrogram ($melErrors): ${mel.error.message}")
                    if (melErrors >= 3) return@withContext TriggerWaitResult.Failed(mel.error)
                    continue
                }
                is AppResult.Success -> melErrors = 0
            }
            val melMs = (System.nanoTime() - tMel) / 1_000_000.0
            stepIndex++

            val gateOpen = gateOpenRecently()
            if (!gateOpen) {
                // Sin SNR suficiente no se ejecuta embedding_model.onnx; el mel sigue avanzando.
                voter.observe(0.0, threshold)
                if (stepIndex % 5L == 0L) {
                    onMetrics(
                        TriggerMetrics(
                            score = 0.0,
                            templateScore = 0.0,
                            centroidScore = 0.0,
                            snrDb = lastSnrDb,
                            level = lastRmsLinear,
                            melMs = melMs,
                            embMs = 0.0,
                            evaluated = false,
                            pipelineId = detector.pipelineId,
                        ),
                    )
                }
                continue
            }
            if ((stepIndex - 1) % stride != 0L) continue

            val tEmb = System.nanoTime()
            when (val emb = detector.computeEmbedding(outEmbedding)) {
                is AppResult.Failure -> {
                    embErrors++
                    logger.warn("TRIGGER", "EMBED_ERROR", "Fallo en embedding_model ($embErrors): ${emb.error.message}")
                    if (embErrors >= 3) return@withContext TriggerWaitResult.Failed(emb.error)
                    continue
                }
                is AppResult.Success -> embErrors = 0
            }
            val embMs = (System.nanoTime() - tEmb) / 1_000_000.0
            ring.push(outEmbedding)
            val streamScore = TriggerSequenceScoring.scoreRing(ring, templates, centroidTemplate)
            val snr = lastSnrDb
            onMetrics(
                TriggerMetrics(
                    score = streamScore.score,
                    templateScore = streamScore.templateScore,
                    centroidScore = streamScore.centroidScore,
                    snrDb = snr,
                    level = lastRmsLinear,
                    melMs = melMs,
                    embMs = embMs,
                    evaluated = true,
                    pipelineId = detector.pipelineId,
                ),
            )
            if (voter.observe(streamScore.score, threshold)) {
                return@withContext TriggerWaitResult.Detected(
                    score = streamScore.score,
                    snrDb = snr,
                    templateScore = streamScore.templateScore,
                    centroidScore = streamScore.centroidScore,
                    melMs = melMs,
                    embMs = embMs,
                )
            }
        }
        TriggerWaitResult.Cancelled
    }

    data class SpeechCaptureResult(
        val hadSpeech: Boolean,
        val samples: FloatArray,
        val sampleRate: Int,
        val durationMs: Int,
        val speechMs: Int,
        val preRollMs: Int = 0,
        val postRollMs: Int = 0,
        val audioSource: String = "VOICE_RECOGNITION",
        val audioMode: String = AudioMode.STANDARD.id,
        val hpfEnabled: Boolean = true,
        val noiseSuppressorActive: Boolean = false,
        val echoCancelerActive: Boolean = false,
    )

    /**
     * Ventana de escucha gobernada por Silero VAD. Copia las ventanas de 512 muestras del
     * ring buffer a un búfer de captura preasignado y termina por silencio, tope o ausencia de voz.
     */
    suspend fun captureSpeech(
        vad: SileroVadDetector,
        maxListenMs: Int,
        silenceMs: Int? = null,
        minSpeechMs: Int? = null,
        threshold: Double? = null,
        onProgress: (elapsedMs: Int, speechMs: Int, probability: Double) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): AppResult<SpeechCaptureResult> = withContext(Dispatchers.Default) {
        val cfg = configProvider()
        val hpfEnabled = cfg.hpfCutoffHz > 0.0
        val maxMs = maxListenMs.coerceIn(500, 15000)
        val windowSize = 512
        val window = FloatArray(windowSize)
        val started = System.nanoTime()
        val deadlineNs = started + (maxMs + 2000L) * 1_000_000L
        // Pre-roll: incluye audio previo al inicio de la ventana de captura (hasta vadPreRollMs)
        // para no amputar el ataque de consonantes como /p/ en "Pon".
        val preRollSamples = (sampleRate.toLong() * cfg.vadPreRollMs.coerceIn(0, 1000) / 1000L)
        var nextSeq = (rawRing.totalWritten() - preRollSamples).coerceAtLeast(0L)
        var writeOffset = 0
        vad.reset()
        val segmenter = VadSegmenter(
            frameMs = 32,
            threshold = (threshold ?: cfg.vadThreshold).toDouble(),
            negativeThreshold = ((threshold ?: cfg.vadThreshold) * 0.7).coerceAtLeast(0.2),
            silenceMs = silenceMs ?: cfg.vadSilenceMs.toInt(),
            minSpeechMs = minSpeechMs ?: cfg.vadMinSpeechMs.toInt(),
            maxListenMs = maxMs,
        )
        var lastUpdate = VadSegmenter.Update(VadSegmenter.Event.NONE, 0, 0, 0, false)
        while (!segmenter.isFinished()) {
            currentCoroutineContext().ensureActive()
            if (shouldStop()) captureCancelled()
            val total = rawRing.totalWritten()
            if (total - nextSeq < windowSize) {
                when (
                    awaitCaptureWindow(
                        deadlineNanos = deadlineNs,
                        pollMs = 16L,
                        hasWindow = { rawRing.totalWritten() - nextSeq >= windowSize },
                        shouldStop = shouldStop,
                    )
                ) {
                    CaptureWaitResult.Ready -> Unit
                    CaptureWaitResult.Cancelled -> captureCancelled()
                    CaptureWaitResult.TimedOut -> return@withContext AppResult.Failure(
                        AppError.Audio("La captura de voz no recibió audio a tiempo"),
                    )
                }
            }
            if (shouldStop()) captureCancelled()
            val copied = rawRing.readRange(nextSeq, window, 0, windowSize)
            if (copied < windowSize) {
                delay(8)
                continue
            }
            nextSeq += windowSize
            if (writeOffset + windowSize <= captureBuffer.size) {
                System.arraycopy(window, 0, captureBuffer, writeOffset, windowSize)
                writeOffset += windowSize
            }
            val prob = when (val v = vad.process(window)) {
                is AppResult.Failure -> return@withContext v
                is AppResult.Success -> v.value
            }
            lastUpdate = segmenter.update(prob)
            if (lastUpdate.elapsedMs % 256 == 0) onProgress(lastUpdate.elapsedMs, lastUpdate.speechMs, prob)
        }
        if (!segmenter.hasSpeech()) {
            onProgress(lastUpdate.elapsedMs, 0, 0.0)
            return@withContext AppResult.Success(
                SpeechCaptureResult(
                    hadSpeech = false,
                    samples = FloatArray(0),
                    sampleRate = sampleRate,
                    durationMs = lastUpdate.elapsedMs,
                    speechMs = 0,
                    preRollMs = cfg.vadPreRollMs,
                    postRollMs = cfg.vadPostRollMs,
                    audioSource = activeAudioSourceName,
                    audioMode = activeAudioModeName,
                    hpfEnabled = hpfEnabled,
                    noiseSuppressorActive = activeNoiseSuppressor,
                    echoCancelerActive = activeEchoCanceler,
                ),
            )
        }
        // Recorta el silencio final conservando vadPostRollMs (por defecto 450 ms) tras la voz
        // para no amputar el final de títulos en inglés u órdenes con cola.
        val postRollMs = cfg.vadPostRollMs.coerceIn(0, 1000)
        val silenceToDrop = maxOf(0, lastUpdate.trailingSilenceMs - postRollMs)
        val cutSamples = minOf(writeOffset.toLong(), (lastUpdate.elapsedMs.toLong() - silenceToDrop) * sampleRate / 1000L)
        val finalSamples = maxOf(0, cutSamples.toInt()).coerceAtMost(writeOffset)
        val out = captureBuffer.copyOf(maxOf(finalSamples, 1))
        onProgress(lastUpdate.elapsedMs, lastUpdate.speechMs, 1.0)
        AppResult.Success(
            SpeechCaptureResult(
                hadSpeech = true,
                samples = out,
                sampleRate = sampleRate,
                durationMs = finalSamples * 1000 / sampleRate,
                speechMs = lastUpdate.speechMs,
                preRollMs = cfg.vadPreRollMs,
                postRollMs = postRollMs,
                audioSource = activeAudioSourceName,
                audioMode = activeAudioModeName,
                hpfEnabled = hpfEnabled,
                noiseSuppressorActive = activeNoiseSuppressor,
                echoCancelerActive = activeEchoCanceler,
            ),
        )
    }

    override fun close() {
        stopCapture()
    }
}
