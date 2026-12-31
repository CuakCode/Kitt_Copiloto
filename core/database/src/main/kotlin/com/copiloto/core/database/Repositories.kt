package com.copiloto.core.database

import com.copiloto.core.config.OPENWAKEWORD_PIPELINE_ID
import com.copiloto.core.domain.ContactAlias
import kotlinx.coroutines.flow.Flow

class CarProfileRepository(private val dao: CarProfileDao) {
    fun observeAll(): Flow<List<CarProfileEntity>> = dao.observeAll()
    suspend fun getEnabled(): List<CarProfileEntity> = dao.getEnabled()
    suspend fun findByMac(macAddress: String): CarProfileEntity? = dao.findByMac(macAddress)
    suspend fun upsert(profile: CarProfileEntity): Long = dao.upsert(profile)
    suspend fun delete(id: Long) = dao.deleteById(id)
}

data class TriggerSignature(
    val profile: TriggerProfileEntity,
    /** Tomas positivas: cada una es una secuencia cronológica L × embeddingDim. */
    val positiveSequences: List<List<FloatArray>>,
    /** Resumen L2-normalizado de todos los embeddings de las tomas. */
    val centroidMean: FloatArray,
)

sealed interface TriggerLoadResult {
    data object None : TriggerLoadResult
    data class Ready(val signature: TriggerSignature) : TriggerLoadResult

    /** Plantilla heredada/incompatible: no se puntúa contra el pipeline actual. */
    data class Incompatible(val profile: TriggerProfileEntity, val reason: String) : TriggerLoadResult
}

class TriggerRepository(private val dao: TriggerDao) {
    fun observeProfiles(): Flow<List<TriggerProfileEntity>> = dao.observeProfiles()

    /**
     * Carga la plantilla activa solo si pertenece al pipeline esperado. Las plantillas
     * heredadas (p. ej. legacy_logmel_v1 de 64-d) se devuelven como [TriggerLoadResult.Incompatible]
     * en lugar de puntuarse en silencio contra vectores de otra dimensión.
     */
    suspend fun loadActive(
        expectedPipelineId: String = OPENWAKEWORD_PIPELINE_ID,
        expectedEmbeddingDim: Int = 96,
    ): TriggerLoadResult {
        val profile = dao.getLatestProfile() ?: return TriggerLoadResult.None
        if (profile.pipelineId != expectedPipelineId) {
            return TriggerLoadResult.Incompatible(
                profile,
                "Plantilla de pipeline '${profile.pipelineId}' incompatible; se espera '$expectedPipelineId'. Vuelve a grabar el disparador.",
            )
        }
        if (profile.embeddingDim != expectedEmbeddingDim) {
            return TriggerLoadResult.Incompatible(
                profile,
                "Plantilla de ${profile.embeddingDim}-d incompatible; el pipeline '$expectedPipelineId' usa $expectedEmbeddingDim-d. Vuelve a grabar el disparador.",
            )
        }
        if (profile.centroid.size != expectedEmbeddingDim) {
            return TriggerLoadResult.Incompatible(profile, "Centroide de ${profile.centroid.size}-d incompatible con $expectedEmbeddingDim-d")
        }
        val rows = dao.getSamples(profile.id).filter { !it.isNegative }
        if (rows.isEmpty()) {
            return TriggerLoadResult.Incompatible(profile, "La plantilla no contiene tomas positivas; vuelve a grabar el disparador.")
        }
        val sequences = ArrayList<List<FloatArray>>(rows.size)
        for (row in rows) {
            if (row.embeddingDim != expectedEmbeddingDim || row.embeddingCount <= 0 ||
                row.embedding.size != row.embeddingDim * row.embeddingCount
            ) {
                return TriggerLoadResult.Incompatible(
                    profile,
                    "Muestra con secuencia inválida (${row.embedding.size} floats, L=${row.embeddingCount}, dim=${row.embeddingDim}); vuelve a grabar el disparador.",
                )
            }
            val seq = ArrayList<FloatArray>(row.embeddingCount)
            for (i in 0 until row.embeddingCount) {
                seq.add(row.embedding.copyOfRange(i * row.embeddingDim, (i + 1) * row.embeddingDim))
            }
            sequences.add(seq)
        }
        return TriggerLoadResult.Ready(TriggerSignature(profile, sequences, profile.centroid.copyOf()))
    }

    suspend fun save(profile: TriggerProfileEntity, samples: List<TriggerSampleEntity>): Long =
        dao.replaceProfile(profile, samples)
}

class AliasRepository(private val dao: PhoneticAliasDao) {
    fun observeByKind(kind: String): Flow<List<PhoneticAliasEntity>> = dao.observeByKind(kind)

    suspend fun contactAliases(): List<ContactAlias> =
        dao.getByKind(KIND_CONTACT).map { entity ->
            ContactAlias(
                aliasNorm = entity.aliasNorm,
                targetNorm = entity.targetNorm,
                targetDisplay = entity.targetDisplay,
                lookupKey = entity.contactLookupKey,
                phone = entity.contactPhone,
                label = entity.contactLabel,
            )
        }

    suspend fun contactAliasMap(): Map<String, String> =
        contactAliases().associate { it.aliasNorm to it.targetDisplay }

    suspend fun upsertContact(
        aliasNorm: String,
        targetNorm: String,
        targetDisplay: String,
        contactLookupKey: String? = null,
        contactPhone: String? = null,
        contactLabel: String? = null,
    ) {
        dao.upsert(
            PhoneticAliasEntity(
                aliasNorm = aliasNorm,
                targetNorm = targetNorm,
                targetDisplay = targetDisplay,
                kind = KIND_CONTACT,
                contactLookupKey = contactLookupKey?.takeIf { it.isNotBlank() },
                contactPhone = contactPhone?.takeIf { it.isNotBlank() },
                contactLabel = contactLabel?.takeIf { it.isNotBlank() },
            ),
        )
    }

    suspend fun delete(aliasNorm: String) = dao.delete(aliasNorm)

    companion object {
        const val KIND_CONTACT = "CONTACT"
        const val KIND_PLACE = "PLACE"
        const val KIND_APP = "APP"
    }
}

class CommandStatsRepository(private val dao: CommandStatDao) {
    suspend fun record(commandId: String, phraseHash: String, latencyMs: Long, nowMs: Long) {
        val existing = dao.find(commandId, phraseHash)
        if (existing == null) {
            dao.upsert(
                CommandStatEntity(
                    commandId = commandId,
                    phraseHash = phraseHash,
                    count = 1,
                    lastUsedAt = nowMs,
                    avgLatencyMs = latencyMs.toDouble(),
                ),
            )
        } else {
            val newCount = existing.count + 1
            val newAvg = (existing.avgLatencyMs * existing.count + latencyMs) / newCount
            dao.upsert(
                existing.copy(
                    count = newCount,
                    lastUsedAt = nowMs,
                    avgLatencyMs = newAvg,
                ),
            )
        }
    }

    suspend fun top(limit: Int = 20): List<CommandStatEntity> = dao.topCommands(limit)
}
