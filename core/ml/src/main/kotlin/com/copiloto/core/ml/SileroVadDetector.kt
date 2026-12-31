package com.copiloto.core.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.ModelKind
import com.copiloto.core.config.ModelSpec
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Silero VAD v5 (ONNX) con estado recurrente.
 * Contrato oficial: `input` [1, context(64) + window(512)] = [1, 576], `state` [2, 1, 128],
 * `sr` escalar int64 = 16000; salidas `output` [1, 1] y `stateN` [2, 1, 128].
 * [process] consume exactamente 512 muestras (32 ms) y devuelve la probabilidad de voz.
 */
class SileroVadDetector private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val sampleRate: Int,
    val windowSamples: Int,
    val contextSamples: Int,
    val inputName: String,
    val stateName: String,
    val srName: String,
    val outputName: String,
    val outputStateName: String,
    val threshold: Double,
) : AutoCloseable {

    private val state = FloatArray(STATE_SIZE)
    private val context = FloatArray(contextSamples)
    private val inputBuffer = FloatArray(contextSamples + windowSamples)
    private val lock = Any()

    @Volatile
    private var closed = false

    fun reset() = synchronized(lock) {
        state.fill(0f)
        context.fill(0f)
    }

    fun process(samples: FloatArray, offset: Int = 0, count: Int = windowSamples): AppResult<Double> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Silero VAD cerrado"))
        if (count != windowSamples || offset < 0 || offset + count > samples.size) {
            return AppResult.Failure(AppError.InvalidInput("Silero VAD requiere exactamente $windowSamples muestras (offset=$offset, count=$count)"))
        }
        try {
            System.arraycopy(context, 0, inputBuffer, 0, contextSamples)
            System.arraycopy(samples, offset, inputBuffer, contextSamples, windowSamples)

            val inputTensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(inputBuffer),
                longArrayOf(1, inputBuffer.size.toLong()),
            )
            val stateTensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(state),
                longArrayOf(2, 1, STATE_PER_LAYER.toLong()),
            )
            val srTensor = OnnxTensor.createTensor(env, 16000L)
            try {
                session.run(mapOf(inputName to inputTensor, stateName to stateTensor, srName to srTensor)).use { result ->
                    val outTensor = result.get(outputName).orElse(null)
                        ?: result.get(0)
                    val rawProb = OnnxTriggerDetector.flattenFloats((outTensor as OnnxTensor).value)
                        ?: return AppResult.Failure(AppError.Model("Salida VAD no es float"))
                    if (rawProb.isEmpty()) return AppResult.Failure(AppError.Model("Salida VAD vacía"))
                    val newStateTensor = result.get(outputStateName).orElse(null)
                        ?: result.get(1)
                    val newState = OnnxTriggerDetector.flattenFloats((newStateTensor as OnnxTensor).value)
                        ?: return AppResult.Failure(AppError.Model("Estado VAD no es float"))
                    if (newState.size != STATE_SIZE) {
                        return AppResult.Failure(AppError.Model("Estado VAD con tamaño ${newState.size}, esperado $STATE_SIZE"))
                    }
                    System.arraycopy(newState, 0, state, 0, STATE_SIZE)
                    // El contexto para la siguiente ventana son las últimas 64 muestras de esta ventana.
                    System.arraycopy(inputBuffer, inputBuffer.size - contextSamples, context, 0, contextSamples)
                    return AppResult.Success(rawProb[0].coerceIn(0f, 1f).toDouble())
                }
            } finally {
                inputTensor.close()
                stateTensor.close()
                srTensor.close()
            }
        } catch (e: Exception) {
            AppResult.Failure(AppError.Model("Fallo ejecutando Silero VAD: ${e.message}", e))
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
        private const val STATE_PER_LAYER = 128
        private const val STATE_SIZE = 2 * STATE_PER_LAYER

        fun create(
            modelFile: File,
            spec: ModelSpec,
            intraOpThreads: Int = 1,
        ): AppResult<SileroVadDetector> {
            if (spec.kind != ModelKind.VAD) return AppResult.Failure(AppError.Model("El modelo no es de tipo VAD"))
            if (!modelFile.isFile) return AppResult.Failure(AppError.NotFound("Modelo VAD no encontrado: ${modelFile.absolutePath}"))
            if (modelFile.length() < spec.minBytes) {
                return AppResult.Failure(AppError.Model("Modelo VAD demasiado pequeño (${modelFile.length()} < ${spec.minBytes})"))
            }
            val inputName = spec.inputName ?: "input"
            val stateName = spec.stateName ?: "state"
            val srName = spec.srName ?: "sr"
            val outputName = spec.outputName ?: "output"
            val outputStateName = spec.outputStateName ?: "stateN"
            val windowSamples = spec.windowSamples ?: 512
            val contextSamples = spec.contextSamples ?: 64
            if (windowSamples != 512 || contextSamples != 64) {
                return AppResult.Failure(AppError.Model("Silero VAD v5 requiere windowSamples=512 y contextSamples=64"))
            }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            var session: OrtSession? = null
            return try {
                options.setIntraOpNumThreads(intraOpThreads.coerceIn(1, 2))
                options.setInterOpNumThreads(1)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                session = env.createSession(modelFile.absolutePath, options)
                val requiredInputs = setOf(inputName, stateName, srName)
                val requiredOutputs = setOf(outputName, outputStateName)
                if (!session.inputNames.containsAll(requiredInputs)) {
                    session.close()
                    return AppResult.Failure(AppError.Model("Entradas VAD incompatibles: ${session.inputNames}"))
                }
                if (!session.outputNames.containsAll(requiredOutputs)) {
                    session.close()
                    return AppResult.Failure(AppError.Model("Salidas VAD incompatibles: ${session.outputNames}"))
                }
                AppResult.Success(
                    SileroVadDetector(
                        env = env,
                        session = session,
                        sampleRate = spec.sampleRate ?: 16000,
                        windowSamples = windowSamples,
                        contextSamples = contextSamples,
                        inputName = inputName,
                        stateName = stateName,
                        srName = srName,
                        outputName = outputName,
                        outputStateName = outputStateName,
                        threshold = spec.threshold ?: 0.5,
                    ),
                )
            } catch (e: Exception) {
                try {
                    session?.close()
                } catch (_: Exception) {
                    // best-effort
                }
                AppResult.Failure(AppError.Model("No se pudo cargar Silero VAD: ${e.message}", e))
            } finally {
                options.close()
            }
        }
    }
}
