package com.copiloto.core.domain

import kotlin.math.sqrt

data class StreamScore(
    val score: Double,
    val templateScore: Double,
    val centroidScore: Double,
    val bestTemplateIndex: Int,
    val alignmentShift: Int,
)

data class PeakScore(
    val score: Double,
    val templateScore: Double,
    val centroidScore: Double,
    val bestTemplateIndex: Int,
    val alignmentShift: Int,
    val peakStepIndex: Int,
)

/**
 * Anillo de embeddings de 96-d para la detección en vivo. `push` copia al slot preasignado
 * (sin asignaciones) y `chronological` permite recorrer la historia de más antiguo a más nuevo.
 */
class EmbeddingRing(val capacity: Int, val dim: Int) {
    private val slots = Array(capacity) { FloatArray(dim) }
    private var nextIndex = 0
    var size: Int = 0
        private set

    init {
        require(capacity > 0 && dim > 0)
    }

    fun clear() {
        size = 0
        nextIndex = 0
    }

    fun push(embedding: FloatArray) {
        require(embedding.size == dim) { "embedding de ${embedding.size} dims, esperado $dim" }
        System.arraycopy(embedding, 0, slots[nextIndex], 0, dim)
        nextIndex = (nextIndex + 1) % capacity
        if (size < capacity) size++
    }

    fun chronological(index: Int): FloatArray {
        require(index in 0 until size) { "índice $index fuera de rango (size=$size)" }
        val start = if (size < capacity) 0 else nextIndex
        return slots[(start + index) % capacity]
    }
}

/**
 * Puntuación temporal alineada para plantillas de openWakeWord:
 *  - Cada plantilla es una secuencia de L embeddings de 96-d normalizados (L×96).
 *  - Se compara contra la ventana de L embeddings de la historia viva con pequeños
 *    desplazamientos (±tol pasos de 80 ms) y se toma la media de las similitudes coseno.
 *  - El "centroide" es una plantilla de secuencia alineada por el final (media por posición
 *    de todas las tomas) y se puntúa igual que las demás; el score final es el máximo entre
 *    plantillas y centroide.
 */
object TriggerSequenceScoring {
    const val DEFAULT_SHIFT_TOLERANCE = 2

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

    fun norm(v: FloatArray): Double {
        var sum = 0.0
        for (x in v) sum += x.toDouble() * x
        return sqrt(sum)
    }

    fun l2Normalize(v: FloatArray): FloatArray {
        val n = norm(v)
        if (n < 1e-9) return v.copyOf()
        return FloatArray(v.size) { (v[it] / n).toFloat() }
    }

    fun meanVector(vectors: List<FloatArray>): FloatArray {
        require(vectors.isNotEmpty())
        val out = FloatArray(vectors.first().size)
        for (v in vectors) {
            require(v.size == out.size) { "vectores de dimensión distinta" }
            for (i in out.indices) out[i] += v[i]
        }
        val inv = 1f / vectors.size
        for (i in out.indices) out[i] *= inv
        return out
    }

    /** Media de todos los embeddings de todas las tomas, normalizada L2 (resumen persistido). */
    fun centroidOfSequences(sequences: List<List<FloatArray>>): FloatArray {
        val all = ArrayList<FloatArray>()
        for (seq in sequences) all.addAll(seq)
        require(all.isNotEmpty()) { "secuencias vacías" }
        return l2Normalize(meanVector(all))
    }

    /** Plantilla de centroide alineada por el final: longitud = máxima L de las tomas. */
    fun buildCentroidTemplate(sequences: List<List<FloatArray>>): List<FloatArray> {
        val nonEmpty = sequences.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return emptyList()
        val dim = nonEmpty.first().first().size
        val maxLen = nonEmpty.maxOf { it.size }
        val acc = Array(maxLen) { DoubleArray(dim) }
        val counts = IntArray(maxLen)
        for (seq in nonEmpty) {
            val offset = maxLen - seq.size
            for (i in seq.indices) {
                val e = seq[i]
                require(e.size == dim) { "embeddings de dimensión distinta" }
                val dst = acc[offset + i]
                for (d in 0 until dim) dst[d] += e[d].toDouble()
                counts[offset + i]++
            }
        }
        return List(maxLen) { pos ->
            val count = counts[pos].coerceAtLeast(1)
            val avg = FloatArray(dim) { d -> (acc[pos][d] / count).toFloat() }
            l2Normalize(avg)
        }
    }

    /** Mejor media coseno alineada para una plantilla terminando en `endIndex` de la historia. */
    fun scoreAligned(template: List<FloatArray>, history: List<FloatArray>, endIndex: Int = history.size - 1, tolerance: Int = DEFAULT_SHIFT_TOLERANCE): Pair<Double, Int>? {
        val length = template.size
        if (length == 0 || history.isEmpty()) return null
        var best = Double.NEGATIVE_INFINITY
        var bestShift = 0
        for (shift in -tolerance..tolerance) {
            val windowEnd = endIndex - shift
            val start = windowEnd - length + 1
            if (start < 0 || windowEnd >= history.size) continue
            var sum = 0.0
            for (i in 0 until length) sum += cosine(template[i], history[start + i])
            val mean = sum / length
            if (mean > best) {
                best = mean
                bestShift = shift
            }
        }
        return if (best == Double.NEGATIVE_INFINITY) null else best to bestShift
    }

    /** Puntuación de la historia terminando en el último embedding (detección en vivo). */
    fun scoreStream(
        history: List<FloatArray>,
        templates: List<List<FloatArray>>,
        centroidTemplate: List<FloatArray>?,
        tolerance: Int = DEFAULT_SHIFT_TOLERANCE,
    ): StreamScore = scoreAtIndex(history, history.size - 1, templates, centroidTemplate, tolerance)

    private fun scoreAtIndex(
        history: List<FloatArray>,
        endIndex: Int,
        templates: List<List<FloatArray>>,
        centroidTemplate: List<FloatArray>?,
        tolerance: Int,
    ): StreamScore {
        var bestTemplate = Double.NEGATIVE_INFINITY
        var bestTemplateIndex = -1
        var bestTemplateShift = 0
        for (i in templates.indices) {
            val (score, shift) = scoreAligned(templates[i], history, endIndex, tolerance) ?: continue
            if (score > bestTemplate) {
                bestTemplate = score
                bestTemplateIndex = i
                bestTemplateShift = shift
            }
        }
        var bestCentroid = Double.NEGATIVE_INFINITY
        var bestCentroidShift = 0
        if (centroidTemplate != null && centroidTemplate.isNotEmpty()) {
            val res = scoreAligned(centroidTemplate, history, endIndex, tolerance)
            if (res != null) {
                bestCentroid = res.first
                bestCentroidShift = res.second
            }
        }
        val useCentroid = bestCentroid > bestTemplate
        return StreamScore(
            score = maxOf(bestTemplate, bestCentroid).let { if (it == Double.NEGATIVE_INFINITY) 0.0 else it },
            templateScore = if (bestTemplate == Double.NEGATIVE_INFINITY) 0.0 else bestTemplate,
            centroidScore = if (bestCentroid == Double.NEGATIVE_INFINITY) 0.0 else bestCentroid,
            bestTemplateIndex = if (useCentroid) -1 else bestTemplateIndex,
            alignmentShift = if (useCentroid) bestCentroidShift else bestTemplateShift,
        )
    }

    /** Igual que [scoreStream] pero sobre el anillo preasignado (sin crear listas). */
    fun scoreRing(
        ring: EmbeddingRing,
        templates: List<List<FloatArray>>,
        centroidTemplate: List<FloatArray>?,
        tolerance: Int = DEFAULT_SHIFT_TOLERANCE,
    ): StreamScore {
        val n = ring.size
        if (n == 0) return StreamScore(0.0, 0.0, 0.0, -1, 0)
        val endIndex = n - 1
        var bestTemplate = Double.NEGATIVE_INFINITY
        var bestTemplateIndex = -1
        var bestTemplateShift = 0
        for (ti in templates.indices) {
            val template = templates[ti]
            val length = template.size
            if (length == 0) continue
            for (shift in -tolerance..tolerance) {
                val windowEnd = endIndex - shift
                val start = windowEnd - length + 1
                if (start < 0 || windowEnd >= n) continue
                var sum = 0.0
                for (k in 0 until length) sum += cosine(template[k], ring.chronological(start + k))
                val mean = sum / length
                if (mean > bestTemplate) {
                    bestTemplate = mean
                    bestTemplateIndex = ti
                    bestTemplateShift = shift
                }
            }
        }
        var bestCentroid = Double.NEGATIVE_INFINITY
        var bestCentroidShift = 0
        if (centroidTemplate != null && centroidTemplate.isNotEmpty()) {
            val length = centroidTemplate.size
            for (shift in -tolerance..tolerance) {
                val windowEnd = endIndex - shift
                val start = windowEnd - length + 1
                if (start < 0 || windowEnd >= n) continue
                var sum = 0.0
                for (k in 0 until length) sum += cosine(centroidTemplate[k], ring.chronological(start + k))
                val mean = sum / length
                if (mean > bestCentroid) {
                    bestCentroid = mean
                    bestCentroidShift = shift
                }
            }
        }
        val useCentroid = bestCentroid > bestTemplate
        return StreamScore(
            score = maxOf(bestTemplate, bestCentroid).let { if (it == Double.NEGATIVE_INFINITY) 0.0 else it },
            templateScore = if (bestTemplate == Double.NEGATIVE_INFINITY) 0.0 else bestTemplate,
            centroidScore = if (bestCentroid == Double.NEGATIVE_INFINITY) 0.0 else bestCentroid,
            bestTemplateIndex = if (useCentroid) -1 else bestTemplateIndex,
            alignmentShift = if (useCentroid) bestCentroidShift else bestTemplateShift,
        )
    }

    /** Recorre todo el stream (p. ej. 10 s de música) y devuelve el pico de puntuación. */
    fun peakScoreOverStream(
        stream: List<FloatArray>,
        templates: List<List<FloatArray>>,
        centroidTemplate: List<FloatArray>?,
        tolerance: Int = DEFAULT_SHIFT_TOLERANCE,
    ): PeakScore {
        if (stream.isEmpty() || templates.isEmpty()) {
            return PeakScore(0.0, 0.0, 0.0, -1, 0, -1)
        }
        var peak = PeakScore(0.0, 0.0, 0.0, -1, 0, -1)
        for (end in stream.indices) {
            val s = scoreAtIndex(stream, end, templates, centroidTemplate, tolerance)
            if (s.score > peak.score || peak.peakStepIndex < 0) {
                peak = PeakScore(s.score, s.templateScore, s.centroidScore, s.bestTemplateIndex, s.alignmentShift, end)
            }
        }
        return peak
    }
}
