package com.copiloto.core.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Grabación PCM16 de duración fija para el asistente de enrollment y la calibración negativa.
 * No usa AudioRecordController porque necesita devolver todo el audio en memoria.
 */
class PcmRecorder(
    private val sampleRate: Int = 16000,
    private val audioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION,
) {
    @SuppressLint("MissingPermission")
    suspend fun record(
        durationMs: Int,
        hasPermission: () -> Boolean,
        onLevel: (Float) -> Unit = {},
    ): AppResult<FloatArray> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext AppResult.Failure(AppError.Permission(android.Manifest.permission.RECORD_AUDIO))
        runCatchingApp({ AppError.Audio("No se pudo grabar audio: ${it.message}", it) }) {
            val totalSamples = sampleRate * durationMs / 1000
            val minBuffer = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) throw IllegalStateException("AudioRecord.getMinBufferSize=$minBuffer")
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val record = AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer, sampleRate * 2 / 10))
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("AudioRecord no inicializado")
            }
            val out = FloatArray(totalSamples)
            val frame = ShortArray(320) // 20 ms
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                record.startRecording()
                var written = 0
                while (written < totalSamples) {
                    val read = record.read(frame, 0, minOf(frame.size, totalSamples - written))
                    if (read < 0) throw IllegalStateException("AudioRecord.read devolvió $read")
                    if (read == 0) continue
                    var peak = 0f
                    for (i in 0 until read) {
                        val v = frame[i] / 32768f
                        out[written + i] = v
                        val a = kotlin.math.abs(v)
                        if (a > peak) peak = a
                    }
                    written += read
                    onLevel(peak)
                }
            } finally {
                try {
                    record.stop()
                } catch (_: IllegalStateException) {
                    // La grabación pudo no haber empezado si falló startRecording.
                }
                record.release()
            }
            out
        }
    }
}
