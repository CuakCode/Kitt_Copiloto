package com.copiloto.core.ml

import com.copiloto.core.common.AppResult
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class LogMelConfig(
    val sampleRate: Int = 16000,
    val windowSamples: Int = 512,
    val hopSamples: Int = 160,
    val numMels: Int = 40,
    val frames: Int = 32,
    val fMinHz: Double = 20.0,
    val fMaxHz: Double = 7600.0,
) {
    val featureSize: Int get() = frames * numMels
    val requiredSamples: Int get() = windowSamples + (frames - 1) * hopSamples

    fun validate(): List<String> = buildList {
        if (sampleRate != 16000) add("sampleRate debe ser 16000")
        if (windowSamples < 256 || windowSamples > 2048 || (windowSamples and (windowSamples - 1)) != 0) {
            add("windowSamples debe ser potencia de 2 entre 256 y 2048")
        }
        if (hopSamples !in 80..windowSamples) add("hopSamples fuera de rango")
        if (numMels !in 8..128) add("numMels fuera de rango")
        if (frames !in 8..128) add("frames fuera de rango")
        if (fMinHz <= 0.0 || fMaxHz <= fMinHz || fMaxHz >= sampleRate / 2.0) add("rango de mel inválido")
    }
}

/**
 * Extractor log-mel con FFT radix-2 propia, ventana Hann y banco de filtros triangulares.
 * Los búferes internos se reservan una sola vez; [extractWindow] devuelve un vector de
 * `frames * numMels` normalizado (media 0, desviación 1) listo para el modelo ONNX.
 */
class LogMelExtractor(val config: LogMelConfig) {

    private val fftSize = config.windowSamples
    private val bins = fftSize / 2 + 1
    private val hann = FloatArray(fftSize) { i -> (0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))).toFloat() }
    private val bitRev = IntArray(fftSize)
    private val cosTable = FloatArray(fftSize / 2) { k -> cos(2.0 * PI * k / fftSize).toFloat() }
    private val sinTable = FloatArray(fftSize / 2) { k -> sin(2.0 * PI * k / fftSize).toFloat() }
    private val fftRe = FloatArray(fftSize)
    private val fftIm = FloatArray(fftSize)
    private val power = FloatArray(bins)
    private val melFilters: Array<FloatArray>
    private val paddedInput = FloatArray(config.requiredSamples)

    init {
        val errors = config.validate()
        require(errors.isEmpty()) { "LogMelConfig inválida: $errors" }
        var bits = 0
        while ((1 shl bits) < fftSize) bits++
        for (i in 0 until fftSize) {
            var x = i
            var r = 0
            for (b in 0 until bits) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            bitRev[i] = r
        }
        melFilters = buildMelFilters(config)
    }

    fun extractWindow(samples: FloatArray): FloatArray {
        val out = FloatArray(config.featureSize)
        extractWindowInto(samples, out)
        return out
    }

    fun extractWindowInto(samples: FloatArray, out: FloatArray) {
        require(out.size == config.featureSize) { "out debe medir ${config.featureSize}" }
        val required = config.requiredSamples
        val source: FloatArray
        if (samples.size >= required) {
            source = samples
        } else {
            java.util.Arrays.fill(paddedInput, 0f)
            System.arraycopy(samples, 0, paddedInput, required - samples.size, samples.size)
            source = paddedInput
        }
        val base = source.size - required
        for (frame in 0 until config.frames) {
            val frameOffset = base + frame * config.hopSamples
            for (i in 0 until fftSize) {
                fftRe[i] = source[frameOffset + i] * hann[i]
                fftIm[i] = 0f
            }
            fft(fftRe, fftIm)
            for (k in 0 until bins) {
                power[k] = fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k]
            }
            val outBase = frame * config.numMels
            for (m in 0 until config.numMels) {
                val filter = melFilters[m]
                var sum = 0f
                for (k in 0 until bins) sum += power[k] * filter[k]
                out[outBase + m] = ln(if (sum < 1e-10f) 1e-10 else sum.toDouble()).toFloat()
            }
        }
        normalizeInPlace(out)
    }

    private fun normalizeInPlace(values: FloatArray) {
        var mean = 0.0
        for (v in values) mean += v
        mean /= values.size
        var variance = 0.0
        for (v in values) {
            val d = v - mean
            variance += d * d
        }
        variance /= values.size
        val invStd = (1.0 / sqrt(variance + 1e-5)).toFloat()
        val meanF = mean.toFloat()
        for (i in values.indices) values[i] = (values[i] - meanF) * invStd
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        for (i in 0 until n) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            val step = n / len
            var start = 0
            while (start < n) {
                var k = 0
                for (j in 0 until half) {
                    val wr = cosTable[k]
                    val wi = -sinTable[k]
                    val a = start + j
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                    k += step
                }
                start += len
            }
            len = len shl 1
        }
    }

    private fun buildMelFilters(cfg: LogMelConfig): Array<FloatArray> {
        val fftBins = cfg.windowSamples / 2 + 1
        val melMin = hzToMel(cfg.fMinHz)
        val melMax = hzToMel(cfg.fMaxHz)
        val points = DoubleArray(cfg.numMels + 2) { i ->
            melToHz(melMin + (melMax - melMin) * i / (cfg.numMels + 1))
        }
        val binFreq = DoubleArray(fftBins) { k -> k.toDouble() * cfg.sampleRate / cfg.windowSamples }
        return Array(cfg.numMels) { m ->
            val left = points[m]
            val center = points[m + 1]
            val right = points[m + 2]
            FloatArray(fftBins) { k ->
                val f = binFreq[k]
                val w = when {
                    f <= left || f >= right -> 0.0
                    f <= center -> (f - left) / (center - left)
                    else -> (right - f) / (right - center)
                }
                w.toFloat()
            }
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    companion object {
        fun fromSpec(spec: com.copiloto.core.config.ModelSpec): AppResult<LogMelExtractor> {
            return try {
                val extractor = LogMelExtractor(
                    LogMelConfig(
                        sampleRate = spec.sampleRate ?: 16000,
                        windowSamples = spec.windowSamples ?: 512,
                        hopSamples = spec.hopSamples ?: 160,
                        numMels = spec.numMels ?: 40,
                        frames = spec.frames ?: 32,
                    ),
                )
                AppResult.Success(extractor)
            } catch (e: IllegalArgumentException) {
                AppResult.Failure(com.copiloto.core.common.AppError.Model("Configuración log-mel inválida: ${e.message}", e))
            }
        }
    }
}
