package com.copiloto.core.audio

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class WavAudio(
    val sampleRate: Int,
    val samples: FloatArray,
)

/** Lector/escritor WAV PCM 16-bit (mono o estéreo, mezcla a mono). */
object WavFile {

    fun read(file: File): AppResult<WavAudio> = try {
        file.inputStream().use { read(it) }
    } catch (e: java.io.IOException) {
        AppResult.Failure(AppError.Audio("No se pudo leer WAV ${file.name}: ${e.message}", e))
    }

    fun read(bytes: ByteArray): AppResult<WavAudio> = parse(bytes)

    fun read(input: InputStream): AppResult<WavAudio> = parse(input.readBytes())

    private fun parse(bytes: ByteArray): AppResult<WavAudio> {
        if (bytes.size < 44) return AppResult.Failure(AppError.InvalidInput("WAV demasiado corto"))
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") {
            return AppResult.Failure(AppError.InvalidInput("Cabecera RIFF/WAVE inválida"))
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitsPerSample = -1
        var dataOffset = -1
        var dataSize = -1
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = buffer.getInt(pos + 4)
            val body = pos + 8
            if (chunkSize < 0 || body + chunkSize > bytes.size) {
                return AppResult.Failure(AppError.InvalidInput("Chunk WAV '$chunkId' corrupto"))
            }
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16) return AppResult.Failure(AppError.InvalidInput("Chunk fmt incompleto"))
                    audioFormat = buffer.getShort(body).toInt() and 0xFFFF
                    channels = buffer.getShort(body + 2).toInt() and 0xFFFF
                    sampleRate = buffer.getInt(body + 4)
                    bitsPerSample = buffer.getShort(body + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataOffset = body
                    dataSize = chunkSize
                }
            }
            pos = body + chunkSize + (chunkSize and 1)
        }
        if (audioFormat != 1) return AppResult.Failure(AppError.InvalidInput("Solo se soporta WAV PCM (format=$audioFormat)"))
        if (bitsPerSample != 16) return AppResult.Failure(AppError.InvalidInput("Solo se soporta WAV PCM 16-bit (bits=$bitsPerSample)"))
        if (channels !in 1..2) return AppResult.Failure(AppError.InvalidInput("Canales WAV no soportados: $channels"))
        if (sampleRate !in 8000..96000) return AppResult.Failure(AppError.InvalidInput("Frecuencia WAV no soportada: $sampleRate"))
        if (dataOffset < 0 || dataSize <= 0) return AppResult.Failure(AppError.InvalidInput("WAV sin datos de audio"))

        val bytesPerFrame = channels * 2
        val frames = dataSize / bytesPerFrame
        if (frames <= 0) return AppResult.Failure(AppError.InvalidInput("WAV sin frames"))
        val samples = FloatArray(frames)
        var offset = dataOffset
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += buffer.getShort(offset).toFloat() / 32768f
                offset += 2
            }
            samples[i] = if (channels == 2) sum * 0.5f else sum
        }
        return AppResult.Success(WavAudio(sampleRate, samples))
    }

    fun writePcm16(samples: FloatArray, sampleRate: Int, out: OutputStream) {
        val dataSize = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        out.write(header.array())
        val data = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val v = (s.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
            data.putShort(v.toShort())
        }
        out.write(data.array())
        out.flush()
    }

    fun encodePcm16(samples: FloatArray, sampleRate: Int): ByteArray {
        val out = ByteArrayOutputStream(samples.size * 2 + 44)
        writePcm16(samples, sampleRate, out)
        return out.toByteArray()
    }

    fun toShorts(audio: WavAudio): ShortArray = ShortArray(audio.samples.size) { i ->
        (audio.samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
    }
}
