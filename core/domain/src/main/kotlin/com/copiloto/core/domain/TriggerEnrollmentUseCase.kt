package com.copiloto.core.domain

import com.copiloto.core.config.OPENWAKEWORD_PIPELINE_ID
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

enum class RejectionCode {
    TOO_SHORT,
    TOO_LONG,
    CLIPPED,
    SILENT,
    FEW_TAKES,
    DIMENSION_MISMATCH,
    ZERO_VECTOR,
    TOO_FEW_EMBEDDINGS,
}

sealed interface TakeAnalysis {
    data class Accepted(
        /** Muestras PCM en amplitud original ([-1,1]), con márgenes pre/post, SIN normalización RMS. */
        val samples: FloatArray,
        val rmsDb: Double,
        /** Duración de la palabra/frase activa (sin márgenes). */
        val durationMs: Int,
        val peak: Double,
        /** Inicio de la palabra dentro de [samples]. */
        val wordStartSample: Int,
        /** Fin de la palabra dentro de [samples]. */
        val wordEndSample: Int,
    ) : TakeAnalysis

    data class Rejected(
        val code: RejectionCode,
        val message: String,
        val durationMs: Int? = null,
        val peak: Double? = null,
    ) : TakeAnalysis
}

data class EnrollmentWarning(
    val code: String,
    val message: String,
)

data class EnrollmentPlan(
    /** Resumen: media L2-normalizada de todos los embeddings de todas las tomas (96-d). */
    val centroid: FloatArray,
    val threshold: Double,
    val positiveMinScore: Double,
    val positiveMeanScore: Double,
    val negativeMaxScore: Double?,
    val warnings: List<EnrollmentWarning>,
    val pipelineId: String = OPENWAKEWORD_PIPELINE_ID,
    val embeddingDim: Int = 96,
    val minConsecutiveWindows: Int = 2,
    /** True si se grabó y usó la calibración negativa (10 s de música). */
    val calibratedWithNegative: Boolean = false,
)

sealed interface EnrollmentOutcome {
    data class Ready(val plan: EnrollmentPlan) : EnrollmentOutcome
    data class Invalid(val code: RejectionCode, val message: String) : EnrollmentOutcome
}

fun interface EmbeddingExtractor {
    fun extract(normalizedClip: FloatArray): FloatArray
}

/**
 * Lógica pura de enrollment del disparador openWakeWord:
 *  - `analyzeTake`: endpointing por energía RMS con márgenes suficientes (600 ms antes / 400 ms
 *    después) para que el contexto de 480 muestras y la ventana de 76 tramas no amputen la
 *    palabra. No aplica ganancia ni normalización: openWakeWord necesita la amplitud original.
 *  - `buildPlan`: plantillas como secuencias L×96, centroide como plantilla alineada por el
 *    final, puntuación temporal (media coseno con tolerancia ±2 pasos de 80 ms), umbral
 *    automático y avisos si la música se acerca al patrón positivo.
 */
object TriggerEnrollmentUseCase {

    const val KIND_WORD = "WORD"
    const val KIND_EVENT = "EVENT"
    const val MIN_TAKES = 3
    const val MAX_TAKES = 5
    const val MIN_DURATION_MS = 300
    const val MAX_DURATION_MS = 2000
    const val PRE_MARGIN_MS = 600
    const val POST_MARGIN_MS = 400
    const val NEGATIVE_CALIBRATION_MS = 10_000
    const val TARGET_RMS = 0.10

    /** Rango real medido para embeddings openWakeWord de 96-d (ver docs/DECISIONS.md). */
    const val DEFAULT_THRESHOLD = 0.87
    const val POSITIVE_CONSISTENCY_MIN = 0.80
    const val MUSIC_TOO_CLOSE_MARGIN = 0.05
    const val LOW_MARGIN = 0.10
    const val MIN_SEQUENCE_EMBEDDINGS = 2
    const val RECOMMENDED_MIN_SEQUENCE = 3
    const val RECOMMENDED_MAX_SEQUENCE = 20
    const val THRESHOLD_MIN = 0.55
    const val THRESHOLD_MAX = 0.95

    fun analyzeTake(samples: FloatArray, sampleRate: Int): TakeAnalysis {
        require(sampleRate > 0) { "sampleRate debe ser positivo" }
        if (samples.isEmpty()) {
            return TakeAnalysis.Rejected(RejectionCode.SILENT, "Toma vacía")
        }
        var peak = 0f
        for (s in samples) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        val frameSize = max(1, sampleRate * 10 / 1000)
        val frameCount = (samples.size + frameSize - 1) / frameSize
        val frameRms = FloatArray(frameCount)
        var maxFrameRms = 0f
        for (f in 0 until frameCount) {
            val start = f * frameSize
            val end = minOf(samples.size, start + frameSize)
            var sum = 0.0
            for (i in start until end) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            val rms = sqrt(sum / (end - start)).toFloat()
            frameRms[f] = rms
            if (rms > maxFrameRms) maxFrameRms = rms
        }
        if (peak >= 0.98f) {
            return TakeAnalysis.Rejected(
                RejectionCode.CLIPPED,
                "Toma con clipping (pico ${"%.2f".format(peak)}); acércate menos al micrófono o baja el volumen",
                peak = peak.toDouble(),
            )
        }
        if (maxFrameRms < 0.01f) {
            return TakeAnalysis.Rejected(RejectionCode.SILENT, "No se detectó sonido suficiente", peak = peak.toDouble())
        }

        // Suelo de ruido = percentil 10 de la energía por tramas. Si la toma es un tono
        // continuo sin silencios, el percentil 10 coincide con la señal: se usa un umbral
        // relativo a la energía máxima para no descartar la toma completa.
        val sorted = frameRms.sortedArray()
        val noiseFloor = sorted[(sorted.size * 10 / 100).coerceIn(0, sorted.size - 1)]
        val threshold = if (noiseFloor < maxFrameRms * 0.5f) {
            maxOf(noiseFloor * 2.5f, maxFrameRms * 0.08f, 0.005f)
        } else {
            maxOf(maxFrameRms * 0.5f, 0.005f)
        }
        var firstFrame = -1
        var lastFrame = -1
        for (f in 0 until frameCount) {
            if (frameRms[f] >= threshold) {
                if (firstFrame < 0) firstFrame = f
                lastFrame = f
            }
        }
        if (firstFrame < 0) {
            return TakeAnalysis.Rejected(RejectionCode.SILENT, "No se detectó sonido suficiente", peak = peak.toDouble())
        }
        val wordStartAbs = (firstFrame * frameSize).coerceIn(0, samples.size)
        val wordEndAbs = ((lastFrame + 1) * frameSize).coerceAtMost(samples.size)
        val wordSamples = (wordEndAbs - wordStartAbs).coerceAtLeast(0)
        val wordDurationMs = (wordSamples * 1000.0 / sampleRate).toInt()
        if (wordDurationMs < MIN_DURATION_MS) {
            return TakeAnalysis.Rejected(
                RejectionCode.TOO_SHORT,
                "Palabra demasiado corta (${wordDurationMs} ms); para openWakeWord usa al menos $MIN_DURATION_MS ms",
                wordDurationMs,
                peak.toDouble(),
            )
        }
        if (wordDurationMs > MAX_DURATION_MS) {
            return TakeAnalysis.Rejected(
                RejectionCode.TOO_LONG,
                "Palabra demasiado larga (${wordDurationMs} ms); máximo $MAX_DURATION_MS ms",
                wordDurationMs,
                peak.toDouble(),
            )
        }

        var wordSum = 0.0
        for (i in wordStartAbs until wordEndAbs) {
            val v = samples[i].toDouble()
            wordSum += v * v
        }
        val wordRms = sqrt(wordSum / wordSamples.coerceAtLeast(1)).coerceAtLeast(1e-6)
        val rmsDb = 20.0 * log10(wordRms)

        // Márgenes amplios para que el contexto de 480 muestras y la ventana de 76 tramas
        // (760 ms) no amputen el ataque ni el final de la palabra.
        val preMargin = sampleRate * PRE_MARGIN_MS / 1000
        val postMargin = sampleRate * POST_MARGIN_MS / 1000
        val clipStart = (wordStartAbs - preMargin).coerceAtLeast(0)
        val clipEnd = (wordEndAbs + postMargin).coerceAtMost(samples.size)
        val clip = samples.copyOfRange(clipStart, clipEnd)
        return TakeAnalysis.Accepted(
            samples = clip,
            rmsDb = rmsDb,
            durationMs = wordDurationMs,
            peak = peak.toDouble(),
            wordStartSample = wordStartAbs - clipStart,
            wordEndSample = wordEndAbs - clipStart,
        )
    }

    /**
     * Plan de enrollment a partir de secuencias L×96 (una por toma positiva) y del stream
     * continuo de embeddings de la calibración negativa (música del coche).
     *
     * [positiveProbeStreams] permite puntuar cada toma positiva sobre su clip completo en vivo
     * (mientras la plantilla guardada es solo la secuencia de la palabra).
     */
    fun buildPlan(
        positiveSequences: List<List<FloatArray>>,
        positiveProbeStreams: List<List<FloatArray>>? = null,
        negativeStream: List<FloatArray> = emptyList(),
        defaultThreshold: Double = DEFAULT_THRESHOLD,
        minConsecutiveWindows: Int = 2,
        pipelineId: String = OPENWAKEWORD_PIPELINE_ID,
        embeddingDim: Int = 96,
    ): EnrollmentOutcome {
        if (positiveSequences.size < MIN_TAKES) {
            return EnrollmentOutcome.Invalid(
                RejectionCode.FEW_TAKES,
                "Se necesitan al menos $MIN_TAKES tomas válidas (hay ${positiveSequences.size})",
            )
        }
        if (positiveSequences.any { it.isEmpty() }) {
            return EnrollmentOutcome.Invalid(
                RejectionCode.TOO_FEW_EMBEDDINGS,
                "Una toma no produjo ninguna trama de embedding; repite la palabra con más claridad",
            )
        }
        if (positiveSequences.any { it.size < MIN_SEQUENCE_EMBEDDINGS }) {
            return EnrollmentOutcome.Invalid(
                RejectionCode.TOO_FEW_EMBEDDINGS,
                "Una toma es demasiado corta para openWakeWord (menos de $MIN_SEQUENCE_EMBEDDINGS tramas de 80 ms); alarga ligeramente la palabra",
            )
        }
        val dim = positiveSequences.first().first().size
        if (dim <= 0 || dim != embeddingDim) {
            return EnrollmentOutcome.Invalid(
                RejectionCode.DIMENSION_MISMATCH,
                "Embeddings de dimensión $dim; el pipeline $pipelineId espera $embeddingDim",
            )
        }
        val allEmbeddings = positiveSequences.flatten() + negativeStream
        if (allEmbeddings.any { it.size != dim }) {
            return EnrollmentOutcome.Invalid(RejectionCode.DIMENSION_MISMATCH, "Los embeddings tienen dimensiones distintas")
        }
        val centroid = TriggerSequenceScoring.centroidOfSequences(positiveSequences)
        if (TriggerSequenceScoring.norm(centroid) < 1e-6) {
            return EnrollmentOutcome.Invalid(RejectionCode.ZERO_VECTOR, "Centroide nulo")
        }
        val centroidTemplateAll = TriggerSequenceScoring.buildCentroidTemplate(positiveSequences)

        val positiveScores = ArrayList<Double>(positiveSequences.size)
        for (i in positiveSequences.indices) {
            val others = positiveSequences.filterIndexed { index, _ -> index != i }
            val centroidTemplateOther = TriggerSequenceScoring.buildCentroidTemplate(others)
            val probe = positiveProbeStreams?.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: positiveSequences[i]
            val peak = TriggerSequenceScoring.peakScoreOverStream(probe, others, centroidTemplateOther)
            positiveScores.add(peak.score)
        }
        val positiveMin = positiveScores.min()
        val positiveMean = positiveScores.average()

        val negativeMax: Double? = if (negativeStream.isNotEmpty()) {
            TriggerSequenceScoring.peakScoreOverStream(negativeStream, positiveSequences, centroidTemplateAll).score
        } else {
            null
        }

        val warnings = ArrayList<EnrollmentWarning>()
        val lengths = positiveSequences.map { it.size }
        if (lengths.any { it < RECOMMENDED_MIN_SEQUENCE }) {
            warnings.add(
                EnrollmentWarning(
                    "SHORT_TAKE_SEQUENCE",
                    "Alguna toma es muy corta (${lengths.min()} tramas de 80 ms); pronuncia la palabra de forma algo más pausada",
                ),
            )
        }
        if (lengths.any { it > RECOMMENDED_MAX_SEQUENCE }) {
            warnings.add(
                EnrollmentWarning(
                    "LONG_TAKE_SEQUENCE",
                    "Alguna toma es muy larga (${lengths.max()} tramas de 80 ms); usa una palabra o frase corta (0,5–1,5 s)",
                ),
            )
        }
        if (positiveMin < POSITIVE_CONSISTENCY_MIN) {
            warnings.add(
                EnrollmentWarning(
                    "POSITIVE_LOW_SEPARATION",
                    "Las tomas positivas son poco consistentes (mínimo ${"%.2f".format(positiveMin)}); repite la palabra de forma más estable",
                ),
            )
        }
        val negMax = negativeMax
        val threshold = if (negMax != null) {
            val margin = positiveMin - negMax
            if (negMax >= positiveMin - MUSIC_TOO_CLOSE_MARGIN) {
                warnings.add(
                    EnrollmentWarning(
                        "MUSIC_TOO_CLOSE",
                        "La música del coche se parece demasiado al disparador (música=${"%.2f".format(negMax)} vs positivo=${"%.2f".format(positiveMin)}); elige otra palabra o baja la música durante el uso",
                    ),
                )
            } else if (margin < LOW_MARGIN) {
                warnings.add(
                    EnrollmentWarning(
                        "LOW_MARGIN",
                        "Margen positivo/música bajo (${"%.2f".format(margin)}); el umbral queda ajustado",
                    ),
                )
            }
            val low = negMax + 0.05
            val high = positiveMin - 0.05
            if (high > low) (low + high) / 2.0 else (positiveMin - 0.02)
        } else {
            val thresholdText = "%.2f".format(defaultThreshold).replace('.', ',')
            warnings.add(
                EnrollmentWarning(
                    "NO_NEGATIVE_CALIBRATION",
                    "Guardado sin calibración de música. Se usará el umbral por defecto ($thresholdText). Graba 10 s de música más adelante si notas falsos positivos.",
                ),
            )
            // Sin calibración negativa se usa el umbral por defecto del catálogo (0,87); la
            // calificación de coincidencia positiva solo sirve para avisar si es demasiado alto.
            defaultThreshold
        }
        val finalThreshold = threshold.coerceIn(THRESHOLD_MIN, THRESHOLD_MAX)
        if (finalThreshold >= positiveMin) {
            warnings.add(
                EnrollmentWarning(
                    "THRESHOLD_ABOVE_POSITIVE",
                    "El umbral automático (${"%.2f".format(finalThreshold)}) supera la similitud mínima positiva; el disparador podría no activarse",
                ),
            )
        }
        if (finalThreshold > defaultThreshold + 0.10) {
            warnings.add(
                EnrollmentWarning(
                    "HIGH_THRESHOLD",
                    "Umbral alto (${"%.2f".format(finalThreshold)}): habrá que repetir la palabra con más claridad",
                ),
            )
        }
        return EnrollmentOutcome.Ready(
            EnrollmentPlan(
                centroid = centroid,
                threshold = finalThreshold,
                positiveMinScore = positiveMin,
                positiveMeanScore = positiveMean,
                negativeMaxScore = negMax,
                warnings = warnings,
                pipelineId = pipelineId,
                embeddingDim = dim,
                minConsecutiveWindows = minConsecutiveWindows,
                calibratedWithNegative = negMax != null,
            ),
        )
    }

    /**
     * Aviso no bloqueante si una toma dura < 0.5x o > 2x la mediana de las demás.
     * Requiere al menos 3 tomas para que la mediana sea representativa.
     */
    fun atypicalTakeWarning(durationsMs: List<Int>, index: Int): String? {
        if (durationsMs.size < 3 || index !in durationsMs.indices) return null
        val others = durationsMs.filterIndexed { i, _ -> i != index }.sorted()
        if (others.isEmpty()) return null
        val median = if (others.size % 2 == 1) {
            others[others.size / 2].toDouble()
        } else {
            (others[others.size / 2 - 1] + others[others.size / 2]) / 2.0
        }
        val duration = durationsMs[index].toDouble()
        if (duration < median * 0.5 || duration > median * 2.0) {
            return "Toma atípica: ${durationsMs[index]} ms frente a una mediana de ${median.toInt()} ms; repítela para mejorar la consistencia"
        }
        return null
    }

    fun norm(v: FloatArray): Double = TriggerSequenceScoring.norm(v)

    fun l2Normalize(v: FloatArray): FloatArray = TriggerSequenceScoring.l2Normalize(v)

    fun cosine(a: FloatArray, b: FloatArray): Double = TriggerSequenceScoring.cosine(a, b)

    fun meanVector(vectors: List<FloatArray>): FloatArray = TriggerSequenceScoring.meanVector(vectors)
}
