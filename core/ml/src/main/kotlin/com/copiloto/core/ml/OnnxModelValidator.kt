package com.copiloto.core.ml

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp
import com.copiloto.core.config.ModelKind
import com.copiloto.core.config.ModelSpec
import java.io.File

data class MelTensorNames(val inputName: String, val outputName: String)
data class EmbeddingTensorNames(val inputName: String, val outputName: String)

internal data class TensorDesc(
    val name: String,
    val shape: LongArray,
    val type: OnnxJavaType,
    val raw: NodeInfo,
) {
    fun rank(): Int = shape.size
    fun fmt(): String = "$name[${shape.joinToString(",")}] ${type.name}"
}

/**
 * Validación estructural de modelos ONNX contra el contrato declarado en `models_catalog.json`.
 * Se usa tanto al importar por SAF (ModelImporter) como al crear los extractores en runtime.
 */
object OnnxModelValidator {

    fun expectedJavaType(spec: ModelSpec): AppResult<OnnxJavaType> = when (spec.dtype) {
        "FLOAT32" -> AppResult.Success(OnnxJavaType.FLOAT)
        "INT8" -> AppResult.Success(OnnxJavaType.INT8)
        else -> AppResult.Failure(AppError.Model("dtype '${spec.dtype}' no soportado en el catálogo (usa FLOAT32 o INT8)"))
    }

    internal fun tensorInputs(session: OrtSession): List<TensorDesc> = session.inputInfo.map { (name, node) ->
        val info = node.info as? TensorInfo
            ?: throw IllegalStateException("La entrada '$name' no es un tensor")
        TensorDesc(name, info.shape ?: LongArray(0), info.type, node)
    }

    internal fun tensorOutputs(session: OrtSession): List<TensorDesc> = session.outputInfo.map { (name, node) ->
        val info = node.info as? TensorInfo
            ?: throw IllegalStateException("La salida '$name' no es un tensor")
        TensorDesc(name, info.shape ?: LongArray(0), info.type, node)
    }

    fun validateMelSession(session: OrtSession, spec: ModelSpec, fileName: String = "modelo"): AppResult<MelTensorNames> {
        if (spec.kind != ModelKind.MEL_SPECTROGRAM) {
            return AppResult.Failure(AppError.Model("El catálogo no declara el modelo como MEL_SPECTROGRAM"))
        }
        val expectedType = when (val t = expectedJavaType(spec)) {
            is AppResult.Failure -> return t
            is AppResult.Success -> t.value
        }
        val numMels = spec.numMels ?: return AppResult.Failure(AppError.Model("Falta numMels en el catálogo"))
        val chunk = spec.chunkSamples ?: return AppResult.Failure(AppError.Model("Falta chunkSamples en el catálogo"))
        val context = spec.contextSamples ?: return AppResult.Failure(AppError.Model("Falta contextSamples en el catálogo"))
        val expectedInputSamples = chunk + context
        val inputs = tensorInputs(session)
        val outputs = tensorOutputs(session)

        // Un embedding_model.onnx en la ranura de mel tiene entrada rank 4.
        if (inputs.any { it.rank() == 4 }) {
            return AppResult.Failure(
                AppError.Model(
                    "'$fileName' parece ser embedding_model.onnx; esta ranura espera melspectrogram.onnx (entrada [batch, samples]).",
                ),
            )
        }
        val inputCandidates = inputs.filter { desc ->
            desc.rank() == 2 &&
                desc.type == expectedType &&
                (desc.shape[0] <= 0L || desc.shape[0] == 1L) &&
                (desc.shape[1] <= 0L || desc.shape[1] == expectedInputSamples.toLong())
        }
        val input = selectByConfiguredName(inputCandidates, spec.inputName)
            ?: return AppResult.Failure(
                AppError.Model(
                    "Entrada de melspectrogram incompatible en '$fileName': se esperaba [$expectedInputSamples] $expectedType " +
                        "(rank 2) y se encontró ${inputs.joinToString("; ") { it.fmt() }}",
                ),
            )
        val outputCandidates = outputs.filter { desc ->
            desc.rank() == 4 &&
                desc.type == expectedType &&
                (desc.shape[3] <= 0L || desc.shape[3] == numMels.toLong())
        }
        val output = selectByConfiguredName(outputCandidates, spec.outputName)
            ?: return AppResult.Failure(
                AppError.Model(
                    "Salida de melspectrogram incompatible en '$fileName': se esperaba rank 4 con $numMels bandas mel $expectedType " +
                        "y se encontró ${outputs.joinToString("; ") { it.fmt() }}",
                ),
            )
        return AppResult.Success(MelTensorNames(input.name, output.name))
    }

    fun validateEmbeddingSession(session: OrtSession, spec: ModelSpec, fileName: String = "modelo"): AppResult<EmbeddingTensorNames> {
        if (spec.kind != ModelKind.EMBEDDING) {
            return AppResult.Failure(AppError.Model("El catálogo no declara el modelo como EMBEDDING"))
        }
        val expectedType = when (val t = expectedJavaType(spec)) {
            is AppResult.Failure -> return t
            is AppResult.Success -> t.value
        }
        val frames = spec.frames ?: return AppResult.Failure(AppError.Model("Falta frames en el catálogo"))
        val numMels = spec.numMels ?: return AppResult.Failure(AppError.Model("Falta numMels en el catálogo"))
        val dim = spec.embeddingDim ?: return AppResult.Failure(AppError.Model("Falta embeddingDim en el catálogo"))
        if (spec.layout != "NHWC") {
            return AppResult.Failure(AppError.Model("openWakeWord requiere layout NHWC en la ventana de embeddings"))
        }
        val inputs = tensorInputs(session)
        val outputs = tensorOutputs(session)
        if (inputs.any { it.rank() == 2 } && inputs.none { it.rank() == 4 }) {
            return AppResult.Failure(
                AppError.Model(
                    "'$fileName' parece ser melspectrogram.onnx; esta ranura espera embedding_model.onnx (entrada [batch, $frames, $numMels, 1]).",
                ),
            )
        }
        val inputCandidates = inputs.filter { desc ->
            desc.rank() == 4 &&
                desc.type == expectedType &&
                (desc.shape[0] <= 0L || desc.shape[0] == 1L) &&
                desc.shape[1] == frames.toLong() &&
                desc.shape[2] == numMels.toLong() &&
                desc.shape[3] == 1L
        }
        val input = selectByConfiguredName(inputCandidates, spec.inputName)
            ?: return AppResult.Failure(
                AppError.Model(
                    "Entrada de embedding incompatible en '$fileName': se esperaba [1,$frames,$numMels,1] $expectedType " +
                        "y se encontró ${inputs.joinToString("; ") { it.fmt() }}",
                ),
            )
        val outputCandidates = outputs.filter { desc ->
            desc.rank() == 4 &&
                desc.type == expectedType &&
                desc.shape[1] == 1L &&
                desc.shape[2] == 1L &&
                desc.shape[3] == dim.toLong()
        }
        val output = selectByConfiguredName(outputCandidates, spec.outputName)
            ?: return AppResult.Failure(
                AppError.Model(
                    "Salida de embedding incompatible en '$fileName': se esperaba [1,1,1,$dim] $expectedType " +
                        "y se encontró ${outputs.joinToString("; ") { it.fmt() }}",
                ),
            )
        return AppResult.Success(EmbeddingTensorNames(input.name, output.name))
    }

    private fun selectByConfiguredName(candidates: List<TensorDesc>, configured: String?): TensorDesc? {
        if (candidates.isEmpty()) return null
        if (!configured.isNullOrBlank() && configured != "auto") {
            return candidates.firstOrNull { it.name == configured }
        }
        return candidates.first()
    }

    /**
     * Valida un modelo importado contra su especificación del catálogo. Devuelve nombres
     * resueltos para mel/embedding o éxito genérico para VAD/TTS.
     */
    fun validateForSpec(file: File, spec: ModelSpec): AppResult<Unit> = runCatchingApp({
        AppError.Model("ONNX inválido (${file.name}): ${it.message}", it)
    }) {
        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            env.createSession(file.absolutePath, options).use { session ->
                when (spec.kind) {
                    ModelKind.MEL_SPECTROGRAM -> when (val r = validateMelSession(session, spec, file.name)) {
                        is AppResult.Failure -> throw IllegalArgumentException(r.error.message)
                        is AppResult.Success -> Unit
                    }
                    ModelKind.EMBEDDING -> when (val r = validateEmbeddingSession(session, spec, file.name)) {
                        is AppResult.Failure -> throw IllegalArgumentException(r.error.message)
                        is AppResult.Success -> Unit
                    }
                    ModelKind.VAD -> {
                        val inputs = session.inputNames
                        val outputs = session.outputNames
                        val requiredIn = listOfNotNull(spec.inputName, spec.stateName, spec.srName)
                        val requiredOut = listOfNotNull(spec.outputName, spec.outputStateName)
                        if (inputs.isEmpty() || outputs.isEmpty()) {
                            throw IllegalArgumentException("El modelo no declara entradas/salidas")
                        }
                        val missingIn = requiredIn.filter { it !in inputs }
                        val missingOut = requiredOut.filter { it !in outputs }
                        if (missingIn.isNotEmpty() || missingOut.isNotEmpty()) {
                            throw IllegalArgumentException(
                                "'${file.name}' no cumple el contrato Silero VAD: faltan entradas $missingIn o salidas $missingOut " +
                                    "(encontradas entradas=$inputs, salidas=$outputs)",
                            )
                        }
                    }
                    else -> {
                        if (session.inputNames.isEmpty() || session.outputNames.isEmpty()) {
                            throw IllegalArgumentException("El modelo no declara entradas/salidas")
                        }
                    }
                }
            }
        } finally {
            options.close()
        }
    }
}
