package com.copiloto.core.database

import androidx.room.TypeConverter
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Converters {
    @TypeConverter
    fun floatArrayToBlob(value: FloatArray?): ByteArray? {
        if (value == null) return null
        val buffer = ByteBuffer.allocate(value.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (v in value) buffer.putFloat(v)
        return buffer.array()
    }

    @TypeConverter
    fun blobToFloatArray(value: ByteArray?): FloatArray? {
        if (value == null) return null
        require(value.size % Float.SIZE_BYTES == 0) { "Blob de embedding con tamaño inválido: ${value.size}" }
        val buffer = ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(value.size / Float.SIZE_BYTES)
        for (i in out.indices) out[i] = buffer.getFloat()
        return out
    }
}
