package com.copiloto.core.audio

import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException

data class ChimePcmStats(
    val peak: Double,
    val rms: Double,
)

object ConfirmationToneGenerator {
    const val SAMPLE_RATE = 16000
    /** Silencio inicial para despertar amplificador/Bluetooth sin comerse el ataque. */
    const val PRE_ROLL_MS = 80
    const val FIRST_NOTE_MS = 90
    const val SECOND_NOTE_MS = 110
    /** Silencio final: garantiza cola audible y buffer suficiente para drenar. */
    const val TAIL_SILENCE_MS = 180
    const val TOTAL_DURATION_MS = PRE_ROLL_MS + FIRST_NOTE_MS + SECOND_NOTE_MS + TAIL_SILENCE_MS
    /** Compatibilidad con logs/tests previos: duración total del chime. */
    const val DURATION_MS = TOTAL_DURATION_MS
    const val AMPLITUDE = 0.60
    const val FADE_MS = 8

    fun synthesize(sampleRate: Int = SAMPLE_RATE): ShortArray {
        val rate = sampleRate.coerceAtLeast(8000)
        val total = rate * TOTAL_DURATION_MS / 1000
        val out = ShortArray(total)
        val pre = rate * PRE_ROLL_MS / 1000
        val first = rate * FIRST_NOTE_MS / 1000
        val second = rate * SECOND_NOTE_MS / 1000
        writeNote(out, pre, first, 880.0, rate)
        writeNote(out, pre + first, second, 1320.0, rate)
        return out
    }

    /** Rellena con silencio final hasta que el PCM tenga al menos [minBytes] bytes. */
    fun padToMinBytes(pcm: ShortArray, minBytes: Int): ShortArray {
        if (minBytes <= 0 || pcm.size * Short.SIZE_BYTES >= minBytes) return pcm
        val targetSamples = (minBytes + Short.SIZE_BYTES - 1) / Short.SIZE_BYTES
        return pcm.copyOf(maxOf(pcm.size, targetSamples))
    }

    fun stats(pcm: ShortArray): ChimePcmStats {
        if (pcm.isEmpty()) return ChimePcmStats(0.0, 0.0)
        var peak = 0
        var sumSq = 0.0
        for (sample in pcm) {
            val value = sample.toInt()
            val a = abs(value)
            if (a > peak) peak = a
            val normalized = value / 32767.0
            sumSq += normalized * normalized
        }
        return ChimePcmStats(
            peak = (peak / 32767.0).coerceIn(0.0, 1.0),
            rms = sqrt(sumSq / pcm.size).coerceIn(0.0, 1.0),
        )
    }

    private fun writeNote(out: ShortArray, offset: Int, count: Int, freqHz: Double, rate: Int) {
        if (count <= 0) return
        val fade = min(rate * FADE_MS / 1000, count / 2).coerceAtLeast(1)
        for (i in 0 until count) {
            if (offset + i >= out.size) break
            val fadeIn = min(1.0, i.toDouble() / fade)
            val fadeOut = min(1.0, (count - 1 - i).toDouble() / fade)
            val env = min(fadeIn, fadeOut).coerceIn(0.0, 1.0)
            val value = sin(2.0 * PI * freqHz * i / rate) * env * AMPLITUDE
            out[offset + i] = (value.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).roundToInt().toShort()
        }
    }
}

/** Decide si debe sonar el chime al activar el disparador (voz o botón Mic). */
object TranscriptionChimePolicy {
    fun shouldPlay(
        enabled: Boolean,
        cancelled: Boolean,
        callActive: Boolean,
    ): Boolean = enabled && !cancelled && !callActive

    fun reason(
        enabled: Boolean,
        cancelled: Boolean,
        callActive: Boolean,
    ): String = when {
        !enabled -> "disabled"
        cancelled -> "cancelled"
        callActive -> "call_active"
        else -> "ok"
    }
}

/** Entorno de audio no sensible leído por el reproductor para diagnóstico. */
data class ChimeAudioEnvironment(
    val audioMode: Int = -1,
    val streamVolume: Int = -1,
    val maxVolume: Int = -1,
)

/** Resultado no sensible del chime para logs y para el botón PROBAR de Ajustes. */
data class ChimePlaybackResult(
    val played: Boolean = false,
    val durationMs: Int = ConfirmationToneGenerator.TOTAL_DURATION_MS,
    val sampleRate: Int = ConfirmationToneGenerator.SAMPLE_RATE,
    val pcmPeak: Double = 0.0,
    val pcmRms: Double = 0.0,
    val minBufferBytes: Int = 0,
    val bufferBytes: Int = 0,
    val bytesWritten: Int = 0,
    val trackState: String = "NOT_STARTED",
    val headFinal: Int = 0,
    val audioMode: Int = -1,
    val streamVolume: Int = -1,
    val maxVolume: Int = -1,
    val usage: String = ConfirmationTonePlayer.USAGE_LABEL,
    val contentType: String = ConfirmationTonePlayer.CONTENT_TYPE_LABEL,
    val reason: String = "not_started",
    val error: String? = null,
)

/** Contrato mínimo testable del track de audio del chime. */
interface ChimeTrack {
    val minBufferBytes: Int
    val bufferBytes: Int
    val trackState: String
    val isInitialized: Boolean
    /** Devuelve frames escritos o un código negativo de error. */
    fun write(pcm: ShortArray): Int
    fun play()
    /** Espera acotadamente al drenaje y devuelve la posición final del cabezal en frames. */
    fun awaitCompletion(durationMs: Int): Int
    fun stop()
    fun release()
}

/**
 * Chime local con la MISMA configuración de salida que Piper TTS (`VoiceAudioOutput`:
 * USAGE_ASSISTANCE_NAVIGATION_GUIDANCE + CONTENT_TYPE_SPEECH, mono PCM16, MODE_STREAM,
 * buffer ~200 ms). Sigue el patrón verificado de PcmAudioPlayer: play() + escritura en
 * bloques WRITE_BLOCKING, volumen explícito 1.0 y espera al drenaje real antes de liberar.
 */
class ConfirmationTonePlayer(
    private val sampleRate: Int = ConfirmationToneGenerator.SAMPLE_RATE,
    private val audioEnvironmentProvider: () -> ChimeAudioEnvironment = { ChimeAudioEnvironment() },
    private val trackFactory: (Int) -> ChimeTrack = { rate -> AndroidChimeTrack(rate) },
) {
    fun play(): Boolean = playDetailed().played

    fun playDetailed(): ChimePlaybackResult {
        val env = runCatching { audioEnvironmentProvider() }.getOrDefault(ChimeAudioEnvironment())
        var track: ChimeTrack? = null
        var result: ChimePlaybackResult? = null
        try {
            val created = trackFactory(sampleRate)
            track = created
            val minBuffer = created.minBufferBytes
            val buffer = created.bufferBytes
            if (!created.isInitialized) {
                result = ChimePlaybackResult(
                    played = false,
                    minBufferBytes = minBuffer,
                    bufferBytes = buffer,
                    trackState = created.trackState,
                    audioMode = env.audioMode,
                    streamVolume = env.streamVolume,
                    maxVolume = env.maxVolume,
                    reason = "track_not_initialized",
                    error = "state=${created.trackState}",
                )
            } else {
                val base = ConfirmationToneGenerator.synthesize(sampleRate)
                val pcm = ConfirmationToneGenerator.padToMinBytes(base, minBuffer)
                val stats = ConfirmationToneGenerator.stats(pcm)
                val durationMs = pcm.size * 1000 / sampleRate.coerceAtLeast(1)
                created.play()
                val writtenFrames = created.write(pcm)
                val bytesWritten = if (writtenFrames > 0) writtenFrames * Short.SIZE_BYTES else writtenFrames
                if (writtenFrames < 0) {
                    result = ChimePlaybackResult(
                        played = false,
                        durationMs = durationMs,
                        sampleRate = sampleRate,
                        pcmPeak = stats.peak,
                        pcmRms = stats.rms,
                        minBufferBytes = minBuffer,
                        bufferBytes = buffer,
                        bytesWritten = bytesWritten,
                        trackState = created.trackState,
                        headFinal = 0,
                        audioMode = env.audioMode,
                        streamVolume = env.streamVolume,
                        maxVolume = env.maxVolume,
                        reason = "write_error",
                        error = "write=$writtenFrames",
                    )
                } else {
                    val headFinal = if (writtenFrames == pcm.size) created.awaitCompletion(durationMs) else 0
                    val complete = writtenFrames == pcm.size && headFinal >= pcm.size
                    val volumeZero = env.streamVolume == 0
                    result = ChimePlaybackResult(
                        played = complete,
                        durationMs = durationMs,
                        sampleRate = sampleRate,
                        pcmPeak = stats.peak,
                        pcmRms = stats.rms,
                        minBufferBytes = minBuffer,
                        bufferBytes = buffer,
                        bytesWritten = bytesWritten,
                        trackState = created.trackState,
                        headFinal = headFinal,
                        audioMode = env.audioMode,
                        streamVolume = env.streamVolume,
                        maxVolume = env.maxVolume,
                        reason = when {
                            !complete -> "playback_incomplete"
                            volumeZero -> "volume_zero"
                            else -> "ok"
                        },
                        error = when {
                            !complete -> "short_write_or_timeout"
                            volumeZero -> "stream_volume_zero"
                            else -> null
                        },
                    )
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            result = ChimePlaybackResult(
                played = false,
                sampleRate = sampleRate,
                trackState = track?.let { runCatching { it.trackState }.getOrDefault("ERROR") } ?: "ERROR",
                audioMode = env.audioMode,
                streamVolume = env.streamVolume,
                maxVolume = env.maxVolume,
                reason = "exception",
                error = t.javaClass.simpleName,
            )
        } finally {
            try {
                track?.stop()
            } catch (_: Throwable) {
            }
            try {
                track?.release()
            } catch (_: Throwable) {
            }
        }
        return result ?: ChimePlaybackResult(reason = "no_result", error = "missing_result")
    }

    companion object {
        const val USAGE_LABEL = VoiceAudioOutput.USAGE_LABEL
        const val CONTENT_TYPE_LABEL = VoiceAudioOutput.CONTENT_TYPE_LABEL
    }
}

private class AndroidChimeTrack(sampleRate: Int) : ChimeTrack {
    private val minBuffer: Int = VoiceAudioOutput.minBufferBytes(sampleRate)
    private val buffer: Int = VoiceAudioOutput.bufferBytes(sampleRate)
    private val chunkFrames: Int = sampleRate / 10
    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(VoiceAudioOutput.audioAttributes())
        .setAudioFormat(VoiceAudioOutput.audioFormat(sampleRate))
        .setBufferSizeInBytes(buffer)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
        .also { runCatching { it.setVolume(1f) } }
    private var totalFrames: Int = 0

    override val minBufferBytes: Int get() = minBuffer
    override val bufferBytes: Int get() = buffer
    override val isInitialized: Boolean get() = track.state == AudioTrack.STATE_INITIALIZED
    override val trackState: String
        get() {
            val state = when (track.state) {
                AudioTrack.STATE_INITIALIZED -> "INITIALIZED"
                AudioTrack.STATE_UNINITIALIZED -> "UNINITIALIZED"
                else -> "STATE_${track.state}"
            }
            val play = when (track.playState) {
                AudioTrack.PLAYSTATE_PLAYING -> "PLAYING"
                AudioTrack.PLAYSTATE_PAUSED -> "PAUSED"
                AudioTrack.PLAYSTATE_STOPPED -> "STOPPED"
                else -> "PLAY_${track.playState}"
            }
            return "${state}_${play}"
        }

    override fun write(pcm: ShortArray): Int {
        totalFrames = pcm.size
        var offset = 0
        while (offset < pcm.size) {
            val count = minOf(chunkFrames, pcm.size - offset)
            val written = track.write(pcm, offset, count, AudioTrack.WRITE_BLOCKING)
            if (written < 0) return written
            if (written == 0) return offset
            offset += written
        }
        return offset
    }

    override fun play() {
        track.play()
    }

    override fun awaitCompletion(durationMs: Int): Int {
        val deadlineNs = System.nanoTime() + (durationMs + 500L) * 1_000_000L
        while (System.nanoTime() < deadlineNs) {
            val head = runCatching { track.playbackHeadPosition }.getOrDefault(0)
            if (head >= totalFrames) return head
            try {
                Thread.sleep(10L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return runCatching { track.playbackHeadPosition }.getOrDefault(0)
            }
        }
        return runCatching { track.playbackHeadPosition }.getOrDefault(0)
    }

    override fun stop() {
        if (track.playState != AudioTrack.PLAYSTATE_STOPPED) track.stop()
    }

    override fun release() {
        track.release()
    }
}
