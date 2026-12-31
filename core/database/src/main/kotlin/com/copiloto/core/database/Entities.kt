package com.copiloto.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

const val LEGACY_PIPELINE_ID = "legacy_logmel_v1"
const val LEGACY_EMBEDDING_DIM = 64

@Entity(
    tableName = "car_profiles",
    indices = [Index(value = ["macAddress"], unique = true)],
)
data class CarProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val macAddress: String,
    val enabled: Boolean = true,
    /** Sensibilidad multiplicativa sobre el umbral base (0.7 = más sensible, 1.3 = más estricto). */
    val triggerSensitivity: Double = 1.0,
    val preferredMicId: String? = null,
    val createdAt: Long = 0,
)

@Entity(tableName = "trigger_profiles")
data class TriggerProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** WORD (palabra/frase corta openWakeWord). */
    val kind: String,
    /** Id del modelo de embedding en models_catalog.json (p. ej. openwakeword_embedding). */
    val modelId: String,
    val modelSha256: String? = null,
    val threshold: Double,
    /** Resumen L2-normalizado de todos los embeddings de las tomas (96-d en openWakeWord). */
    val centroid: FloatArray,
    val bandLowHz: Double,
    val bandHighHz: Double,
    val sampleCount: Int,
    val updatedAt: Long = 0,
    /** Pipeline que generó la plantilla: openwakeword_v1 o legacy_logmel_v1. */
    @ColumnInfo(defaultValue = "'legacy_logmel_v1'")
    val pipelineId: String = LEGACY_PIPELINE_ID,
    @ColumnInfo(defaultValue = "64")
    val embeddingDim: Int = LEGACY_EMBEDDING_DIM,
    /** SHA-256 del melspectrogram.onnx usado (solo pipeline openWakeWord). */
    val melModelSha256: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TriggerProfileEntity) return false
        return id == other.id &&
            name == other.name &&
            kind == other.kind &&
            modelId == other.modelId &&
            modelSha256 == other.modelSha256 &&
            threshold == other.threshold &&
            centroid.contentEquals(other.centroid) &&
            bandLowHz == other.bandLowHz &&
            bandHighHz == other.bandHighHz &&
            sampleCount == other.sampleCount &&
            updatedAt == other.updatedAt &&
            pipelineId == other.pipelineId &&
            embeddingDim == other.embeddingDim &&
            melModelSha256 == other.melModelSha256
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + modelId.hashCode()
        result = 31 * result + (modelSha256?.hashCode() ?: 0)
        result = 31 * result + threshold.hashCode()
        result = 31 * result + centroid.contentHashCode()
        result = 31 * result + bandLowHz.hashCode()
        result = 31 * result + bandHighHz.hashCode()
        result = 31 * result + sampleCount
        result = 31 * result + updatedAt.hashCode()
        result = 31 * result + pipelineId.hashCode()
        result = 31 * result + embeddingDim
        result = 31 * result + (melModelSha256?.hashCode() ?: 0)
        return result
    }
}

@Entity(
    tableName = "trigger_samples",
    foreignKeys = [
        ForeignKey(
            entity = TriggerProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["triggerId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("triggerId")],
)
data class TriggerSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val triggerId: Long,
    /**
     * Secuencia de embeddings aplanada y en orden cronológico:
     * `embeddingCount` vectores consecutivos de `embeddingDim` floats cada uno.
     * En plantillas heredadas contiene un único vector de 64 floats.
     */
    val embedding: FloatArray,
    val rms: Double,
    val durationMs: Int,
    val isNegative: Boolean = false,
    val createdAt: Long = 0,
    /** Número L de embeddings de 96-d que componen la secuencia (1 en plantillas heredadas). */
    @ColumnInfo(defaultValue = "1")
    val embeddingCount: Int = 1,
    @ColumnInfo(defaultValue = "64")
    val embeddingDim: Int = LEGACY_EMBEDDING_DIM,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TriggerSampleEntity) return false
        return id == other.id &&
            triggerId == other.triggerId &&
            embedding.contentEquals(other.embedding) &&
            rms == other.rms &&
            durationMs == other.durationMs &&
            isNegative == other.isNegative &&
            createdAt == other.createdAt &&
            embeddingCount == other.embeddingCount &&
            embeddingDim == other.embeddingDim
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + triggerId.hashCode()
        result = 31 * result + embedding.contentHashCode()
        result = 31 * result + rms.hashCode()
        result = 31 * result + durationMs
        result = 31 * result + isNegative.hashCode()
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + embeddingCount
        result = 31 * result + embeddingDim
        return result
    }
}

@Entity(tableName = "phonetic_aliases")
data class PhoneticAliasEntity(
    @PrimaryKey val aliasNorm: String,
    val targetNorm: String,
    val targetDisplay: String,
    /** CONTACT, PLACE o APP. */
    val kind: String,
    /** LookupKey local de ContactsContract para resolver el contacto exacto (nunca en logs). */
    val contactLookupKey: String? = null,
    /** Teléfono guardado localmente para evitar rebuscar por nombre normalizado (nunca en logs). */
    val contactPhone: String? = null,
    /** Etiqueta de teléfono o nombre amigable mostrada en la UI local. */
    val contactLabel: String? = null,
)

@Entity(
    tableName = "command_stats",
    indices = [Index(value = ["commandId", "phraseHash"], unique = true)],
)
data class CommandStatEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val commandId: String,
    val phraseHash: String,
    val count: Int = 0,
    val lastUsedAt: Long = 0,
    val avgLatencyMs: Double = 0.0,
)
