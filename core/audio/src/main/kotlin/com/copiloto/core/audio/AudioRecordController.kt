package com.copiloto.core.audio

import android.Manifest
import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp

data class AudioCaptureSpec(
    val sampleRate: Int = 16000,
    val frameMs: Int = 30,
    val audioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION,
    val enableNoiseSuppressor: Boolean = false,
    val enableEchoCanceler: Boolean = false,
) {
    val frameSamples: Int get() = sampleRate * frameMs / 1000
}

/**
 * Único dueño de `AudioRecord`. El hilo de lectura es dedicado, de prioridad urgente de audio,
 * y reutiliza siempre el mismo ShortArray (cero asignaciones en el bucle de captura).
 */
class AudioRecordController(
    private val spec: AudioCaptureSpec = AudioCaptureSpec(),
    private val hasPermission: () -> Boolean = { true },
    private val preferredDeviceProvider: () -> AudioDeviceInfo? = { null },
) : PcmSource {

    override val sampleRate: Int get() = spec.sampleRate

    private var audioRecord: AudioRecord? = null
    private var thread: Thread? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    /** Fuente realmente abierta (VOICE_RECOGNITION o MIC si hubo fallback). */
    var activeAudioSource: Int = spec.audioSource
        private set

    @Volatile
    var noiseSuppressorActive: Boolean = false
        private set

    @Volatile
    var echoCancelerActive: Boolean = false
        private set

    @Volatile
    private var running: Boolean = false

    override fun start(
        onFrame: (ShortArray, Int) -> Unit,
        onError: (AppError) -> Unit,
    ): AppResult<Unit> {
        if (!hasPermission()) return AppResult.Failure(AppError.Permission(Manifest.permission.RECORD_AUDIO))
        if (thread != null) return AppResult.Failure(AppError.Audio("La captura ya está iniciada"))
        return runCatchingApp({ AppError.Audio("No se pudo iniciar AudioRecord: ${it.message}", it) }) {
            val frameBytes = spec.frameSamples * Short.SIZE_BYTES
            val minBuffer = AudioRecord.getMinBufferSize(
                spec.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) throw IllegalStateException("AudioRecord.getMinBufferSize devolvió $minBuffer")
            val bufferBytes = maxOf(minBuffer, frameBytes * 4)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(spec.sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val candidateSources = if (spec.audioSource == MediaRecorder.AudioSource.MIC) {
                listOf(MediaRecorder.AudioSource.MIC)
            } else {
                listOf(spec.audioSource, MediaRecorder.AudioSource.MIC)
            }
            var record: AudioRecord? = null
            var chosenSource = spec.audioSource
            var lastError: Throwable? = null
            for (source in candidateSources) {
                try {
                    record = openRecord(source, format, bufferBytes)
                    chosenSource = source
                    break
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            val activeRecord = record ?: throw IllegalStateException(
                "No se pudo iniciar AudioRecord con ${sourceName(spec.audioSource)} ni con MIC: ${lastError?.message}",
                lastError,
            )
            activeAudioSource = chosenSource
            audioRecord = activeRecord
            attachAudioEffects(activeRecord.audioSessionId)
            running = true
            val frame = ShortArray(spec.frameSamples)
            thread = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                while (running) {
                    val read = try {
                        activeRecord.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                    } catch (e: IllegalStateException) {
                        if (running) onError(AppError.Audio("Lectura de AudioRecord interrumpida: ${e.message}", e))
                        break
                    }
                    if (read < 0) {
                        if (running) onError(AppError.Audio("Error de AudioRecord: código $read"))
                        break
                    }
                    if (read > 0) onFrame(frame, read)
                }
            }, "copiloto-audio").also { it.start() }
        }
    }

    private fun openRecord(source: Int, format: AudioFormat, bufferBytes: Int): AudioRecord {
        val record = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            val state = record.state
            record.release()
            throw IllegalStateException("AudioRecord no inicializado con ${sourceName(source)} (estado=$state)")
        }
        preferredDeviceProvider()?.let { device ->
            if (!record.setPreferredDevice(device)) {
                // El dispositivo preferido puede desaparecer entre la consulta y el set;
                // el sistema enrutará al micro por defecto.
            }
        }
        try {
            record.startRecording()
        } catch (t: Throwable) {
            record.release()
            throw t
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            record.release()
            throw IllegalStateException("AudioRecord no entró en RECORDING con ${sourceName(source)}")
        }
        return record
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (sessionId <= 0) return
        if (spec.enableNoiseSuppressor) {
            try {
                if (NoiseSuppressor.isAvailable()) {
                    val effect = NoiseSuppressor.create(sessionId)
                    if (effect != null) {
                        val rc = effect.setEnabled(true)
                        if (rc == AudioEffect.SUCCESS && effect.enabled) {
                            noiseSuppressor = effect
                            noiseSuppressorActive = true
                        } else {
                            effect.release()
                        }
                    }
                }
            } catch (_: Throwable) {
                noiseSuppressorActive = false
            }
        }
        if (spec.enableEchoCanceler) {
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    val effect = AcousticEchoCanceler.create(sessionId)
                    if (effect != null) {
                        val rc = effect.setEnabled(true)
                        if (rc == AudioEffect.SUCCESS && effect.enabled) {
                            echoCanceler = effect
                            echoCancelerActive = true
                        } else {
                            effect.release()
                        }
                    }
                }
            } catch (_: Throwable) {
                echoCancelerActive = false
            }
        }
    }

    private fun releaseAudioEffects() {
        try {
            noiseSuppressor?.let { effect ->
                try { effect.setEnabled(false) } catch (_: Throwable) {}
                effect.release()
            }
        } catch (_: Throwable) {
        }
        noiseSuppressor = null
        noiseSuppressorActive = false
        try {
            echoCanceler?.let { effect ->
                try { effect.setEnabled(false) } catch (_: Throwable) {}
                effect.release()
            }
        } catch (_: Throwable) {
        }
        echoCanceler = null
        echoCancelerActive = false
    }

    private fun sourceName(source: Int): String = when (source) {
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        MediaRecorder.AudioSource.MIC -> "MIC"
        else -> "SOURCE_$source"
    }

    override fun stop() {
        running = false
        releaseAudioEffects()
        val record = audioRecord
        audioRecord = null
        val worker = thread
        thread = null
        if (record != null) {
            try {
                record.stop()
            } catch (_: IllegalStateException) {
                // El hilo pudo detener la grabación tras un error; liberar es suficiente.
            }
        }
        if (worker != null && worker !== Thread.currentThread()) {
            try {
                worker.join(1500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        if (record != null) {
            try {
                record.release()
            } catch (_: IllegalStateException) {
                // Liberación idempotente.
            }
        }
    }

    fun isRecording(): Boolean = audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING
}
