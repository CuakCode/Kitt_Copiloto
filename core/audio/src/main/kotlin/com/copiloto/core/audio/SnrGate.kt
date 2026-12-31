package com.copiloto.core.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Compuerta SNR adaptativa con suelo de ruido móvil en dB.
 * El suelo solo se actualiza cuando la trama está cerrada (no contamina con la señal)
 * y se limita su velocidad para seguir cambios de ruido de rodadura.
 */
class SnrGate(
    thresholdDb: Double = 8.0,
    private val noiseAlpha: Double = 0.02,
    private val hangoverFrames: Int = 2,
) {
    var thresholdDb: Double = thresholdDb
        private set

    private var noiseFloorDb: Double = Double.NaN
    private var holdFrames: Int = 0
    private var framesSeen: Int = 0
    private var consecutiveOpen: Int = 0

    fun setThreshold(db: Double) {
        thresholdDb = db
    }

    fun reset(initialNoiseFloorDb: Double = Double.NaN) {
        noiseFloorDb = if (initialNoiseFloorDb.isNaN()) Double.NaN else initialNoiseFloorDb.coerceIn(MIN_DB, MAX_DB)
        holdFrames = 0
        framesSeen = 0
        consecutiveOpen = 0
        lastRmsDb = 0.0
        lastSnrDb = 0.0
        lastOpen = false
        lastTriggerOpen = false
    }

    fun noiseFloorDb(): Double = noiseFloorDb

    @Volatile
    var lastRmsDb: Double = 0.0
        private set

    @Volatile
    var lastSnrDb: Double = 0.0
        private set

    @Volatile
    var lastOpen: Boolean = false
        private set

    @Volatile
    var lastTriggerOpen: Boolean = false
        private set

    /**
     * Versión sin asignaciones para el hilo de audio: actualiza el estado interno y
     * devuelve si la trama supera el umbral (sin hangover). El resultado queda en
     * [lastSnrDb], [lastOpen] y [lastTriggerOpen].
     */
    fun updateInPlace(rmsLinear: Double): Boolean {
        // Los dos primeros frames de AudioRecord pueden llegar en silencio digital (~0):
        // sin un piso y un warmup el suelo quedaba en -180 dB y el SNR se disparaba a 95-146 dB.
        val rmsDb = (20.0 * log10(rmsLinear.coerceAtLeast(1e-9))).coerceIn(MIN_DB, MAX_DB)
        framesSeen++
        val warmup = framesSeen <= WARMUP_FRAMES
        if (noiseFloorDb.isNaN()) noiseFloorDb = rmsDb
        val rawOpen = !warmup && (rmsDb - noiseFloorDb) >= thresholdDb
        if (warmup) {
            // Convergencia rápida del suelo durante los primeros ~240 ms.
            noiseFloorDb += WARMUP_ALPHA * (rmsDb - noiseFloorDb)
        } else {
            val alpha = when {
                !rawOpen -> noiseAlpha
                consecutiveOpen > SUSTAINED_OPEN_FRAMES -> noiseAlpha
                else -> noiseAlpha * OPEN_ADAPT_FACTOR
            }
            noiseFloorDb += alpha * (rmsDb - noiseFloorDb)
        }
        if (noiseFloorDb.isNaN() || noiseFloorDb > rmsDb) noiseFloorDb = rmsDb
        noiseFloorDb = noiseFloorDb.coerceIn(MIN_DB, MAX_DB)
        consecutiveOpen = if (rawOpen) consecutiveOpen + 1 else 0

        val hangoverOpen = !rawOpen && !warmup && holdFrames > 0
        if (rawOpen) {
            holdFrames = hangoverFrames
        } else if (holdFrames > 0) {
            holdFrames--
        }
        val snrDb = (rmsDb - noiseFloorDb).coerceIn(0.0, MAX_SNR_DB)
        lastRmsDb = rmsDb
        lastSnrDb = snrDb
        lastOpen = rawOpen || hangoverOpen
        lastTriggerOpen = rawOpen
        return rawOpen
    }

    /** Variante que devuelve un objeto [Reading] (para tests/diagnóstico, no usar en hilo de audio). */
    fun update(rmsLinear: Double): Reading {
        updateInPlace(rmsLinear)
        return Reading(
            rmsDb = lastRmsDb,
            noiseFloorDb = noiseFloorDb,
            snrDb = lastSnrDb,
            open = lastOpen,
            triggerOpen = lastTriggerOpen,
        )
    }

    data class Reading(
        val rmsDb: Double,
        val noiseFloorDb: Double,
        val snrDb: Double,
        val open: Boolean,
        val triggerOpen: Boolean,
    )

    companion object {
        private const val MIN_DB = -70.0
        private const val MAX_DB = 0.0
        private const val MAX_SNR_DB = 60.0
        private const val WARMUP_FRAMES = 8
        private const val WARMUP_ALPHA = 0.35
        private const val SUSTAINED_OPEN_FRAMES = 40
        private const val OPEN_ADAPT_FACTOR = 0.15

        fun rms(samples: FloatArray, offset: Int = 0, count: Int = samples.size - offset): Double {
            if (count <= 0) return 0.0
            var sum = 0.0
            val end = offset + count
            var i = offset
            while (i < end) {
                val v = samples[i].toDouble()
                sum += v * v
                i++
            }
            return sqrt(sum / count)
        }
    }
}
