package com.copiloto.core.ml

import kotlin.math.sqrt

data class TriggerScore(
    val score: Double,
    val centroidSimilarity: Double,
    val bestSampleSimilarity: Double,
    val bestSampleIndex: Int,
)

/** Similitud coseno contra centroide + muestras individuales y votación temporal. */
object TriggerScoring {

    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            dot += x * y
            na += x * x
            nb += y * y
        }
        if (na < 1e-12 || nb < 1e-12) return 0.0
        return (dot / (sqrt(na) * sqrt(nb))).coerceIn(-1.0, 1.0)
    }

    fun l2Normalize(vector: FloatArray): FloatArray {
        var sum = 0.0
        for (v in vector) sum += v.toDouble() * v
        val norm = sqrt(sum)
        if (norm < 1e-9) return vector.copyOf()
        return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
    }

    fun score(
        embedding: FloatArray,
        centroid: FloatArray,
        samples: List<FloatArray>,
    ): TriggerScore {
        val centroidSim = cosine(embedding, centroid)
        var best = -1.0
        var bestIndex = -1
        for (i in samples.indices) {
            val sim = cosine(embedding, samples[i])
            if (sim > best) {
                best = sim
                bestIndex = i
            }
        }
        val sampleSim = if (samples.isEmpty()) -1.0 else best
        return TriggerScore(
            score = maxOf(centroidSim, sampleSim),
            centroidSimilarity = centroidSim,
            bestSampleSimilarity = sampleSim,
            bestSampleIndex = bestIndex,
        )
    }

    /** Vector de características de fuerza de activación (para logs y diagnóstico). */
    fun embeddingStats(embedding: FloatArray): Map<String, Double> {
        var sum = 0.0
        var maxAbs = 0.0
        for (v in embedding) {
            val a = kotlin.math.abs(v.toDouble())
            sum += v * v
            if (a > maxAbs) maxAbs = a
        }
        return mapOf(
            "dim" to embedding.size.toDouble(),
            "norm" to sqrt(sum),
            "maxAbs" to maxAbs,
        )
    }
}

/**
 * Votación temporal: exige `minConsecutive` ventanas consecutivas por encima del umbral.
 * Se dispara una sola vez por episodio (flanco de subida) hasta que la puntuación cae
 * por debajo de `releaseThreshold` (histéresis) o se llama a [reset].
 */
class TriggerVoter(
    private val minConsecutive: Int,
    private val releaseThreshold: Double = 0.0,
) {
    private var consecutive = 0
    private var latched = false
    private var lastScore = 0.0

    init {
        require(minConsecutive >= 1) { "minConsecutive debe ser >= 1" }
    }

    fun observe(score: Double, threshold: Double): Boolean {
        lastScore = score
        if (latched) {
            if (score < minOf(threshold, releaseThreshold)) latched = false
            return false
        }
        if (score >= threshold) {
            consecutive++
            if (consecutive >= minConsecutive) {
                latched = true
                consecutive = 0
                return true
            }
        } else {
            consecutive = 0
        }
        return false
    }

    fun consecutiveCount(): Int = consecutive

    fun isLatched(): Boolean = latched

    fun lastScore(): Double = lastScore

    fun reset() {
        consecutive = 0
        latched = false
        lastScore = 0.0
    }
}
