package com.copiloto.core.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.ModelKind
import com.copiloto.core.config.ModelSpec
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Primera etapa del pipeline openWakeWord: `melspectrogram.onnx`.
 *
 * Contrato oficial (openWakeWord v0.5.1):
 *  - Entrada `input` float32 `[batch, context(480) + chunk(1280)]` con PCM 16 kHz en escala int16
 *    (-32768..32767), SIN normalizar a [-1,1] y SIN filtro paso banda.
 *  - Salida `output` float32 `[batch, 1, 8, 32]`: 8 tramas Mel de 32 bandas por bloque de 80 ms.
 *  - Cada trama se transforma con `x * scale + offset` (por defecto `x / 10 + 2`).
 *  - El búfer de tramas se inicializa con unos (comportamiento oficial) para permitir
 *    embeddings desde el primer paso sin esperar 76 tramas.
 *
 * Todos los buffers (contexto PCM, anillo Mel, FloatBuffer directo de entrada y salida)
 * se reservan una vez; `processChunk` no asigna memoria en el bucle de inferencia.
 */
class OpenWakeWordMelExtractor private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val spec: ModelSpec,
    val inputName: String,
    val outputName: String,
) : AutoCloseable {

    val sampleRate: Int = spec.sampleRate ?: 16000
    val chunkSamples: Int = spec.chunkSamples ?: 1280
    val contextSamples: Int = spec.contextSamples ?: 480
    val numMels: Int = spec.numMels ?: 32
    val stepMs: Int = chunkSamples * 1000 / sampleRate
    val inputScale: String = spec.inputScale ?: "INT16_FLOAT"
    val melScale: Float = (spec.melTransform?.scale ?: 0.1).toFloat()
    val melOffset: Float = (spec.melTransform?.offset ?: 2.0).toFloat()

    private val inputFloats = contextSamples + chunkSamples
    private val context = FloatArray(contextSamples)
    private val directInput: ByteBuffer = ByteBuffer.allocateDirect(inputFloats * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private val inputBuffer: FloatBuffer = directInput.asFloatBuffer()
    private val outputScratch = FloatArray(OUTPUT_SCRATCH_FLOATS)
    private val inputShape = longArrayOf(1, inputFloats.toLong())

    /** Anillo de tramas Mel; capacidad >= 76 (ventana del embedding) y 97 como openWakeWord. */
    private val ringFrames = MEL_RING_FRAMES
    private val melRing = FloatArray(ringFrames * numMels)
    private var ringWriteFrame = 0

    private val lock = Any()
    @Volatile
    private var closed = false

    var framesPerStep: Int = 0
        private set
    var stepsProcessed: Long = 0L
        private set

    init {
        reset()
    }

    fun reset() = synchronized(lock) {
        java.util.Arrays.fill(melRing, 1.0f)
        java.util.Arrays.fill(context, 0f)
        ringWriteFrame = 0
        framesPerStep = 0
        stepsProcessed = 0L
    }

    /**
     * Procesa un bloque de [chunkSamples] muestras en escala int16 float32.
     * No asigna memoria: usa el FloatBuffer directo y el array de salida preasignados.
     */
    fun processChunk(chunk: FloatArray, offset: Int = 0, count: Int = chunkSamples): AppResult<Unit> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Extractor mel openWakeWord cerrado"))
        if (count != chunkSamples || offset < 0 || offset + count > chunk.size) {
            return AppResult.Failure(AppError.InvalidInput("Se esperaban exactamente $chunkSamples muestras (offset=$offset, count=$count)"))
        }
        try {
            inputBuffer.clear()
            inputBuffer.put(context, 0, contextSamples)
            inputBuffer.put(chunk, offset, count)
            inputBuffer.position(0)
            OnnxTensor.createTensor(env, inputBuffer, inputShape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val outTensor = result.get(outputName).orElse(null) as? OnnxTensor
                        ?: result.get(0) as? OnnxTensor
                        ?: return AppResult.Failure(AppError.Model("Salida mel sin tensor float"))
                    val output = outTensor.floatBuffer
                        ?: return AppResult.Failure(AppError.Model("La salida de melspectrogram no es float32"))
                    val total = output.remaining()
                    if (total <= 0 || total % numMels != 0 || total > outputScratch.size) {
                        return AppResult.Failure(AppError.Model("Salida mel con tamaño inesperado: $total floats (numMels=$numMels)"))
                    }
                    output.get(outputScratch, 0, total)
                    val produced = total / numMels
                    if (framesPerStep == 0) {
                        framesPerStep = produced
                    } else if (framesPerStep != produced) {
                        return AppResult.Failure(AppError.Model("Número de tramas mel variable entre pasos ($framesPerStep vs $produced)"))
                    }
                    for (f in 0 until produced) {
                        val dstFrame = ringWriteFrame
                        val srcBase = f * numMels
                        val dstBase = dstFrame * numMels
                        for (m in 0 until numMels) {
                            melRing[dstBase + m] = outputScratch[srcBase + m] * melScale + melOffset
                        }
                        ringWriteFrame++
                        if (ringWriteFrame == ringFrames) ringWriteFrame = 0
                    }
                }
            }
            // El contexto para el siguiente bloque son las últimas contextSamples del bloque actual
            // (el input combinado termina en `chunk`, y chunkSamples >= contextSamples).
            if (contextSamples > 0) {
                val keepFromChunk = minOf(contextSamples, chunkSamples)
                // Últimas contextSamples del bloque combinado [context | chunk].
                val startInChunk = chunkSamples - keepFromChunk
                if (keepFromChunk == contextSamples) {
                    System.arraycopy(chunk, offset + startInChunk, context, 0, contextSamples)
                } else {
                    // Caso raro contextSamples > chunkSamples: desplaza y completa con el inicio del bloque.
                    val fromOldContext = contextSamples - keepFromChunk
                    System.arraycopy(context, contextSamples - fromOldContext, context, 0, fromOldContext)
                    System.arraycopy(chunk, offset, context, fromOldContext, keepFromChunk)
                }
            }
            stepsProcessed++
            AppResult.Success(Unit)
        } catch (e: Exception) {
            AppResult.Failure(AppError.Model("Fallo ejecutando melspectrogram: ${e.message}", e))
        }
    }

    /** Copia las últimas [frameCount] tramas Mel (cronológicas) en `out` (frameCount * numMels). */
    fun copyLatestWindow(frameCount: Int, out: FloatArray): Boolean = synchronized(lock) {
        if (closed || frameCount <= 0 || frameCount > ringFrames || out.size != frameCount * numMels) return false
        var src = ringWriteFrame - frameCount
        if (src < 0) src += ringFrames
        for (f in 0 until frameCount) {
            System.arraycopy(melRing, src * numMels, out, f * numMels, numMels)
            src++
            if (src == ringFrames) src = 0
        }
        true
    }

    /** Copia las tramas Mel producidas en el último paso (para diagnóstico/paridad). */
    fun copyLastStepFrames(out: FloatArray): Int = synchronized(lock) {
        if (closed || framesPerStep <= 0 || out.size < framesPerStep * numMels) return -1
        var src = ringWriteFrame - framesPerStep
        if (src < 0) src += ringFrames
        for (f in 0 until framesPerStep) {
            System.arraycopy(melRing, src * numMels, out, f * numMels, numMels)
            src++
            if (src == ringFrames) src = 0
        }
        framesPerStep
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                session.close()
            } catch (_: Exception) {
                // liberación idempotente
            }
        }
    }

    companion object {
        const val MEL_RING_FRAMES = 128
        private const val OUTPUT_SCRATCH_FLOATS = 4096

        fun create(file: File, spec: ModelSpec, intraOpThreads: Int = 1, interOpThreads: Int = 1): AppResult<OpenWakeWordMelExtractor> {
            if (spec.kind != ModelKind.MEL_SPECTROGRAM) {
                return AppResult.Failure(AppError.Model("El catálogo no declara el modelo como MEL_SPECTROGRAM"))
            }
            if (!file.isFile) return AppResult.Failure(AppError.NotFound("Modelo melspectrogram no encontrado: ${file.absolutePath}"))
            if (file.length() < spec.minBytes) {
                return AppResult.Failure(AppError.Model("Modelo melspectrogram demasiado pequeño (${file.length()} < ${spec.minBytes})"))
            }
            if ((spec.sampleRate ?: 0) != 16000) return AppResult.Failure(AppError.Model("melspectrogram requiere sampleRate 16000"))
            if ((spec.chunkSamples ?: 0) <= 0 || (spec.contextSamples ?: -1) < 0) {
                return AppResult.Failure(AppError.Model("chunkSamples/contextSamples inválidos en el catálogo"))
            }
            if ((spec.numMels ?: 0) !in 8..128) return AppResult.Failure(AppError.Model("numMels inválido en el catálogo"))
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            var session: OrtSession? = null
            return try {
                options.setIntraOpNumThreads(intraOpThreads.coerceIn(1, 2))
                options.setInterOpNumThreads(interOpThreads.coerceIn(1, 2))
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                session = env.createSession(file.absolutePath, options)
                when (val names = OnnxModelValidator.validateMelSession(session, spec, file.name)) {
                    is AppResult.Failure -> {
                        session.close()
                        names
                    }
                    is AppResult.Success -> AppResult.Success(
                        OpenWakeWordMelExtractor(env, session, spec, names.value.inputName, names.value.outputName),
                    )
                }
            } catch (e: Exception) {
                try {
                    session?.close()
                } catch (_: Exception) {
                    // best-effort
                }
                AppResult.Failure(AppError.Model("No se pudo cargar melspectrogram.onnx: ${e.message}", e))
            } finally {
                options.close()
            }
        }
    }
}
