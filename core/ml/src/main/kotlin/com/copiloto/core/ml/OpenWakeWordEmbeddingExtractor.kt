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
import kotlin.math.sqrt

/**
 * Segunda etapa del pipeline openWakeWord: `embedding_model.onnx`.
 *
 * Entrada `input_1` float32 `[1, 76, 32, 1]` (tramas Mel ya transformadas x/10+2, layout NHWC);
 * salida `conv2d_19` float32 `[1, 1, 1, 96]`. El vector de 96 dimensiones se normaliza L2.
 */
class OpenWakeWordEmbeddingExtractor private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val spec: ModelSpec,
    val inputName: String,
    val outputName: String,
) : AutoCloseable {

    val frames: Int = spec.frames ?: 76
    val numMels: Int = spec.numMels ?: 32
    val embeddingDim: Int = spec.embeddingDim ?: 96
    val layout: String = spec.layout ?: "NHWC"

    private val inputFloats = frames * numMels
    private val directInput: ByteBuffer = ByteBuffer.allocateDirect(inputFloats * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private val inputBuffer: FloatBuffer = directInput.asFloatBuffer()
    private val inputShape = longArrayOf(1, frames.toLong(), numMels.toLong(), 1)
    private val outputScratch = FloatArray(embeddingDim)
    private val lock = Any()

    @Volatile
    private var closed = false

    /** Extrae el embedding L2-normalizado de la ventana de tramas (frames * numMels, orden cronológico). */
    fun embed(framesWindow: FloatArray, out: FloatArray): AppResult<Unit> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Extractor de embeddings openWakeWord cerrado"))
        if (framesWindow.size != inputFloats || out.size != embeddingDim) {
            return AppResult.Failure(
                AppError.InvalidInput("Ventana de embeddings inválida: ${framesWindow.size} floats (esperado $inputFloats), salida ${out.size} (esperado $embeddingDim)"),
            )
        }
        try {
            inputBuffer.clear()
            inputBuffer.put(framesWindow, 0, inputFloats)
            inputBuffer.position(0)
            OnnxTensor.createTensor(env, inputBuffer, inputShape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val outTensor = result.get(outputName).orElse(null) as? OnnxTensor
                        ?: result.get(0) as? OnnxTensor
                        ?: return AppResult.Failure(AppError.Model("Salida de embedding sin tensor float"))
                    val buffer = outTensor.floatBuffer
                        ?: return AppResult.Failure(AppError.Model("La salida de embedding no es float32"))
                    if (buffer.remaining() != embeddingDim) {
                        return AppResult.Failure(
                            AppError.Model("Dimensión de salida ${buffer.remaining()} distinta de la configurada ($embeddingDim)"),
                        )
                    }
                    buffer.get(outputScratch, 0, embeddingDim)
                }
            }
            var sumSq = 0.0
            for (i in 0 until embeddingDim) {
                val v = outputScratch[i].toDouble()
                sumSq += v * v
            }
            val norm = sqrt(sumSq)
            if (norm < 1e-12) return AppResult.Failure(AppError.Model("El modelo devolvió un embedding nulo"))
            val inv = (1.0 / norm).toFloat()
            for (i in 0 until embeddingDim) out[i] = outputScratch[i] * inv
            AppResult.Success(Unit)
        } catch (e: Exception) {
            AppResult.Failure(AppError.Model("Fallo ejecutando embedding_model.onnx: ${e.message}", e))
        }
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
        fun create(file: File, spec: ModelSpec, intraOpThreads: Int = 1, interOpThreads: Int = 1): AppResult<OpenWakeWordEmbeddingExtractor> {
            if (spec.kind != ModelKind.EMBEDDING) return AppResult.Failure(AppError.Model("El catálogo no declara el modelo como EMBEDDING"))
            if (!file.isFile) return AppResult.Failure(AppError.NotFound("Modelo de embedding no encontrado: ${file.absolutePath}"))
            if (file.length() < spec.minBytes) {
                return AppResult.Failure(AppError.Model("Modelo de embedding demasiado pequeño (${file.length()} < ${spec.minBytes})"))
            }
            if (spec.layout != "NHWC") return AppResult.Failure(AppError.Model("openWakeWord requiere layout NHWC"))
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            var session: OrtSession? = null
            return try {
                options.setIntraOpNumThreads(intraOpThreads.coerceIn(1, 2))
                options.setInterOpNumThreads(interOpThreads.coerceIn(1, 2))
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                session = env.createSession(file.absolutePath, options)
                when (val names = OnnxModelValidator.validateEmbeddingSession(session, spec, file.name)) {
                    is AppResult.Failure -> {
                        session.close()
                        names
                    }
                    is AppResult.Success -> AppResult.Success(
                        OpenWakeWordEmbeddingExtractor(env, session, spec, names.value.inputName, names.value.outputName),
                    )
                }
            } catch (e: Exception) {
                try {
                    session?.close()
                } catch (_: Exception) {
                    // best-effort
                }
                AppResult.Failure(AppError.Model("No se pudo cargar embedding_model.onnx: ${e.message}", e))
            } finally {
                options.close()
            }
        }
    }
}
