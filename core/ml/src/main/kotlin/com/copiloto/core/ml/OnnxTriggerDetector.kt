package com.copiloto.core.ml

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.ModelKind
import com.copiloto.core.config.ModelSpec
import java.io.File
import java.nio.FloatBuffer

/**
 * Pipeline de disparador openWakeWord en dos etapas ONNX (`melspectrogram` + `embedding_model`).
 *
 * El flujo en vivo es incremental: [processMelStep] alimenta SIEMPRE el melspectrogram con
 * bloques de 1280 muestras (80 ms) para mantener la continuidad de las 76 tramas, y
 * [computeEmbedding] ejecuta la segunda etapa solo cuando la compuerta SNR lo decide.
 * [embedClipSequence] y [embedWordTemplateSequence] se usan en enrollment/diagnóstico.
 */
class OnnxTriggerDetector private constructor(
    val melExtractor: OpenWakeWordMelExtractor,
    val embeddingExtractor: OpenWakeWordEmbeddingExtractor,
    val spec: ModelSpec,
) : AutoCloseable {

    val pipelineId: String = spec.pipelineId ?: OpenWakeWordPipeline.PIPELINE_ID
    val embeddingDim: Int = embeddingExtractor.embeddingDim
    val frames: Int = embeddingExtractor.frames
    val numMels: Int = embeddingExtractor.numMels
    val chunkSamples: Int = melExtractor.chunkSamples
    val stepMs: Int = melExtractor.stepMs
    /** Muestras totales necesarias por paso de mel (contexto + bloque): 1760. */
    val requiredSamples: Int get() = melExtractor.chunkSamples + melExtractor.contextSamples

    private val windowFrames = FloatArray(frames * numMels)
    private val chunkScratch = FloatArray(chunkSamples)
    private val singleEmbedding = FloatArray(embeddingDim)
    private val lock = Any()

    @Volatile
    private var closed = false

    fun reset() = synchronized(lock) {
        melExtractor.reset()
    }

    /** Ejecuta la etapa mel (sin asignar memoria) sobre un bloque exacto de 1280 muestras. */
    fun processMelStep(chunk: FloatArray, offset: Int = 0, count: Int = chunkSamples): AppResult<Unit> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Detector openWakeWord cerrado"))
        melExtractor.processChunk(chunk, offset, count)
    }

    /** Ejecuta la etapa de embedding sobre las últimas 76 tramas Mel. */
    fun computeEmbedding(out: FloatArray): AppResult<Unit> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Detector openWakeWord cerrado"))
        if (!melExtractor.copyLatestWindow(frames, windowFrames)) {
            return AppResult.Failure(AppError.Model("No hay ventana Mel de $frames tramas disponible"))
        }
        embeddingExtractor.embed(windowFrames, out)
    }

    /** Atajo: un paso completo (mel + embedding) para tests y harness offline. */
    fun processStep(chunk: FloatArray, offset: Int = 0, count: Int = chunkSamples, outEmbedding: FloatArray): AppResult<Unit> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Detector openWakeWord cerrado"))
        when (val mel = melExtractor.processChunk(chunk, offset, count)) {
            is AppResult.Failure -> return mel
            is AppResult.Success -> Unit
        }
        if (!melExtractor.copyLatestWindow(frames, windowFrames)) {
            return AppResult.Failure(AppError.Model("No hay ventana Mel de $frames tramas disponible"))
        }
        embeddingExtractor.embed(windowFrames, outEmbedding)
    }

    /** Copia las últimas 76 tramas Mel transformadas (para test de paridad numérica). */
    fun copyLatestMelWindow(out: FloatArray): Boolean = synchronized(lock) { melExtractor.copyLatestWindow(frames, out) }

    /** Copia las tramas Mel del último paso (8 x 32) para test de paridad. */
    fun copyLastStepMelFrames(out: FloatArray): Int = synchronized(lock) { melExtractor.copyLastStepFrames(out) }

    /**
     * Procesa un clip completo en escala int16 float32 y devuelve un embedding L2-normalizado
     * por cada paso de 80 ms (el último bloque parcial se rellena con ceros si [zeroPadTail]).
     */
    fun embedClipSequence(
        pcmInt16Scale: FloatArray,
        zeroPadTail: Boolean = true,
        maxSteps: Int = 640,
    ): AppResult<List<FloatArray>> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Detector openWakeWord cerrado"))
        reset()
        val out = ArrayList<FloatArray>()
        var offset = 0
        while (offset < pcmInt16Scale.size && out.size < maxSteps) {
            if (offset + chunkSamples <= pcmInt16Scale.size) {
                when (val step = melExtractor.processChunk(pcmInt16Scale, offset, chunkSamples)) {
                    is AppResult.Failure -> return step
                    is AppResult.Success -> Unit
                }
                offset += chunkSamples
            } else if (zeroPadTail) {
                val remaining = pcmInt16Scale.size - offset
                java.util.Arrays.fill(chunkScratch, 0f)
                System.arraycopy(pcmInt16Scale, offset, chunkScratch, 0, remaining)
                when (val step = melExtractor.processChunk(chunkScratch, 0, chunkSamples)) {
                    is AppResult.Failure -> return step
                    is AppResult.Success -> Unit
                }
                offset = pcmInt16Scale.size
            } else {
                break
            }
            if (!melExtractor.copyLatestWindow(frames, windowFrames)) {
                return AppResult.Failure(AppError.Model("No hay ventana Mel de $frames tramas disponible"))
            }
            when (val embedded = embeddingExtractor.embed(windowFrames, singleEmbedding)) {
                is AppResult.Failure -> return embedded
                is AppResult.Success -> out.add(singleEmbedding.copyOf())
            }
        }
        if (out.isEmpty()) return AppResult.Failure(AppError.InvalidInput("Clip demasiado corto para el pipeline openWakeWord"))
        AppResult.Success(out)
    }

    /**
     * Plantilla temporal de una palabra/frase: procesa el clip completo en streaming y conserva
     * los embeddings cuyos pasos terminan al menos [leadSkipMs] después del inicio de la palabra
     * y cuya ventana empieza antes del final. Así la plantilla no incluye tramas de silencio previo.
     */
    fun embedWordTemplateSequence(
        pcmInt16Scale: FloatArray,
        wordStartSample: Int,
        wordEndSample: Int,
        leadSkipMs: Int = TEMPLATE_LEAD_SKIP_MS,
        maxSteps: Int = 640,
    ): AppResult<List<FloatArray>> = synchronized(lock) {
        if (closed) return AppResult.Failure(AppError.Model("Detector openWakeWord cerrado"))
        if (wordEndSample <= wordStartSample) return AppResult.Failure(AppError.InvalidInput("Región de palabra inválida"))
        reset()
        val out = ArrayList<FloatArray>()
        val leadSkipSamples = leadSkipMs.coerceAtLeast(0) * melExtractor.sampleRate / 1000
        var offset = 0
        var stepIndex = 0
        while (offset < pcmInt16Scale.size && stepIndex < maxSteps) {
            val stepStart = offset
            val stepEnd = stepStart + chunkSamples
            if (stepStart >= wordEndSample) break
            // Alimenta el mel en todos los pasos para mantener la continuidad temporal; solo
            // calcula el embedding si el paso puede entrar en la plantilla de la palabra.
            if (offset + chunkSamples <= pcmInt16Scale.size) {
                when (val step = melExtractor.processChunk(pcmInt16Scale, offset, chunkSamples)) {
                    is AppResult.Failure -> return step
                    is AppResult.Success -> Unit
                }
                offset += chunkSamples
            } else {
                val remaining = pcmInt16Scale.size - offset
                java.util.Arrays.fill(chunkScratch, 0f)
                System.arraycopy(pcmInt16Scale, offset, chunkScratch, 0, remaining)
                when (val step = melExtractor.processChunk(chunkScratch, 0, chunkSamples)) {
                    is AppResult.Failure -> return step
                    is AppResult.Success -> Unit
                }
                offset = pcmInt16Scale.size
            }
            if (stepEnd >= wordStartSample + leadSkipSamples) {
                if (!melExtractor.copyLatestWindow(frames, windowFrames)) {
                    return AppResult.Failure(AppError.Model("No hay ventana Mel de $frames tramas disponible"))
                }
                when (val embedded = embeddingExtractor.embed(windowFrames, singleEmbedding)) {
                    is AppResult.Failure -> return embedded
                    is AppResult.Success -> out.add(singleEmbedding.copyOf())
                }
            }
            stepIndex++
            // Si el bloque ya no solapa la palabra y hemos rebasado el final, termina.
            if (stepStart + chunkSamples > wordEndSample && offset >= wordEndSample) break
        }
        AppResult.Success(out)
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                embeddingExtractor.close()
            } finally {
                melExtractor.close()
            }
        }
    }

    companion object {
        /** Margen de ataque (ms) tras el inicio de la palabra para seleccionar embeddings de plantilla. */
        const val TEMPLATE_LEAD_SKIP_MS = 160

        fun create(
            melFile: File,
            melSpec: ModelSpec,
            embeddingFile: File,
            embeddingSpec: ModelSpec,
            intraOpThreads: Int = 1,
            interOpThreads: Int = 1,
        ): AppResult<OnnxTriggerDetector> {
            if (melSpec.kind != ModelKind.MEL_SPECTROGRAM) return AppResult.Failure(AppError.Model("El catálogo no declara MEL_SPECTROGRAM"))
            if (embeddingSpec.kind != ModelKind.EMBEDDING) return AppResult.Failure(AppError.Model("El catálogo no declara EMBEDDING"))
            if (melSpec.pipelineId.isNullOrBlank() || melSpec.pipelineId != embeddingSpec.pipelineId) {
                return AppResult.Failure(AppError.Model("Los modelos mel/embedding no comparten pipelineId"))
            }
            if (melSpec.pipelineId != OpenWakeWordPipeline.PIPELINE_ID) {
                return AppResult.Failure(AppError.Model("pipelineId '${melSpec.pipelineId}' no soportado por el detector (esperado ${OpenWakeWordPipeline.PIPELINE_ID})"))
            }
            if (melSpec.numMels != embeddingSpec.numMels) {
                return AppResult.Failure(AppError.Model("numMels distinto entre mel (${melSpec.numMels}) y embedding (${embeddingSpec.numMels})"))
            }
            if (embeddingSpec.layout != "NHWC") return AppResult.Failure(AppError.Model("El embedding openWakeWord debe usar layout NHWC"))
            val mel = when (val created = OpenWakeWordMelExtractor.create(melFile, melSpec, intraOpThreads, interOpThreads)) {
                is AppResult.Failure -> return created
                is AppResult.Success -> created.value
            }
            val embedding = when (val created = OpenWakeWordEmbeddingExtractor.create(embeddingFile, embeddingSpec, intraOpThreads, interOpThreads)) {
                is AppResult.Failure -> {
                    mel.close()
                    return created
                }
                is AppResult.Success -> created.value
            }
            return AppResult.Success(OnnxTriggerDetector(mel, embedding, embeddingSpec))
        }

        /** Aplana tensores float anidados de la API Java de ONNX Runtime (Silero VAD y diagnóstico). */
        internal fun flattenFloats(value: Any?): FloatArray? = when (value) {
            is FloatArray -> value
            is FloatBuffer -> {
                val dup = value.duplicate()
                val arr = FloatArray(dup.remaining())
                dup.get(arr)
                arr
            }
            is Array<*> -> {
                val out = ArrayList<Float>()
                fun walk(v: Any?) {
                    when (v) {
                        is FloatArray -> for (x in v) out.add(x)
                        is Array<*> -> for (x in v) walk(x)
                        is Float -> out.add(v)
                        is FloatBuffer -> flattenFloats(v)?.let { fa -> for (x in fa) out.add(x) }
                        is Double -> out.add(v.toFloat())
                    }
                }
                walk(value)
                out.toFloatArray()
            }
            else -> null
        }
    }
}
