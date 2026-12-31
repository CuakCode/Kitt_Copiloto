package com.copiloto.core.audio

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp

/**
 * Fuente de PCM16 mono. [AudioRecordController] es la implementación de producción;
 * [WavPcmSource] permite reproducir fixtures en tests y en el diagnóstico offline.
 */
interface PcmSource {
    val sampleRate: Int

    fun start(onFrame: (ShortArray, Int) -> Unit, onError: (AppError) -> Unit): AppResult<Unit>

    fun stop()
}

/** Lee un WAV PCM16 y emite tramas del tamaño configurado (sin bucle de captura real). */
class WavPcmSource(
    private val samples: ShortArray,
    override val sampleRate: Int,
    private val frameMs: Int = 30,
    private val realtime: Boolean = false,
) : PcmSource {

    constructor(audio: WavAudio, frameMs: Int = 30, realtime: Boolean = false) : this(
        WavFile.toShorts(audio), audio.sampleRate, frameMs, realtime,
    )

    @Volatile
    private var running = false
    private var thread: Thread? = null

    override fun start(onFrame: (ShortArray, Int) -> Unit, onError: (AppError) -> Unit): AppResult<Unit> {
        if (running) return AppResult.Failure(AppError.Audio("WavPcmSource ya iniciada"))
        running = true
        val frameSamples = maxOf(1, sampleRate * frameMs / 1000)
        val frame = ShortArray(frameSamples)
        val frameDurationMs = frameMs.toLong()
        thread = Thread({
            var pos = 0
            try {
                while (running && pos < samples.size) {
                    val count = minOf(frameSamples, samples.size - pos)
                    System.arraycopy(samples, pos, frame, 0, count)
                    pos += count
                    onFrame(frame, count)
                    if (realtime) Thread.sleep(frameDurationMs)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: RuntimeException) {
                if (running) onError(AppError.Audio("Error procesando WAV: ${e.message}", e))
            }
        }, "copiloto-wav-source")
        thread?.start()
        return AppResult.Success(Unit)
    }

    override fun stop() {
        running = false
        thread?.interrupt()
        thread?.join(1000)
        thread = null
    }
}

/** Envuelve la carga de un WAV desde bytes para el diagnóstico offline. */
fun loadWavSource(bytes: ByteArray, frameMs: Int = 30): AppResult<WavPcmSource> = when (val wav = WavFile.read(bytes)) {
    is AppResult.Success -> runCatchingApp({ AppError.Audio("WAV inválido: ${it.message}", it) }) {
        WavPcmSource(wav.value, frameMs)
    }
    is AppResult.Failure -> wav
}
