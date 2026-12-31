package com.copiloto.core.audio

/**
 * Búfer circular de floats de capacidad fija. No reserva memoria tras la construcción:
 * el hilo de audio escribe con [write] y los consumidores leen con [readLast].
 * Un único escritor y un único lector concurrente; la copia de lectura puede ver una
 * trama parcialmente actualizada, algo aceptable para detección en tiempo real.
 */
class AudioRingBuffer(val capacity: Int) {
    private val data = FloatArray(capacity)
    @Volatile
    private var writePosition: Long = 0L

    init {
        require(capacity > 0) { "capacity debe ser > 0" }
    }

    fun clear() {
        writePosition = 0L
        data.fill(0f)
    }

    /** Escribe samples[offset, offset+count) sobrescribiendo lo más antiguo si hace falta. */
    fun write(samples: FloatArray, offset: Int = 0, count: Int = samples.size - offset) {
        if (count <= 0) return
        var pos = ((writePosition % capacity).toInt() + capacity) % capacity
        for (i in 0 until count) {
            data[pos] = samples[offset + i]
            pos++
            if (pos == capacity) pos = 0
        }
        writePosition += count
    }

    /** Copia las últimas out.size muestras en orden cronológico. Devuelve muestras disponibles. */
    fun readLast(out: FloatArray): Int {
        val available = minOf(writePosition, capacity.toLong()).toInt()
        val toCopy = minOf(out.size, available)
        if (toCopy <= 0) return 0
        val end = (writePosition % capacity).toInt()
        var start = end - toCopy
        if (start < 0) start += capacity
        for (i in 0 until toCopy) {
            out[i] = data[(start + i) % capacity]
        }
        return toCopy
    }

    /** Copia las últimas [out.size] muestras y rellena con ceros al principio si aún no hay datos. */
    fun readLastZeroPadded(out: FloatArray) {
        val copied = readLast(out)
        if (copied < out.size) {
            val pad = out.size - copied
            System.arraycopy(out, 0, out, pad, copied)
            java.util.Arrays.fill(out, 0, pad, 0f)
        }
    }

    fun available(): Int = minOf(writePosition, capacity.toLong()).toInt()

    fun totalWritten(): Long = writePosition

    /**
     * Copia hasta [maxCount] muestras a partir de la posición absoluta [sequenceStart]
     * (todas las muestras con índice >= sequenceStart y < totalWritten). Devuelve cuántas copió.
     * No asigna memoria; seguro para uso single-producer/single-consumer.
     */
    fun readRange(sequenceStart: Long, out: FloatArray, destOffset: Int, maxCount: Int): Int {
        val total = writePosition
        val oldest = maxOf(0L, total - capacity)
        val start = maxOf(sequenceStart, oldest)
        if (start >= total || maxCount <= 0) return 0
        val count = minOf((total - start).toInt(), maxCount)
        var ringPos = ((start % capacity).toInt() + capacity) % capacity
        for (i in 0 until count) {
            out[destOffset + i] = data[ringPos]
            ringPos++
            if (ringPos == capacity) ringPos = 0
        }
        return count
    }
}
