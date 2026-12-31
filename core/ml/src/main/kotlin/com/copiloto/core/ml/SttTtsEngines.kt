package com.copiloto.core.ml

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.DefaultDispatchersProvider
import com.copiloto.core.common.DispatchersProvider
import com.copiloto.core.common.map
import com.copiloto.core.mlnative.SherpaTtsNative
import com.copiloto.core.mlnative.WhisperNative
import java.io.File
import kotlinx.coroutines.withContext

data class TranscriptionResult(
    val text: String,
    val language: String,
    val modelId: String,
    val latencyMs: Long,
    val audioCtx: Int = WhisperDecodePlanner.MAX_AUDIO_CTX,
    val beamSize: Int = 1,
)

interface SttEngine : AutoCloseable {
    val modelId: String
    fun isLoaded(): Boolean
    suspend fun transcribe(
        samples: FloatArray,
        sampleRate: Int,
        language: String = "es",
        initialPrompt: String = "",
        threads: Int = 2,
        temperature: Float = 0.0f,
        noTimestamps: Boolean = true,
    ): AppResult<TranscriptionResult>
}

data class SynthesizedSpeech(
    val samples: FloatArray,
    val sampleRate: Int,
    val engineId: String,
    val latencyMs: Long,
)

interface TtsEngine : AutoCloseable {
    val engineId: String
    fun isAvailable(): Boolean
    suspend fun synthesize(text: String): AppResult<SynthesizedSpeech>
}

/** Construye el `initial_prompt` corto de Whisper con apps y contactos frecuentes. */
object InitialPromptBuilder {
    private const val BASE = "Órdenes en español para un asistente de coche."

    fun build(
        apps: Collection<String>,
        contacts: Collection<String>,
        maxChars: Int = 180,
        basePrompt: String? = null,
    ): String {
        val sb = StringBuilder(basePrompt?.trim()?.takeIf { it.isNotEmpty() } ?: BASE)
        val cleanApps = apps.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanApps.isNotEmpty()) {
            appendLimited(sb, " Apps: " + cleanApps.joinToString(", ") + ".", maxChars)
        }
        val cleanContacts = contacts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanContacts.isNotEmpty()) {
            appendLimited(sb, " Contactos: " + cleanContacts.joinToString(", ") + ".", maxChars)
        }
        return sb.toString()
    }

    private fun appendLimited(sb: StringBuilder, text: String, maxChars: Int) {
        if (sb.length + text.length <= maxChars) {
            sb.append(text)
        }
    }
}

/**
 * Motor STT offline sobre whisper.cpp (Q5_1 / Q8_0). Carga perezosa y liberación explícita.
 * La inferencia se serializa con un lock y se ejecuta siempre fuera del hilo principal.
 */
class WhisperCppSttEngine(
    private val modelFile: File,
    override val modelId: String,
    private val logger: AppLogger? = null,
    private val beamSize: Int = 1,
    private val useDynamicAudioCtx: Boolean = true,
    private val minAudioCtx: Int = WhisperDecodePlanner.MIN_AUDIO_CTX,
    private val maxAudioCtx: Int = WhisperDecodePlanner.MAX_AUDIO_CTX,
    private val dispatchers: DispatchersProvider = DefaultDispatchersProvider,
) : SttEngine {

    private val lock = Any()
    private var native: WhisperNative? = null

    override fun isLoaded(): Boolean = synchronized(lock) { native != null }

    fun warmUp(): AppResult<Unit> = synchronized(lock) {
        if (native != null) return AppResult.Success(Unit)
        if (!modelFile.isFile) return AppResult.Failure(AppError.NotFound("Modelo Whisper no encontrado: ${modelFile.absolutePath}"))
        val start = System.nanoTime()
        when (val created = WhisperNative.create(modelFile.absolutePath, logger)) {
            is AppResult.Success -> {
                native = created.value
                logger?.info(
                    "MODEL",
                    "STT_LOADED",
                    "Modelo Whisper cargado",
                    metrics = mapOf("loadMs" to (System.nanoTime() - start) / 1_000_000.0),
                    labels = mapOf("modelId" to modelId),
                )
                AppResult.Success(Unit)
            }
            is AppResult.Failure -> {
                logger?.warn(
                    "MODEL",
                    "STT_LOAD_FAILED",
                    "No se pudo cargar el modelo Whisper: ${created.error.message}",
                    labels = mapOf("modelId" to modelId),
                )
                created
            }
        }
    }

    override suspend fun transcribe(
        samples: FloatArray,
        sampleRate: Int,
        language: String,
        initialPrompt: String,
        threads: Int,
        temperature: Float,
        noTimestamps: Boolean,
    ): AppResult<TranscriptionResult> = withContext(dispatchers.io) {
        synchronized(lock) {
            if (native == null) {
                when (val warm = warmUp()) {
                    is AppResult.Failure -> return@synchronized warm
                    is AppResult.Success -> Unit
                }
            }
            val engine = native ?: return@synchronized AppResult.Failure(AppError.Native("Whisper no inicializado"))
            val start = System.nanoTime()
            val plan = WhisperDecodePlanner.resolve(
                sampleCount = samples.size,
                sampleRate = sampleRate,
                beamSize = beamSize,
                useDynamicAudioCtx = useDynamicAudioCtx,
                minAudioCtx = minAudioCtx,
                maxAudioCtx = maxAudioCtx,
                noTimestamps = noTimestamps,
            )
            engine.transcribe(
                samples = samples,
                sampleRate = sampleRate,
                threads = threads.coerceIn(1, 8),
                language = language,
                initialPrompt = initialPrompt,
                temperature = 0.0f,
                noTimestamps = plan.noTimestamps,
                beamSize = plan.beamSize,
                audioCtx = plan.audioCtx,
            ).map { text ->
                TranscriptionResult(
                    text = WhisperTranscriptSanitizer.clean(text),
                    language = language,
                    modelId = modelId,
                    latencyMs = (System.nanoTime() - start) / 1_000_000L,
                    audioCtx = plan.audioCtx,
                    beamSize = plan.beamSize,
                )
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            native?.close()
            native = null
        }
    }
}

/**
 * Motor TTS neuronal Piper (VITS español en ONNX) mediante puente JNI con sherpa-onnx.
 * Requiere el paquete importado: `es_ES.onnx`, `tokens.txt` y carpeta `espeak-ng-data`.
 */
class PiperTtsEngine(
    private val modelDir: File,
    private val modelFileName: String = "es_ES.onnx",
    private val tokensFileName: String = "tokens.txt",
    private val dataDirName: String = "espeak-ng-data",
    private val speakerId: Int = 0,
    private val speed: Float = 1.0f,
    private val threads: Int = 1,
    override val engineId: String = "piper",
    private val logger: AppLogger? = null,
    private val dispatchers: DispatchersProvider = DefaultDispatchersProvider,
) : TtsEngine {

    private val lock = Any()
    private var native: SherpaTtsNative? = null

    private val modelFile: File get() = File(modelDir, modelFileName)
    private val tokensFile: File get() = File(modelDir, tokensFileName)
    private val dataDir: File get() = File(modelDir, dataDirName)

    override fun isAvailable(): Boolean = synchronized(lock) {
        native != null || (modelFile.isFile && tokensFile.isFile && File(dataDir, "phontab").isFile)
    }

    private fun ensureLoaded(): AppResult<SherpaTtsNative> {
        native?.let { return AppResult.Success(it) }
        if (!modelFile.isFile) return AppResult.Failure(AppError.NotFound("Modelo Piper no encontrado: ${modelFile.absolutePath}"))
        if (!tokensFile.isFile) return AppResult.Failure(AppError.NotFound("tokens.txt de Piper no encontrado"))
        if (!File(dataDir, "phontab").isFile) return AppResult.Failure(AppError.NotFound("espeak-ng-data de Piper no encontrado"))
        return when (val created = SherpaTtsNative.create(
            modelPath = modelFile.absolutePath,
            tokensPath = tokensFile.absolutePath,
            lexiconPath = "",
            dataDir = dataDir.absolutePath,
            numThreads = threads.coerceIn(1, 2),
            logger = logger,
        )) {
            is AppResult.Success -> {
                native = created.value
                created
            }
            is AppResult.Failure -> created
        }
    }

    fun warmUp(): AppResult<Unit> = synchronized(lock) { ensureLoaded().map { } }

    override suspend fun synthesize(text: String): AppResult<SynthesizedSpeech> = withContext(dispatchers.io) {
        synchronized(lock) {
            val engine = when (val loaded = ensureLoaded()) {
                is AppResult.Failure -> return@synchronized loaded
                is AppResult.Success -> loaded.value
            }
            val start = System.nanoTime()
            engine.synthesize(text, speakerId, speed).map { samples ->
                SynthesizedSpeech(
                    samples = samples,
                    sampleRate = engine.sampleRate,
                    engineId = engineId,
                    latencyMs = (System.nanoTime() - start) / 1_000_000L,
                )
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            native?.close()
            native = null
        }
    }
}

/** Implementaciones fake para tests de dominio/servicio sin modelos reales. */
class FakeSttEngine(
    override val modelId: String = "fake_stt",
    private var nextTranscripts: ArrayDeque<String> = ArrayDeque(),
    var defaultTranscript: String = "sí",
) : SttEngine {
    data class Call(val sampleCount: Int, val sampleRate: Int, val prompt: String, val threads: Int)

    val calls = ArrayList<Call>()
    var failure: AppError? = null
    private var loaded = false

    fun enqueue(vararg transcripts: String) {
        nextTranscripts.addAll(transcripts)
    }

    override fun isLoaded(): Boolean = loaded

    override suspend fun transcribe(
        samples: FloatArray,
        sampleRate: Int,
        language: String,
        initialPrompt: String,
        threads: Int,
        temperature: Float,
        noTimestamps: Boolean,
    ): AppResult<TranscriptionResult> {
        loaded = true
        calls.add(Call(samples.size, sampleRate, initialPrompt, threads))
        failure?.let { return AppResult.Failure(it) }
        val text = nextTranscripts.removeFirstOrNull() ?: defaultTranscript
        return AppResult.Success(TranscriptionResult(text, language, modelId, 1L))
    }

    override fun close() {
        loaded = false
    }
}

class FakeTtsEngine(
    override val engineId: String = "fake_tts",
    private val sampleRate: Int = 16000,
) : TtsEngine {
    val spoken = ArrayList<String>()
    var failure: AppError? = null
    var available = true

    override fun isAvailable(): Boolean = available

    override suspend fun synthesize(text: String): AppResult<SynthesizedSpeech> {
        failure?.let { return AppResult.Failure(it) }
        spoken.add(text)
        // 50 ms de silencio es suficiente para tests de orquestación.
        return AppResult.Success(SynthesizedSpeech(FloatArray(sampleRate / 20), sampleRate, engineId, 0L))
    }

    override fun close() = Unit
}
